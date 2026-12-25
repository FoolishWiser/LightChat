package com.qingyu.aichat.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManifestParserTest {

    private fun manifestJson(
        versionCode: Int = 2,
        versionName: String = "1.1.0",
        apk: String = "qingyu-1.1.0-release.apk",
        sha256: String = "a".repeat(64),
        size: Long = 5_000_000L,
        minSdk: Int? = null,
        notes: String = "修复若干问题"
    ): String {
        val minSdkPart = if (minSdk == null) "" else ",\"minSdk\":$minSdk"
        return """{"schema":1,"versionCode":$versionCode,"versionName":"$versionName","apk":"$apk","sha256":"$sha256","size":$size$minSdkPart,"notes":"$notes"}"""
    }

    @Test
    fun parsesValidManifestAndResolvesApkInSameDirectory() {
        val url = "https://updates.example.com/lightchat/update.json"
        val parsed = UpdateManifestParser.parse(manifestJson(minSdk = 26), url)
        assertEquals(2, parsed.versionCode)
        assertEquals("1.1.0", parsed.versionName)
        assertEquals("https://updates.example.com/lightchat/qingyu-1.1.0-release.apk", parsed.apkUrl)
        assertEquals("qingyu-1.1.0-release.apk", parsed.apkFileName)
        assertEquals("a".repeat(64), parsed.sha256)
        assertEquals(5_000_000L, parsed.size)
        assertEquals(26, parsed.minSdk)
        assertEquals("修复若干问题", parsed.notes)
    }

    @Test
    fun acceptsLoopbackHttpForTestsAndRejectsRemoteHttp() {
        assertTrue(UpdateUrlPolicy.isAllowed("https://updates.example.com/lightchat/update.json"))
        assertTrue(UpdateUrlPolicy.isAllowed("http://127.0.0.1:8443/lightchat-abc/update.json"))
        assertTrue(UpdateUrlPolicy.isAllowed("http://localhost/update.json"))
        assertFalse(UpdateUrlPolicy.isAllowed("http://example.com/update.json"))
        assertFalse(UpdateUrlPolicy.isAllowed("ftp://example.com/update.json"))
        assertFalse(UpdateUrlPolicy.isAllowed("https://user:pass@example.com/update.json"))
        assertFalse(UpdateUrlPolicy.isAllowed("not a url"))
    }

    @Test
    fun rejectsInvalidFields() {
        val url = "https://example.com/lightchat-abc/update.json"
        val cases = listOf(
            """{"schema":2,"versionCode":2,"versionName":"1.1.0","apk":"a.apk","sha256":"${"a".repeat(64)}","size":10}""",
            """{"schema":1,"versionCode":0,"versionName":"1.1.0","apk":"a.apk","sha256":"${"a".repeat(64)}","size":10}""",
            """{"schema":1,"versionCode":"2","versionName":"1.1.0","apk":"a.apk","sha256":"${"a".repeat(64)}","size":10}""",
            """{"schema":1,"versionCode":2,"versionName":"1.1.0","apk":"../a.apk","sha256":"${"a".repeat(64)}","size":10}""",
            """{"schema":1,"versionCode":2,"versionName":"1.1.0","apk":"a.apk","sha256":"xyz","size":10}""",
            """{"schema":1,"versionCode":2,"versionName":"1.1.0","apk":"a.apk","sha256":"${"a".repeat(64)}","size":0}""",
            """{"schema":1,"versionCode":2,"versionName":"1.1.0","apk":"a.apk","sha256":"${"a".repeat(64)}","size":10,"minSdk":"26"}"""
        )
        for (case in cases) {
            try {
                UpdateManifestParser.parse(case, url)
                throw AssertionError("expected failure for $case")
            } catch (expected: UpdateException) {
                // expected
            }
        }
    }

    @Test
    fun rejectsNonHttpsManifestOrigin() {
        try {
            UpdateManifestParser.parse(manifestJson(), "http://example.com/lightchat-abc/update.json")
            throw AssertionError("expected UpdateException")
        } catch (expected: UpdateException) {
            // expected
        }
    }

    @Test
    fun notesAreTrimmedAndCapped() {
        val longNotes = "  " + "长".repeat(2500) + "  "
        val parsed = UpdateManifestParser.parse(manifestJson(notes = longNotes), "https://example.com/lightchat-abc/update.json")
        assertEquals(2000, parsed.notes.length)
        val noMinSdk = UpdateManifestParser.parse(manifestJson(), "https://example.com/lightchat-abc/update.json")
        assertNull(noMinSdk.minSdk)
    }
}
