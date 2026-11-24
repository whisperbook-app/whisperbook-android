package com.whisperbook.modular

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerWaitTest {
    @Test
    fun an_interrupted_call_is_an_interruption_but_a_timeout_is_not() {
        assertTrue(isInterruption(InterruptedException()))
        assertTrue(isInterruption(InterruptedIOException("interrupted")))
        assertFalse(isInterruption(SocketTimeoutException("timeout")))
        assertFalse(isInterruption(IOException("down")))
    }
}
