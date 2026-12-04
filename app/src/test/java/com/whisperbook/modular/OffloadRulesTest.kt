package com.whisperbook.modular

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class OffloadRulesTest {
    private class Journal : UploadJournal {
        val shas = mutableSetOf<String>()
        var clears = 0

        override fun uploaded(): Set<String> = shas.toSet()

        override fun record(sha: String) {
            shas += sha
        }

        override fun clear() {
            shas.clear()
            clears++
        }
    }

    private fun run(
        journal: Journal,
        inputs: List<String>,
        resident: Set<String> = emptySet(),
        puts: MutableList<String>,
        send: () -> String = { "ok" },
        lost: (IOException) -> Boolean = { false },
        prepares: MutableList<Boolean> = mutableListOf(),
    ) =
        Offload.submit(
            inputs,
            resident,
            journal,
            upload = { puts += it },
            prepare = { prepares += it },
            send = send,
            lost = lost,
        )

    @Test
    fun second_execute_uploads_nothing_new() {
        val journal = Journal()
        val puts = mutableListOf<String>()
        run(journal, listOf("a", "b"), puts = puts)
        assertEquals(listOf("a", "b"), puts)
        run(journal, listOf("a", "b"), puts = puts)
        assertEquals(2, puts.size)
        run(journal, listOf("a", "b", "c"), puts = puts)
        assertEquals(listOf("a", "b", "c"), puts)
    }

    @Test
    fun resident_model_assets_are_never_uploaded() {
        val journal = Journal()
        val puts = mutableListOf<String>()
        run(journal, listOf("model", "a"), resident = setOf("model"), puts = puts)
        assertEquals(listOf("a"), puts)
        assertFalse("model" in journal.uploaded())
    }

    @Test
    fun lost_server_artifacts_are_uploaded_again_once() {
        val journal = Journal()
        val puts = mutableListOf<String>()
        val prepares = mutableListOf<Boolean>()
        run(journal, listOf("a", "b"), puts = puts, prepares = prepares)
        var sends = 0
        val result =
            run(
                journal,
                listOf("a", "b"),
                puts = puts,
                prepares = prepares,
                send = {
                    if (sends++ == 0) throw IOException("undeclared_artifact")
                    "ok"
                },
                lost = { it.message == "undeclared_artifact" },
            )
        assertEquals("ok", result)
        assertEquals(listOf("a", "b", "a", "b"), puts)
        assertEquals(1, journal.clears)
        assertEquals(listOf(false, false, true), prepares)
        // A second failure is the server's answer: no third try.
        try {
            run(
                journal,
                listOf("a"),
                puts = puts,
                send = { throw IOException("undeclared_artifact") },
                lost = { true },
            )
            fail("expected the failure")
        } catch (_: IOException) {}
        assertEquals(2, journal.clears)
        // Other failures are not retried.
        val before = puts.size
        try {
            run(journal, listOf("zz"), puts = puts, send = { throw IOException("x") })
            fail()
        } catch (_: IOException) {}
        assertEquals(before + 1, puts.size)
        assertEquals(2, journal.clears)
    }

    @Test
    fun lost_artifact_statuses() {
        assertTrue(Offload.isLostArtifact(409, "undeclared_artifact"))
        assertTrue(Offload.isLostArtifact(403, "forbidden"))
        assertTrue(Offload.isLostArtifact(404, null))
        assertFalse(Offload.isLostArtifact(409, "quota_exceeded"))
        assertFalse(Offload.isLostArtifact(500, null))
    }

    @Test
    fun voice_operations_are_accepted_french_voice_refused() {
        val none = { _: String, _: List<String> -> false }
        Offload.checkProfile(
            "voice.render",
            "supertonic3-v2",
            "whisperbook-voice",
            emptyList(),
            none,
        )
        Offload.checkProfile(
            "voice.preview",
            "supertonic3-v2",
            "whisperbook-voice",
            emptyList(),
            none,
        )
        Offload.checkProfile("cast.attribute", "en-speaker-ranker-v2", "whisperbook-cast", emptyList(), none)
        Offload.checkProfile(
            "document.prepare",
            "default",
            "whisperbook-document",
            emptyList(),
            none,
        )
        val refusal =
            try {
                Offload.checkProfile(
                    "voice.render",
                    "piper-fr-v2",
                    "whisperbook-voice",
                    emptyList(),
                    none,
                )
                null
            } catch (e: IllegalArgumentException) {
                e.message
            }
        assertEquals("French voices stay on the phone", refusal)
        for (bad in listOf("render.audio", "conductor.execute", "voice", "castle.x")) try {
            Offload.checkProfile(bad, "default", "whisperbook-voice", emptyList(), none)
            fail(bad)
        } catch (_: IllegalArgumentException) {}
        // The adapter must be the operation's own.
        try {
            Offload.checkProfile("cast.segment", "default", "whisperbook-voice", emptyList(), none)
            fail()
        } catch (_: IllegalArgumentException) {}
        // A pinned profile needs its model assets held by the server.
        val holds = { adapter: String, shas: List<String> ->
            adapter == "whisperbook-cast" && shas.all { it == "m1" }
        }
        Offload.checkProfile("cast.attribute", "gpu-v1", "whisperbook-cast", listOf("m1"), holds)
        try {
            Offload.checkProfile(
                "cast.attribute",
                "gpu-v1",
                "whisperbook-cast",
                listOf("m2"),
                holds,
            )
            fail()
        } catch (_: IllegalArgumentException) {}
    }

    @Test
    fun holds_needs_every_asset_resident() {
        assertTrue(Offload.holds(setOf("a", "b"), listOf("a")))
        assertFalse(Offload.holds(setOf("a"), listOf("a", "b")))
        assertFalse(Offload.holds(null, listOf("a")))
        assertTrue(Offload.holds(null, emptyList()))
    }

    @Test
    fun resident_model_reference_has_no_size_cap() {
        assertTrue(Offload.referenceSizeOk(603_161_133L, resident = true))
        assertTrue(Offload.referenceSizeOk(2_497_280_736L, resident = true))
        assertTrue(Offload.referenceSizeOk(1L, resident = true))
        assertFalse(Offload.referenceSizeOk(0L, resident = true))
        assertFalse(Offload.referenceSizeOk(-1L, resident = true))
    }

    @Test
    fun uploaded_artifact_over_64_mib_is_refused() {
        val cap = 64L * 1024 * 1024
        assertTrue(Offload.referenceSizeOk(cap, resident = false))
        assertTrue(Offload.referenceSizeOk(0L, resident = false))
        assertFalse(Offload.referenceSizeOk(cap + 1, resident = false))
        assertFalse(Offload.referenceSizeOk(603_161_133L, resident = false))
    }

    @Test
    fun schema_version_two_reference_is_valid() {
        assertTrue(Offload.schemaVersionOk(1))
        assertTrue(Offload.schemaVersionOk(2))
        assertTrue(Offload.schemaVersionOk(7L))
    }

    @Test
    fun schema_version_zero_is_refused() {
        assertFalse(Offload.schemaVersionOk(0))
        assertFalse(Offload.schemaVersionOk(-1))
        assertFalse(Offload.schemaVersionOk(1.5))
        assertFalse(Offload.schemaVersionOk("2"))
        assertFalse(Offload.schemaVersionOk(null))
    }

    private fun mapped(e: IOException, local: IOException? = null) =
        RemoteErrors.map("cast", "cast.segment", "p", "https://nas:8443", e, local)

    @Test
    fun unexpected_end_of_stream_is_unreachable() {
        val dropped = IOException("unexpected end of stream on Address", java.io.EOFException())
        assertTrue(mapped(dropped) is ServerUnreachable)
        assertTrue(mapped(java.io.EOFException()) is ServerUnreachable)
        assertTrue(
            mapped(java.net.ProtocolException("unexpected end of stream")) is ServerUnreachable
        )
        assertTrue(mapped(IOException("Canceled")) is ServerUnreachable)
    }

    @Test
    fun a_tagged_local_failure_still_propagates() {
        val disk = IOException("No space left on device")
        assertSame(disk, mapped(disk, local = disk))
        // Another failure with the same text is the transport's.
        assertTrue(
            mapped(IOException("No space left on device"), local = disk) is ServerUnreachable
        )
    }

    @Test
    fun an_interruption_is_not_the_server_being_away() {
        for (stop in
            listOf<IOException>(
                java.io.InterruptedIOException("interrupted"),
                java.nio.channels.FileLockInterruptionException(),
            )) {
            assertTrue("$stop", mapped(stop) is java.util.concurrent.CancellationException)
            assertTrue("the interrupt stays set", Thread.interrupted())
        }
        // A timeout is the server being away, and a plain "Canceled" is a transport failure.
        assertTrue(mapped(java.net.SocketTimeoutException("slow")) is ServerUnreachable)
        assertFalse(Thread.interrupted())
    }

    private val vectorEstimator = "e".repeat(64)

    @Test
    fun a_nested_held_model_reference_is_not_capped() {
        // The profile's 78 MB vector estimator inside voice.prepare's render_request: held, so
        // never
        // downloaded and never capped.
        assertEquals(
            Offload.Nested.HELD,
            Offload.nestedReference(vectorEstimator, 78_400_833L, setOf(vectorEstimator)),
        )
        assertEquals(
            Offload.Nested.HELD,
            Offload.nestedReference(vectorEstimator, 2_497_280_736L, setOf(vectorEstimator)),
        )
        // A small nested reference that is not a model file is downloaded and verified as before.
        assertEquals(
            Offload.Nested.FETCH,
            Offload.nestedReference("f".repeat(64), 2_535L, setOf(vectorEstimator)),
        )
    }

    @Test
    fun a_nested_unheld_large_reference_is_still_refused() {
        assertEquals(
            Offload.Nested.REFUSED,
            Offload.nestedReference(vectorEstimator, 78_400_833L, emptySet()),
        )
        assertEquals(
            Offload.Nested.REFUSED,
            Offload.nestedReference("f".repeat(64), 78_400_833L, setOf(vectorEstimator)),
        )
        // Held but empty is no model file: it is treated like any other small reference.
        assertEquals(
            Offload.Nested.FETCH,
            Offload.nestedReference(vectorEstimator, 0L, setOf(vectorEstimator)),
        )
    }

    @Test
    fun a_retryable_failure_is_retried_up_to_max_attempts() {
        // The server's max_attempts is 3: after attempts 1 and 2 fail, a retry; after 3, the
        // failure.
        assertTrue(Offload.shouldRetry(retryable = true, attempt = 1, maxAttempts = 3))
        assertTrue(Offload.shouldRetry(retryable = true, attempt = 2, maxAttempts = 3))
        assertFalse(Offload.shouldRetry(retryable = true, attempt = 3, maxAttempts = 3))
        assertEquals(1, Offload.attemptOf("exec-1-attempt-1"))
        assertEquals(12, Offload.attemptOf("0f-attempt-12"))
        // No limit stated, no retry.
        assertFalse(Offload.shouldRetry(retryable = true, attempt = 1, maxAttempts = 0))
    }

    @Test
    fun a_non_retryable_failure_is_not_retried() {
        assertFalse(Offload.shouldRetry(retryable = false, attempt = 1, maxAttempts = 3))
        assertFalse(Offload.shouldRetry(retryable = false, attempt = 1, maxAttempts = 100))
    }

    // A pairing is the device name and the server's certificate; the address is not part of it.
    private val home = Offload.Pairing("phone", "a".repeat(64))

    @Test
    fun pairing_again_as_the_same_client_with_the_same_server_keeps_the_pairing_id() {
        // Companion's invite rotation: the same client, its books kept, a new token; at any
        // address (the server moved), with the fingerprint in either case.
        assertEquals("p-1", Offload.pairingIdFor(listOf(home to "p-1"), home) { "fresh" })
        assertEquals(
            "p-1",
            Offload.pairingIdFor(listOf(home to "p-1"), home.copy(pin = "A".repeat(64))) { "fresh" },
        )
    }

    @Test
    fun a_different_server_under_the_same_device_name_gets_a_new_pairing() {
        // Parked at the final review: the device name alone let another server inherit the stories'
        // routes and the deletions owed to the first. Its review: nor is the address enough
        // (another
        // server can answer there); the certificate is the server's identity.
        assertEquals(
            "fresh",
            Offload.pairingIdFor(listOf(home to "p-1"), home.copy(pin = "c".repeat(64))) { "fresh" },
        )
        // Another client, or nothing paired: a new pairing.
        assertEquals(
            "fresh",
            Offload.pairingIdFor(listOf(home to "p-1"), home.copy(clientId = "tablet")) { "fresh" },
        )
        assertEquals("fresh", Offload.pairingIdFor(emptyList(), home) { "fresh" })
        // A pairing saved with no id has none to give.
        assertEquals("fresh", Offload.pairingIdFor(listOf(home to ""), home) { "fresh" })
    }

    @Test
    fun a_server_paired_again_after_another_gets_its_own_pairing_id_back() {
        // Its review: a story of server A stopped for good once B was paired, even after A was
        // paired
        // again; the phone now remembers its earlier pairings (no tokens), the latest first.
        val other = home.copy(pin = "c".repeat(64))
        val known = listOf(home to "p-a", other to "p-b")
        assertEquals("p-a", Offload.pairingIdFor(known, home) { "fresh" })
        assertEquals("p-b", Offload.pairingIdFor(known, other) { "fresh" })
        assertEquals(
            "p-a2",
            Offload.pairingIdFor(listOf(home to "p-a", home to "p-a2"), home) { "fresh" },
        )
    }

    @Test
    fun a_pairing_as_another_client_or_with_another_server_replaces_the_current_one() {
        assertFalse(Offload.replacesPairing(null, home))
        assertFalse(Offload.replacesPairing(home, home))
        assertTrue(Offload.replacesPairing(home, home.copy(clientId = "tablet")))
        // Another certificate is another server, even at the same address.
        assertTrue(Offload.replacesPairing(home, home.copy(pin = "c".repeat(64))))
    }

    @Test
    fun a_failure_that_is_not_retried_is_forgotten_so_the_next_try_is_a_new_execution() {
        // Retryable with attempts left: a new attempt of the same execution.
        assertEquals(
            Offload.AfterFailure.RETRY,
            Offload.afterFailure(
                cancelled = false,
                retryable = true,
                attempt = 1,
                lastRetried = 0,
                maxAttempts = 3,
            ),
        )
        // Not retryable, attempts used up, or cancelled: no output exists, so the saved execution
        // goes and "Try again" submits a new one.
        assertEquals(
            Offload.AfterFailure.FORGET,
            Offload.afterFailure(
                cancelled = false,
                retryable = false,
                attempt = 1,
                lastRetried = 0,
                maxAttempts = 3,
            ),
        )
        assertEquals(
            Offload.AfterFailure.FORGET,
            Offload.afterFailure(
                cancelled = false,
                retryable = true,
                attempt = 3,
                lastRetried = 0,
                maxAttempts = 3,
            ),
        )
        assertEquals(
            Offload.AfterFailure.FORGET,
            Offload.afterFailure(
                cancelled = true,
                retryable = true,
                attempt = 1,
                lastRetried = 0,
                maxAttempts = 3,
            ),
        )
        // The attempt a retry was just sent for, seen again: thrown as it is, the execution kept
        // (its next attempt may still run).
        assertEquals(
            Offload.AfterFailure.KEEP,
            Offload.afterFailure(
                cancelled = false,
                retryable = true,
                attempt = 1,
                lastRetried = 1,
                maxAttempts = 3,
            ),
        )
    }

    // Releasing a collected job (Companion 0.3.0, ADR 0021): the server keeps no book state.
    @Test
    fun aCollectedJobIsReleasedThenForgotten() {
        val calls = mutableListOf<String>()
        val forgotten =
            Offload.release(
                serverReleases = true,
                delete = { calls += "delete" },
                gone = { false },
                forget = { calls += "forget" },
            )
        assertTrue(forgotten)
        assertEquals(listOf("delete", "forget"), calls)
    }

    @Test
    fun aJobTheServerNoLongerHasIsForgottenToo() {
        val calls = mutableListOf<String>()
        val forgotten =
            Offload.release(
                serverReleases = true,
                delete = { throw IOException("Companion HTTP 404") },
                gone = { true },
                forget = { calls += "forget" },
            )
        assertTrue(forgotten)
        assertEquals(listOf("forget"), calls)
    }

    @Test
    fun anUnreachableServerKeepsTheSavedJobForItsRetentionToEnd() {
        var forgot = false
        val forgotten =
            Offload.release(
                serverReleases = true,
                delete = { throw IOException("unreachable") },
                gone = { false },
                forget = { forgot = true },
            )
        assertFalse(forgotten)
        assertFalse(forgot)
    }

    @Test
    fun anOlderServerIsNeverAskedToRelease() {
        var asked = false
        assertFalse(
            Offload.release(
                serverReleases = false,
                delete = { asked = true },
                gone = { false },
                forget = {},
            )
        )
        assertFalse(asked)
        assertTrue(Offload.releasesJobs(setOf("workers", "job_retention_seconds")))
        assertFalse(Offload.releasesJobs(setOf("workers", "max_bytes_per_client")))
    }

    @Test
    fun aServerThatForgotAJobRestartsItsHistory() {
        assertTrue(Offload.historyRestarted(savedCursor = 5, nextCursor = 0))
        assertFalse(Offload.historyRestarted(savedCursor = 0, nextCursor = 0))
        assertFalse(Offload.historyRestarted(savedCursor = 3, nextCursor = 7))
    }
}
