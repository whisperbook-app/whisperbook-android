package com.whisperbook.modular

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import org.junit.Assert.assertEquals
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

    /** The pin check's failure, as the TLS handshake reports it. */
    private fun pinMismatch() =
        SSLHandshakeException("Handshake failed").apply {
            initCause(CertificateException("Companion certificate fingerprint mismatch"))
        }

    @Test
    fun a_revoked_token_or_a_changed_certificate_needs_a_new_pairing() {
        assertEquals(RemoteErrors.Kind.PAIR_AGAIN, RemoteErrors.kind(401, IOException("Companion HTTP 401")))
        assertEquals(RemoteErrors.Kind.PAIR_AGAIN, RemoteErrors.kind(null, pinMismatch()))
        assertEquals(
            RemoteErrors.Kind.PAIR_AGAIN,
            RemoteErrors.kind(null, SSLPeerUnverifiedException("Hostname 10.0.2.2 not verified")),
        )
        // A stage that meets one stops with what to do, and is never waited for.
        val mapped = RemoteErrors.map("voice", "voice.synthesize", "supertonic3-v1", "https://10.0.2.2:9443", pinMismatch())
        assertTrue("$mapped", mapped is PairAgain)
        assertFalse(mapped is IOException)
        assertEquals("10.0.2.2", (mapped as PairAgain).server)
        assertTrue(mapped.message!!, mapped.message!!.contains("Pair 10.0.2.2 again"))
    }

    @Test
    fun other_answers_are_the_servers_refusal_and_dropped_connections_a_wait() {
        assertEquals(RemoteErrors.Kind.REFUSED, RemoteErrors.kind(403, IOException()))
        assertEquals(RemoteErrors.Kind.REFUSED, RemoteErrors.kind(400, IOException()))
        assertEquals(RemoteErrors.Kind.UNREACHABLE, RemoteErrors.kind(503, IOException()))
        assertEquals(RemoteErrors.Kind.UNREACHABLE, RemoteErrors.kind(null, ConnectException("refused")))
        // A handshake that failed for another reason than the certificate is a dropped connection.
        assertEquals(RemoteErrors.Kind.UNREACHABLE, RemoteErrors.kind(null, SSLHandshakeException("reset")))
        assertTrue(
            RemoteErrors.map("cast", "cast.attribute", "p", "https://10.0.2.2:9443", ConnectException("refused"))
                is ServerUnreachable
        )
    }

    @Test
    fun an_import_that_cannot_start_says_why() {
        val pair = RemoteErrors.startFailure("nas.local", 401, null, IOException("Companion HTTP 401"))
        assertTrue("$pair", pair is PairAgain)
        assertTrue(pair.message!!, pair.message!!.contains("Pair nas.local again"))
        assertEquals(
            "nas.local refused this import (forbidden). Try again, or keep it on the phone.",
            RemoteErrors.startFailure("nas.local", 403, "forbidden", IOException()).message,
        )
        assertEquals(
            "nas.local refused this import (HTTP 409). Try again, or keep it on the phone.",
            RemoteErrors.startFailure("nas.local", 409, null, IOException()).message,
        )
        assertEquals(
            "Cannot reach nas.local to start this import. Try again, or keep it on the phone.",
            RemoteErrors.startFailure("nas.local", null, null, ConnectException("refused")).message,
        )
        assertTrue(RemoteErrors.startFailure("nas.local", null, null, pinMismatch()) is PairAgain)
    }
}
