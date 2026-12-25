package com.qingyu.aichat.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader

class SseParserTest {

    @Test
    fun parsesMultilineDataWithCommentsEventAndCrlf() {
        val text = "data: first\r\n" +
            "data: second\r\n" +
            "\r\n" +
            ": keep-alive comment\r\n" +
            "id: 42\r\n" +
            "retry: 3000\r\n" +
            "event: delta\r\n" +
            "data: third\r\n" +
            "\r\n" +
            "data: [DONE]\r\n" +
            "\r\n"
        val events = SseParser.parseText(text)
        assertEquals(3, events.size)
        assertEquals(SseEvent("first\nsecond", null), events[0])
        assertEquals(SseEvent("third", "delta"), events[1])
        assertEquals(SseEvent("[DONE]", null), events[2])
    }

    @Test
    fun parsesLfOnlyInputAndOnlyOneLeadingSpaceIsStripped() {
        val text = "data:  two spaces\n\ndata:no space\n\n"
        val events = SseParser.parseText(text)
        assertEquals(2, events.size)
        assertEquals(" two spaces", events[0].data)
        assertEquals("no space", events[1].data)
    }

    @Test
    fun ignoresCommentLinesAndUnknownFields() {
        val text = ": comment\nfoo: bar\ndata: value\nid: 1\nretry: 100\n\n"
        val events = SseParser.parseText(text)
        assertEquals(listOf(SseEvent("value", null)), events)
    }

    @Test
    fun dispatchesPendingDataAtEofWithoutTrailingBlankLine() {
        val events = SseParser.parseText("data: tail")
        assertEquals(listOf(SseEvent("tail", null)), events)
    }

    @Test
    fun flushesMultilineDataAtEof() {
        val events = SseParser.parseText("data: a\ndata: b")
        assertEquals(listOf(SseEvent("a\nb", null)), events)
    }

    @Test
    fun blankLinesBetweenEventsDoNotProduceEmptyEvents() {
        val events = SseParser.parseText("\n\n\ndata: x\n\n\n\n")
        assertEquals(listOf(SseEvent("x", null)), events)
    }

    @Test
    fun eventFieldWithoutDataDoesNotDispatch() {
        val events = SseParser.parseText("event: ping\n\ndata: after\n\n")
        assertEquals(listOf(SseEvent("after", null)), events)
    }

    @Test
    fun eventNameIsResetAfterEachDispatch() {
        val events = SseParser.parseText("event: a\ndata: 1\n\ndata: 2\n\n")
        assertEquals(listOf(SseEvent("1", "a"), SseEvent("2", null)), events)
    }

    @Test
    fun doneIsReturnedAsOrdinaryDataEvent() {
        val events = SseParser.parseText("data: [DONE]\n\ndata: after\n\n")
        assertEquals(2, events.size)
        assertEquals("[DONE]", events[0].data)
        assertEquals("after", events[1].data)
    }

    @Test
    fun shouldStopStopsParsingImmediately() {
        val events = ArrayList<SseEvent>()
        var stop = false
        SseParser.parse(
            BufferedReader(StringReader("data: one\n\ndata: two\n\ndata: three\n\n")),
            onEvent = { event ->
                events.add(event)
                if (event.data == "one") stop = true
            },
            shouldStop = { stop }
        )
        assertEquals(1, events.size)
        assertEquals("one", events[0].data)
    }

    @Test
    fun shouldStopTrueBeforeReadingReturnsNoEvents() {
        val events = ArrayList<SseEvent>()
        SseParser.parse(
            BufferedReader(StringReader("data: one\n\n")),
            onEvent = { events.add(it) },
            shouldStop = { true }
        )
        assertTrue(events.isEmpty())
    }

    @Test
    fun parseTextOnEmptyStringReturnsEmptyList() {
        assertTrue(SseParser.parseText("").isEmpty())
    }

    @Test
    fun bareDataFieldAndTrailingColonAreAccepted() {
        val events = SseParser.parseText("data\n\n")
        assertEquals(listOf(SseEvent("", null)), events)
        val empty = SseParser.parseText("data:\n\n")
        assertEquals(listOf(SseEvent("", null)), empty)
    }
}

