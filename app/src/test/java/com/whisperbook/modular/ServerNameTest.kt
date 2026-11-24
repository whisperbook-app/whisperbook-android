package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerNameTest {
    @Test
    fun an_endpoint_is_named_by_its_host() {
        assertEquals("nas.local", ServerName.of("https://nas.local:8443"))
        assertEquals("192.168.1.5", ServerName.of("https://192.168.1.5:8443/"))
    }

    @Test
    fun anything_else_is_kept_as_it_is() {
        assertEquals("the server", ServerName.of("the server"))
        assertEquals("", ServerName.of(""))
    }
}
