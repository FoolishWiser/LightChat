package com.qingyu.aichat.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponsesStreamParserTest {

    private class Recorder : ResponsesStreamParser.Listener {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val completedCalls = ArrayList<List<ToolCall>>()
        val usages = ArrayList<StreamUsage?>()
        val incompleteReasons = ArrayList<String?>()
        val failed = ArrayList<Pair<Int?, String?>>()
        var completedCount = 0
        var failedCount = 0

        override fun onTextDelta(text: String) { this.text.append(text) }
        override fun onReasoningDelta(text: String) { reasoning.append(text) }
        override fun onCompleted(calls: List<ToolCall>, usage: StreamUsage?, incompleteReason: String?) {
            completedCount++
            completedCalls.add(calls)
            usages.add(usage)
            incompleteReasons.add(incompleteReason)
        }

        override fun onFailed(status: Int?, message: String?) {
            failedCount++
            failed.add(status to message)
        }
    }

    @Test
    fun streamsTextReasoningUsageAndCompleted() {
        val rec = Recorder()
        val parser = ResponsesStreamParser(rec)
        parser.feed(SseEvent("""{"type":"response.reasoning_summary_text.delta","delta":"想"}"""))
        parser.feed(SseEvent("""{"type":"response.output_text.delta","delta":"你"}"""))
        parser.feed(SseEvent("""{"type":"response.output_text.delta","delta":"好"}"""))
        parser.feed(
            SseEvent(
                """{"type":"response.completed","response":{"id":"r","status":"completed","usage":{"input_tokens":3,"output_tokens":4,"total_tokens":7,"opencode":{"allowance":0.01}}}}"""
            )
        )
        assertTrue(parser.terminal)
        assertEquals("想", rec.reasoning.toString())
        assertEquals("你好", rec.text.toString())
        assertEquals(1, rec.completedCount)
        assertTrue(rec.completedCalls[0].isEmpty())
        assertEquals(null, rec.incompleteReasons[0])
        assertEquals(0.01, rec.usages[0]!!.allowanceUsd!!, 0.000001)
        assertEquals(7, rec.usages[0]!!.totalTokens)
        assertTrue(rec.failed.isEmpty())
    }

    @Test
    fun accumulatesFunctionCallFromAddedArgumentDeltasAndDone() {
        val rec = Recorder()
        val parser = ResponsesStreamParser(rec)
        parser.feed(
            SseEvent("""{"type":"response.output_item.added","output_index":0,"item":{"id":"item_1","type":"function_call","call_id":"call_abc","name":"web_fetch","arguments":""}}""")
        )
        parser.feed(SseEvent("""{"type":"response.function_call_arguments.delta","item_id":"item_1","output_index":0,"delta":"{\"url\":"}"""))
        parser.feed(SseEvent("""{"type":"response.function_call_arguments.delta","item_id":"item_1","output_index":0,"delta":"\"https://example.com\"}"}"""))
        parser.feed(
            SseEvent("""{"type":"response.function_call_arguments.done","item_id":"item_1","output_index":0,"arguments":"{\"url\":\"https://example.com\"}"}""")
        )
        parser.feed(
            SseEvent("""{"type":"response.completed","response":{"status":"completed","output":[{"id":"item_1","type":"function_call","call_id":"call_abc","name":"web_fetch","arguments":"{\"url\":\"https://example.com\"}"}]}}""")
        )
        assertEquals(1, rec.completedCalls[0].size)
        val call = rec.completedCalls[0][0]
        assertEquals("call_abc", call.id)
        assertEquals("web_fetch", call.name)
        assertEquals("{\"url\":\"https://example.com\"}", call.arguments)
        assertEquals("item_1", call.itemId)
    }

    @Test
    fun completedOutputArraySuppliesCallsWithoutDeltasAndMissingCallIdGetsLocalId() {
        val rec = Recorder()
        val parser = ResponsesStreamParser(rec)
        parser.feed(
            SseEvent("""{"type":"response.completed","response":{"status":"completed","output":[{"type":"function_call","name":"web_search","arguments":"{\"query\":\"x\"}"}]}}""")
        )
        assertEquals(1, rec.completedCalls[0].size)
        assertEquals("call_local_0", rec.completedCalls[0][0].id)
        assertEquals("web_search", rec.completedCalls[0][0].name)
        assertEquals("{\"query\":\"x\"}", rec.completedCalls[0][0].arguments)
    }

    @Test
    fun incompleteAndFailedEventsReportTerminalInformation() {
        val incomplete = Recorder()
        val parser1 = ResponsesStreamParser(incomplete)
        parser1.feed(SseEvent("""{"type":"response.incomplete","response":{"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"}}}"""))
        assertTrue(parser1.terminal)
        assertEquals("max_output_tokens", incomplete.incompleteReasons[0])
        assertTrue(incomplete.failed.isEmpty())

        val failed = Recorder()
        val parser2 = ResponsesStreamParser(failed)
        parser2.feed(SseEvent("""{"type":"response.failed","response":{"status":"failed","error":{"status":402,"message":"insufficient balance"}}}"""))
        assertTrue(parser2.terminal)
        assertEquals(1, failed.failedCount)
        assertEquals(402, failed.failed[0].first)
        assertEquals("insufficient balance", failed.failed[0].second)

        val err = Recorder()
        val parser3 = ResponsesStreamParser(err)
        parser3.feed(SseEvent("""{"type":"error","status":429,"error":{"message":"rate limited"}}"""))
        assertTrue(parser3.terminal)
        assertEquals(429, err.failed[0].first)
        assertEquals("rate limited", err.failed[0].second)
    }

    @Test
    fun doneMarkerFinishesAndEventsAfterTerminalAreIgnored() {
        val rec = Recorder()
        val parser = ResponsesStreamParser(rec)
        parser.feed(SseEvent("""{"type":"response.output_text.delta","delta":"ok"}"""))
        parser.feed(SseEvent("[DONE]"))
        parser.feed(SseEvent("""{"type":"response.output_text.delta","delta":"ignored"}"""))
        assertTrue(parser.terminal)
        assertEquals("ok", rec.text.toString())
        assertEquals(1, rec.completedCount)
    }

    @Test
    fun completedOutputSuppliesTextAndReasoningWhenNoDeltasArrived() {
        val rec = Recorder()
        val parser = ResponsesStreamParser(rec)
        parser.feed(
            SseEvent(
                """{"type":"response.completed","response":{"status":"completed","output":[{"type":"reasoning","summary":[{"type":"summary_text","text":"先查资料"}]},{"type":"message","role":"assistant","content":[{"type":"output_text","text":"这是完整回答。"}]}]}}"""
            )
        )
        assertTrue(parser.terminal)
        assertEquals("这是完整回答。", rec.text.toString())
        assertEquals("先查资料", rec.reasoning.toString())
        assertEquals(1, rec.completedCount)
    }

    @Test
    fun completedOutputDoesNotDuplicateStreamedDeltas() {
        val rec = Recorder()
        val parser = ResponsesStreamParser(rec)
        parser.feed(SseEvent("""{"type":"response.output_text.delta","delta":"完整回答"}"""))
        parser.feed(
            SseEvent(
                """{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"完整回答"}]}]}}"""
            )
        )
        assertEquals("完整回答", rec.text.toString())
        assertEquals(1, rec.completedCount)
    }
}
