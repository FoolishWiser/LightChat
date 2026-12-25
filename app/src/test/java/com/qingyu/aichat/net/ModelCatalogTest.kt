package com.qingyu.aichat.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    private fun sampleJson(): String = """
        {"object":"list","data":[
          {"id":"zeta-chat","name":"Zeta Chat","type":"chat",
           "api":{"chat-completions":{}},
           "modalities":{"input":["text","image/png"]},
           "limit":{"context":128000},
           "capabilities":{"reasoning":{"supported":true}},
           "go":{"featured":false,"monthly_usage":{"go":10,"go-plus":20}},
           "cost":{"text":{"input":{"price":1.0},"output":{"price":2.0}}}},
          {"id":"alpha-chat","name":"Alpha Chat","type":"chat",
           "api":{"chat-completions":{}},
           "modalities":{"input":["text"]},
           "limit":{"context":200000},
           "capabilities":{"reasoning":{"supported":false}},
           "go":{"featured":true,"monthly_usage":{"go":100}},
           "cost":{"text":{"input":{"price":0.0},"output":{"price":0.0}}}},
          {"id":"free-chat","type":"chat",
           "api":{"chat-completions":{}},
           "modalities":{"input":["text"]},
           "go":{"featured":false,"monthly_usage":null},
           "cost":{"text":{"input":{"price":0},"output":{"price":0}}}},
          {"id":"embed-1","name":"Embed","type":"embedding","api":{"embeddings":{}}},
          {"id":"resp-only","type":"chat","api":{"responses":{}}},
          {"id":"no-api","type":"chat"},
          {"id":"array-api","name":"Array API","type":"chat","api":["chat-completions"]},
          {"id":"no-name","type":"chat","api":{"chat-completions":{}},"modalities":{"input":[]}},
          {"name":"missing-id","type":"chat","api":{"chat-completions":{}}}
        ]}"""

    @Test
    fun parseFiltersNonChatAndNonChatCompletionsAndSortsFeaturedThenId() {
        val models = ModelCatalog.parse(sampleJson())
        assertEquals(listOf("alpha-chat", "array-api", "free-chat", "no-name", "zeta-chat"), models.map { it.id })
    }

    @Test
    fun parseExtractsFieldsForPaidAndFreeModels() {
        val models = ModelCatalog.parse(sampleJson())
        val alpha = ModelCatalog.find(models, "alpha-chat")!!
        assertEquals("Alpha Chat", alpha.name)
        assertFalse(alpha.supportsVision)
        assertEquals(200000, alpha.contextLimit)
        assertFalse(alpha.reasoning)
        assertTrue(alpha.featured)
        assertTrue(alpha.isFree)
        assertEquals(100.0, alpha.monthlyUsageUsd!!, 0.0001)

        val zeta = ModelCatalog.find(models, "zeta-chat")!!
        assertEquals("Zeta Chat", zeta.name)
        assertTrue(zeta.supportsVision)
        assertEquals(128000, zeta.contextLimit)
        assertTrue(zeta.reasoning)
        assertFalse(zeta.featured)
        assertFalse(zeta.isFree)
        assertEquals(10.0, zeta.monthlyUsageUsd!!, 0.0001)
    }

    @Test
    fun parseDefaultsMissingFieldsSafely() {
        val models = ModelCatalog.parse(sampleJson())
        val free = ModelCatalog.find(models, "free-chat")!!
        assertEquals("free-chat", free.name)
        assertFalse(free.supportsVision)
        assertNull(free.contextLimit)
        assertFalse(free.reasoning)
        assertFalse(free.featured)
        assertTrue(free.isFree)
        assertNull(free.monthlyUsageUsd)

        val noName = ModelCatalog.find(models, "no-name")!!
        assertEquals("no-name", noName.name)
        assertFalse(noName.supportsVision)
        assertFalse(noName.isFree)
    }

    @Test
    fun parseFreeDetectedByZeroCostWhenGoIsMissing() {
        val json = """{"data":[{"id":"free-only","type":"chat","api":{"chat-completions":{}},"cost":{"text":{"input":{"price":0},"output":{"price":0}}}}]}"""
        val model = ModelCatalog.parse(json).single()
        assertTrue(model.isFree)
        assertNull(model.monthlyUsageUsd)
    }

    @Test
    fun parseToleratesMalformedInput() {
        assertTrue(ModelCatalog.parse("").isEmpty())
        assertTrue(ModelCatalog.parse("not json").isEmpty())
        assertTrue(ModelCatalog.parse("{").isEmpty())
        assertTrue(ModelCatalog.parse("{}").isEmpty())
        assertTrue(ModelCatalog.parse("""{"data":"oops"}""").isEmpty())
        assertEquals(1, ModelCatalog.parse("""{"data":[null,1,"x",{"id":"chat-1","type":"chat","api":{"chat-completions":{}}}]}""").size)
    }

    @Test
    fun fallbackContainsRequiredModelsWithExpectedCapabilities() {
        val ids = ModelCatalog.FALLBACK.map { it.id }
        for (required in listOf(
            "deepseek-v4.1-flash", "deepseek-v4-pro", "glm-5.3", "kimi-k3",
            "mimo-v2.6-flash", "minimax-m3.1-flash", "deepseek-v4.1-flash-fast"
        )) {
            assertTrue("missing $required", ids.contains(required))
        }
        assertTrue(ModelCatalog.supportsVision(ModelCatalog.FALLBACK, "deepseek-v4.1-flash"))
        assertFalse(ModelCatalog.supportsVision(ModelCatalog.FALLBACK, "deepseek-v4-pro"))
        for (model in ModelCatalog.FALLBACK) {
            assertTrue(model.name.isNotBlank())
            assertFalse(model.isFree)
        }
        assertTrue(ModelCatalog.FALLBACK.first { it.id == "deepseek-v4.1-flash" }.featured)
        assertTrue(ModelCatalog.FALLBACK.first { it.id == "glm-5.3" }.featured)
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val models = ModelCatalog.parse(sampleJson())
        val decoded = ModelCatalog.decode(ModelCatalog.encode(models))
        assertEquals(models, decoded)
    }

    @Test
    fun decodeInvalidOrEmptyFallsBackToFallback() {
        assertEquals(ModelCatalog.FALLBACK, ModelCatalog.decode(null))
        assertEquals(ModelCatalog.FALLBACK, ModelCatalog.decode(""))
        assertEquals(ModelCatalog.FALLBACK, ModelCatalog.decode("   "))
        assertEquals(ModelCatalog.FALLBACK, ModelCatalog.decode("garbage"))
        assertEquals(ModelCatalog.FALLBACK, ModelCatalog.decode("{}"))
        assertEquals(ModelCatalog.FALLBACK, ModelCatalog.decode("""{"models":"nope"}"""))
        assertEquals(ModelCatalog.FALLBACK, ModelCatalog.decode("""{"models":[]}"""))
        assertEquals(ModelCatalog.FALLBACK, ModelCatalog.decode("""{"models":[{"name":"no id"}]}"""))
    }

    @Test
    fun decodeSkipsBadEntriesAndKeepsValidOnes() {
        val json = """{"v":1,"models":[
            {"id":"good","name":"Good","supportsVision":true,"contextLimit":500,"reasoning":true,"featured":false,"isFree":true,"monthlyUsageUsd":3.5},
            null,
            {"name":"no id"},
            {"id":"minimal"}
        ]}"""
        val models = ModelCatalog.decode(json)
        assertEquals(listOf("good", "minimal"), models.map { it.id })
        val good = models[0]
        assertTrue(good.supportsVision)
        assertEquals(500, good.contextLimit)
        assertTrue(good.reasoning)
        assertTrue(good.isFree)
        assertEquals(3.5, good.monthlyUsageUsd!!, 0.0001)
        assertEquals("minimal", models[1].name)
        assertFalse(models[1].supportsVision)
        assertNull(models[1].contextLimit)
    }

    @Test
    fun findSupportsVisionAndDisplayName() {
        val models = ModelCatalog.FALLBACK
        assertNotNull(ModelCatalog.find(models, "deepseek-v4.1-flash"))
        assertNull(ModelCatalog.find(models, "does-not-exist"))
        assertNull(ModelCatalog.find(models, "  "))
        assertFalse(ModelCatalog.supportsVision(models, "unknown-model"))
        assertEquals("DeepSeek V4.1 Flash 1214", ModelCatalog.displayName(models, "deepseek-v4.1-flash"))
        assertEquals("unknown-model", ModelCatalog.displayName(models, "unknown-model"))
    }
}

