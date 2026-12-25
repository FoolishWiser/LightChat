package com.qingyu.aichat.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class EndpointOriginTest {

    @Test
    fun normalizesSchemeHostPortAndIgnoresPath() {
        assertEquals("https://opencode.ai:443", EndpointOrigin.of("https://opencode.ai/inference/go"))
        assertEquals("https://opencode.ai:443", EndpointOrigin.of("HTTPS://OpenCode.AI:443/other/"))
        assertEquals("https://opencode.ai:8443", EndpointOrigin.of("https://opencode.ai:8443/x"))
        assertNotEquals(
            EndpointOrigin.of("https://opencode.ai/a"),
            EndpointOrigin.of("https://opencode.ai:8443/a")
        )
    }

    @Test
    fun handlesUnderscoreAndIdnHosts() {
        assertEquals("https://foo_bar.example:443", EndpointOrigin.of("https://foo_bar.example/v1"))
        assertNotEquals(
            EndpointOrigin.of("https://foo_bar.example/a"),
            EndpointOrigin.of("https://foo_baz.example/a")
        )
        assertEquals("https://例子.测试:443", EndpointOrigin.of("https://例子.测试/v1"))
        assertNotEquals(
            EndpointOrigin.of("https://例子.测试/a"),
            EndpointOrigin.of("https://例子.其他/a")
        )
    }

    @Test
    fun handlesIpv6AndMalformedInput() {
        assertEquals("https://[::1]:8443", EndpointOrigin.of("https://[::1]:8443/v1"))
        assertEquals("https://[::1]:443", EndpointOrigin.of("https://[::1]/v1"))
        assertEquals("not a url", EndpointOrigin.of("NOT A URL"))
    }
}
