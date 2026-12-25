package com.qingyu.aichat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolStepsCodecTest {

    @Test
    fun roundTripsToolStepsAndPreservesOptionalFields() {
        val steps = listOf(
            ToolStep(ToolStep.KIND_SEARCH, "天气", null, ToolStep.STATE_DONE, 3, null),
            ToolStep(ToolStep.KIND_FETCH, "https://example.com", "Example", ToolStep.STATE_FAILED, 0, "超时"),
            ToolStep(ToolStep.KIND_FETCH, "https://x.test", null, ToolStep.STATE_CANCELLED, 0, null)
        )
        val encoded = ToolStepsCodec.encode(steps)
        val decoded = ToolStepsCodec.decode(encoded)
        assertEquals(steps, decoded)
    }

    @Test
    fun decodesMalformedMissingAndUnknownStatesSafely() {
        assertTrue(ToolStepsCodec.decode(null).isEmpty())
        assertTrue(ToolStepsCodec.decode("").isEmpty())
        assertTrue(ToolStepsCodec.decode("not-json").isEmpty())
        assertTrue(ToolStepsCodec.decode("{}").isEmpty())
        val decoded = ToolStepsCodec.decode(
            """[{"kind":"search","target":"q","state":"weird","resultCount":"bad"},{"kind":"fetch","target":"u","title":"T"}]"""
        )
        assertEquals(2, decoded.size)
        assertEquals(ToolStep.KIND_SEARCH, decoded[0].kind)
        assertEquals(ToolStep.STATE_DONE, decoded[0].state)
        assertEquals(0, decoded[0].resultCount)
        assertEquals(ToolStep.KIND_FETCH, decoded[1].kind)
        assertEquals("T", decoded[1].title)
    }

    @Test
    fun capsDecodedStepCount() {
        val many = (1..130).joinToString(",", "[", "]") { """{"kind":"search","target":"q$it","state":"done"}""" }
        assertEquals(100, ToolStepsCodec.decode(many).size)
    }
}
