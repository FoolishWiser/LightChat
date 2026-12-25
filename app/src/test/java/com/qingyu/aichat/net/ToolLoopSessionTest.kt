package com.qingyu.aichat.net

import com.qingyu.aichat.core.ToolLoopSession
import com.qingyu.aichat.data.Message
import com.qingyu.aichat.data.SearchSource
import com.qingyu.aichat.data.ToolStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolLoopSessionTest {

    @Test
    fun registerSearchResultsDeduplicatesAndAssignsGlobalNumbers() {
        val session = ToolLoopSession()
        val first = session.registerSearchResults(
            listOf(
                SearchSource("A", "https://a.example/1", "sa", "bing"),
                SearchSource("B", "https://b.example/2", "sb", "bing"),
                SearchSource("A2", "https://a.example/1", "dup", "bing")
            )
        )
        assertEquals(listOf(1, 2), first.accepted.map { it.number })
        assertEquals(0, first.skipped)
        assertEquals(2, session.sources().size)
        assertEquals("bing", session.sources()[0].engine)
        val second = session.registerSearchResults(
            listOf(
                SearchSource("A", "https://a.example/1", "sa", "bing"),
                SearchSource("C", "https://c.example/3", "sc", "bing")
            )
        )
        assertEquals(listOf(1, 3), second.accepted.map { it.number })
        assertEquals(3, session.sources().size)
    }

    @Test
    fun registerFetchedPageReusesExistingUrlOrAddsNewOne() {
        val session = ToolLoopSession()
        session.registerSearchResults(listOf(SearchSource("Old", "https://a.example/1", "old", "bing")))
        val reused = session.registerFetchedPage("https://a.example/1", "https://a.example/final", "New title", "desc")
        assertNotNull(reused)
        assertEquals(1, reused!!.number)
        assertEquals("https://a.example/final", reused.source.url)
        assertEquals("New title", reused.source.title)
        assertEquals(ToolLoopSession.ENGINE_WEB_FETCH, reused.source.engine)
        assertEquals(1, session.sources().size)

        val added = session.registerFetchedPage("https://b.example/page", "https://b.example/page", "", "")
        assertNotNull(added)
        assertEquals(2, added!!.number)
        assertEquals("b.example", added.source.title)
    }

    @Test
    fun budgetsLimitCallsAndResultCharacters() {
        val session = ToolLoopSession()
        val expectedLengths = listOf(
            ToolLoopSession.MAX_FETCH_TOOL_RESULT_CHARS,
            ToolLoopSession.MAX_FETCH_TOOL_RESULT_CHARS,
            ToolLoopSession.MAX_TOOL_RESULT_CHARS - 2 * ToolLoopSession.MAX_FETCH_TOOL_RESULT_CHARS,
            0
        )
        repeat(ToolLoopSession.MAX_FETCH_CALLS) { i ->
            val idx = session.beginCall(ToolStep.KIND_FETCH, "https://e.example/$i")
            assertTrue(idx >= 0)
            val result = session.consumeResult("x".repeat(7000), ToolLoopSession.MAX_FETCH_TOOL_RESULT_CHARS)
            assertEquals(expectedLengths[i], result.length)
            session.updateStep(idx, session.steps()[idx].copy(state = ToolStep.STATE_DONE, title = "T$i", resultCount = 1))
            session.noteSuccess()
        }
        assertEquals(-1, session.beginCall(ToolStep.KIND_FETCH, "https://e.example/over"))
        assertEquals(ToolLoopSession.MAX_FETCH_CALLS, session.fetchCalls())
        assertTrue(session.steps().all { it.state == ToolStep.STATE_DONE })
        assertEquals(ToolStep.KIND_FETCH, session.steps()[0].kind)
    }

    @Test
    fun totalResultBudgetStopsFurtherTextAndSearchBudgetApplies() {
        val session = ToolLoopSession()
        var consumed = 0
        repeat(8) { i ->
            val idx = session.beginCall(ToolStep.KIND_SEARCH, "q$i")
            assertTrue(idx >= 0)
            val chunk = session.consumeResult("y".repeat(2200), ToolLoopSession.MAX_SEARCH_TOOL_RESULT_CHARS)
            consumed += chunk.length
        }
        assertEquals(ToolLoopSession.MAX_SEARCH_CALLS, session.searchCalls())
        assertEquals(-1, session.beginCall(ToolStep.KIND_SEARCH, "over"))
        assertTrue(consumed <= ToolLoopSession.MAX_TOOL_RESULT_CHARS)
        assertEquals(0, session.remainingResultChars())
        assertEquals("", session.consumeResult("more", 100))
        assertTrue(session.searchCalls() == ToolLoopSession.MAX_SEARCH_CALLS)
    }

    @Test
    fun cancelAndFailOnlyTouchRunningStepsAndFinalStateDependsOnSuccess() {
        val session = ToolLoopSession()
        val a = session.beginCall(ToolStep.KIND_SEARCH, "q")
        session.updateStep(a, session.steps()[a].copy(state = ToolStep.STATE_DONE, resultCount = 0))
        val b = session.beginCall(ToolStep.KIND_FETCH, "https://e.example")
        session.cancelRunningSteps()
        assertEquals(ToolStep.STATE_DONE, session.steps()[0].state)
        assertEquals(ToolStep.STATE_CANCELLED, session.steps()[1].state)
        assertEquals(Message.SEARCH_FAILED, session.finalSearchState(webSearch = true))
        assertEquals(Message.SEARCH_NONE, session.finalSearchState(webSearch = false))

        val c = session.beginCall(ToolStep.KIND_SEARCH, "q2")
        session.failRunningSteps("boom")
        assertEquals(ToolStep.STATE_FAILED, session.steps()[c].state)
        assertEquals("boom", session.steps()[c].error)
        session.noteSuccess()
        assertEquals(Message.SEARCH_DONE, session.finalSearchState(webSearch = true))
        assertFalse(session.canCall("unknown"))
        assertNull(session.registerFetchedPage("", "", "", ""))
    }
}
