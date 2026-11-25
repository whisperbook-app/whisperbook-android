package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StagesRoutingTest {
    private class Fake(val result: JSONObject = done(), val failure: Exception? = null) : Stages {
        var calls = 0
        var lastCall: StageCall? = null

        override fun execute(
            module: String,
            invocation: JSONObject,
            granted: List<JSONObject>,
            call: StageCall,
        ): JSONObject {
            calls++
            lastCall = call
            failure?.let { throw it }
            return result
        }
    }

    /** A server paired now under [pairingId] (none when null) that holds everything. */
    private class Paired(private val pairingId: String?) : ServerFacts {
        override fun paired() = pairingId?.let { "https://nas.local:8443" to it }

        override fun ownBooks() = true

        override fun holds(profile: JSONObject) = true

        override fun refresh() {}

        override fun deleteBook(bookId: String, pairingId: String) {}
    }

    private lateinit var composition: NativeComposition

    @Before
    fun setUp() {
        composition = NativeComposition(InstrumentationRegistry.getInstrumentation().targetContext)
        // The routes below are pairing "p"'s, whatever this device is paired with.
        composition.serverFactsOverride = Paired("p")
    }

    @Test
    fun a_story_of_another_pairing_stops_and_never_runs_on_the_paired_server() {
        // Parked at the final review: a story's stages went to whichever server was paired now.
        // ADR 0021 (Q7): nor do they move to this phone on their own; the listener restarts the
        // story here, or pairs its server again.
        composition.serverFactsOverride = Paired("another")
        val local = Fake()
        val remote = Fake()
        for ((module, profile) in listOf("cast" to castDefault, "voice" to voiceSystem)) {
            val stopped =
                runCatching { run(module, remoteAll, profile, local, remote) }.exceptionOrNull()
            assertTrue("$module: $stopped", stopped is RouteUnpaired)
        }
        assertEquals(0, local.calls + remote.calls)
    }

    @Test
    fun an_unreadable_pairing_stops_and_never_waits() {
        // Review of the pairing fix: nothing can be sent without the pairing record, so a step is
        // not left waiting for a server it cannot reach; and it does not move here on its own.
        composition.serverFactsOverride =
            object : ServerFacts {
                override fun paired(): Pair<String, String>? = throw IOException("unreadable")

                override fun ownBooks() = true

                override fun holds(profile: JSONObject) = true

                override fun refresh() {}

                override fun deleteBook(bookId: String, pairingId: String) {}
            }
        val local = Fake()
        val remote = Fake()
        val stopped =
            runCatching { run("cast", remoteAll, castDefault, local, remote) }.exceptionOrNull()
        assertTrue("$stopped", stopped is RouteUnpaired)
        assertEquals(0, local.calls + remote.calls)
    }

    @Test
    fun a_story_of_another_pairing_stops_when_this_phone_cannot_run_it() {
        // The ranker pack is not installed on the test emulator, so this phone cannot run it.
        assumeFalse(ModelPacks(composition.context).installed(CastRouting.RANKER))
        val ranker = profile("en-speaker-ranker-v1", "whisperbook-cast")
        for (pairing in listOf("another", null)) {
            composition.serverFactsOverride = Paired(pairing)
            val local = Fake()
            val remote = Fake()
            val stopped =
                runCatching { run("cast", remoteAll, ranker, local, remote) }.exceptionOrNull()
            // Not "Waiting for": waiting cannot bring that server back; pairing it again can.
            assertTrue("$pairing: $stopped", stopped is RouteUnpaired)
            assertEquals(0, local.calls + remote.calls)
        }
    }

    private fun profile(id: String, adapter: String) =
        JSONObject()
            .put("profile_id", id)
            .put("adapter_id", adapter)
            .put("adapter_version", "1")
            .put("model_assets", JSONArray())
            .put("settings", JSONObject())

    private fun run(
        module: String,
        route: StageRoute,
        profile: JSONObject,
        local: Stages,
        remote: Stages,
    ): List<JSONObject> {
        composition.localStages = local
        composition.remoteStages = remote
        val operation = if (module == "voice") "voice.synthesize" else "cast.attribute"
        return composition.invoke(
            module,
            operation,
            JSONObject(),
            pinnedProfile = profile,
            route = route,
        )
    }

    private val castDefault
        get() = profile("default", "whisperbook-cast")

    private val voiceSystem
        get() = profile("android-system-tts-v1", "whisperbook-voice")

    private val remoteAll = StageRoute(setOf(Stage.CAST, Stage.VOICE), "p")

    @Test
    fun no_route_calls_local_only() {
        val local = Fake()
        val remote = Fake()
        run("cast", StageRoute.LOCAL, castDefault, local, remote)
        run("voice", StageRoute.LOCAL, voiceSystem, local, remote)
        assertEquals(2, local.calls)
        assertEquals(0, remote.calls)
    }

    @Test
    fun remote_cast_and_voice_go_remote() {
        val local = Fake()
        val remote = Fake()
        run("cast", remoteAll, castDefault, local, remote)
        run("voice", remoteAll, voiceSystem, local, remote)
        assertEquals(0, local.calls)
        assertEquals(2, remote.calls)
    }

    @Test
    fun unreachable_waits_even_when_this_phone_could_run_it() {
        // ADR 0021 (Q7): no silent fallback; the step waits for its server.
        val local = Fake()
        val remote = Fake(failure = ServerUnreachable("server", IOException("down")))
        val waiting =
            runCatching { run("cast", remoteAll, castDefault, local, remote) }.exceptionOrNull()
        assertTrue("$waiting", waiting is WaitingForServer)
        assertEquals(1, remote.calls)
        assertEquals(0, local.calls)
    }

    /** One Voice step of a passage whose earlier steps ran at [place]'s `madeAt`. */
    private fun voiceStep(
        operation: String,
        place: PassagePlace,
        local: Stages,
        remote: Stages,
    ): List<JSONObject> {
        composition.localStages = local
        composition.remoteStages = remote
        return composition.invoke(
            "voice",
            operation,
            JSONObject(),
            pinnedProfile = voiceSystem,
            route = remoteAll,
            place = place,
        )
    }

    @Test
    fun a_passage_records_where_its_first_step_ran() {
        val onServer = PassagePlace()
        voiceStep("voice.prepare", onServer, Fake(), Fake())
        assertEquals(Where.REMOTE, onServer.madeAt)
        // The server dropped: the first step waits for it, and nothing is recorded as made.
        val waiting = PassagePlace()
        val local = Fake()
        val stopped =
            runCatching {
                    voiceStep(
                        "voice.prepare",
                        waiting,
                        local,
                        Fake(failure = ServerUnreachable("server", IOException("down"))),
                    )
                }
                .exceptionOrNull()
        assertTrue("$stopped", stopped is WaitingForServer)
        assertEquals(0, local.calls)
        assertNull(waiting.madeAt)
    }

    @Test
    fun a_server_prepared_passage_is_never_synthesized_here() {
        // F-P1 (phone run 2026-11-24): the phone's Voice refuses a render request the server's
        // Voice
        // made. Since ADR 0021 (Q7) the passage waits for its server instead of moving here.
        val place = PassagePlace().apply { madeAt = Where.REMOTE }
        val local = Fake()
        val remote =
            Fake(failure = ServerUnreachable("server", IOException("unexpected end of stream")))
        val waiting =
            runCatching { voiceStep("voice.synthesize", place, local, remote) }.exceptionOrNull()
        assertTrue("$waiting", waiting is WaitingForServer)
        assertEquals(1, remote.calls)
        assertEquals(0, local.calls)
    }

    @Test
    fun a_server_prepared_passage_stops_when_its_pairing_is_refused() {
        val place = PassagePlace().apply { madeAt = Where.REMOTE }
        val local = Fake()
        val refused =
            Fake(
                failure =
                    RemoteErrors.map(
                        "voice",
                        "voice.synthesize",
                        "p",
                        "https://nas.local:8443",
                        CompanionClient.HttpException(401, JSONObject()),
                    )
            )
        val stopped =
            runCatching { voiceStep("voice.synthesize", place, local, refused) }.exceptionOrNull()
        assertTrue("$stopped", stopped is PairAgain)
        assertEquals(0, local.calls)
    }

    @Test
    fun a_passage_prepared_here_stays_here_when_the_server_is_back() {
        val place = PassagePlace().apply { madeAt = Where.LOCAL }
        val local = Fake()
        val remote = Fake()
        voiceStep("voice.synthesize", place, local, remote)
        assertEquals(1, local.calls)
        assertEquals(0, remote.calls)
        assertEquals(Where.LOCAL, place.madeAt)
    }

    @Test
    fun a_server_prepared_passage_is_synthesized_on_the_server() {
        val place = PassagePlace().apply { madeAt = Where.REMOTE }
        val local = Fake()
        val remote = Fake()
        voiceStep("voice.synthesize", place, local, remote)
        assertEquals(0, local.calls)
        assertEquals(1, remote.calls)
    }

    @Test
    fun unreachable_and_not_capable_waits() {
        // The ranker pack is not installed on the test emulator, so this phone cannot run it.
        assumeFalse(ModelPacks(composition.context).installed(CastRouting.RANKER))
        val local = Fake()
        val remote = Fake(failure = ServerUnreachable("server", IOException("down")))
        val waiting =
            runCatching {
                    run(
                        "cast",
                        remoteAll,
                        profile("en-speaker-ranker-v1", "whisperbook-cast"),
                        local,
                        remote,
                    )
                }
                .exceptionOrNull()
        assertTrue("$waiting", waiting is WaitingForServer)
        assertEquals(0, local.calls)
    }

    /** A server that no longer accepts this phone's token: every question is answered 401. */
    private class Revoked : ServerFacts {
        override fun paired() = "https://nas.local:8443" to "p"

        override fun ownBooks(): Boolean = throw CompanionClient.HttpException(401, JSONObject())

        override fun holds(profile: JSONObject): Boolean =
            throw CompanionClient.HttpException(401, JSONObject())

        override fun refresh() {}

        override fun deleteBook(bookId: String, pairingId: String) {}
    }

    private fun withModel(profile: JSONObject) =
        profile.put(
            "model_assets",
            JSONArray()
                .put(
                    JSONObject()
                        .put("schema_id", "whisperbook.model_file")
                        .put("schema_version", 1)
                        .put("sha256", "c".repeat(64))
                        .put("media_type", "application/octet-stream")
                        .put("byte_length", 4)
                ),
        )

    @Test
    fun a_refused_pairing_stops_with_pair_again_even_when_this_phone_could_run_it() {
        // The ranker pack is not installed on the test emulator, so this phone cannot run it.
        assumeFalse(ModelPacks(composition.context).installed(CastRouting.RANKER))
        composition.serverFactsOverride = Revoked()
        val local = Fake()
        val remote = Fake()
        val stopped =
            runCatching {
                    run(
                        "cast",
                        remoteAll,
                        withModel(profile("en-speaker-ranker-v1", "whisperbook-cast")),
                        local,
                        remote,
                    )
                }
                .exceptionOrNull()
        // Not "Waiting for": only a new pairing helps.
        assertTrue("$stopped", stopped is PairAgain)
        assertEquals(0, local.calls + remote.calls)
        // ADR 0021 (Q7): a step this phone could run stops too; it never moves here on its own.
        assertTrue(
            runCatching {
                    run(
                        "cast",
                        remoteAll,
                        withModel(profile("default", "whisperbook-cast")),
                        local,
                        remote,
                    )
                }
                .exceptionOrNull() is PairAgain
        )
        assertEquals(0, local.calls + remote.calls)
        // A 401 answered to the call itself, likewise.
        composition.serverFactsOverride = Paired("p")
        val answered401 =
            Fake(
                failure =
                    RemoteErrors.map(
                        "cast",
                        "cast.attribute",
                        "p",
                        "https://nas.local:8443",
                        CompanionClient.HttpException(401, JSONObject()),
                    )
            )
        assertTrue(
            runCatching {
                    run(
                        "cast",
                        remoteAll,
                        profile("en-speaker-ranker-v1", "whisperbook-cast"),
                        local,
                        answered401,
                    )
                }
                .exceptionOrNull() is PairAgain
        )
        assertTrue(
            runCatching { run("cast", remoteAll, castDefault, local, answered401) }
                .exceptionOrNull() is PairAgain
        )
        assertEquals(0, local.calls)
    }

    @Test
    fun voice_quality_screening_applies_to_remote_results() {
        val flagged =
            done(
                JSONObject()
                    .put("output_refs", JSONArray())
                    .put(
                        "quality_observations",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("code", "mostly_silent_audio")
                                    .put("message", "silent")
                            ),
                    )
            )
        val failure =
            runCatching { run("voice", remoteAll, voiceSystem, Fake(), Fake(flagged)) }
                .exceptionOrNull()
        assertTrue("$failure", failure?.message?.startsWith("audio_quality:") == true)
    }

    @Test
    fun no_route_never_asks_routing_or_builds_client() {
        // The Supertonic pack is not installed on the test emulator: a book with no route must
        // still reach the local stages.
        assumeFalse(ModelPacks(composition.context).installed("voice"))
        val local = Fake()
        composition.localStages = local
        composition.invoke(
            "voice",
            "voice.synthesize",
            JSONObject(),
            pinnedProfile = profile("supertonic3-v1", "whisperbook-voice"),
        )
        assertEquals(1, local.calls)
        assertEquals(0, composition.routingChecks)
        assertEquals(0, composition.remoteClientBuilds)
    }

    @Test
    fun prepared_remote_voice_timing_carries_the_book_scope() {
        val local = Fake()
        val remote = Fake()
        composition.localStages = local
        composition.remoteStages = remote
        composition.preparedInvocation(
            "voice",
            "voice.timing",
            JSONObject(),
            emptyList(),
            JSONObject(),
            voiceSystem,
            remoteAll,
            "book-1",
        )()
        assertEquals(1, remote.calls)
        assertEquals("book-1", remote.lastCall?.bookId)
        assertEquals(0, local.calls)
    }

    @Test
    fun a_local_io_failure_is_not_the_servers_and_propagates() {
        assumeFalse(ModelPacks(composition.context).installed(CastRouting.RANKER))
        val local = Fake()
        val remote = Fake(failure = IOException("disk full"))
        val failure =
            runCatching {
                    run(
                        "cast",
                        remoteAll,
                        profile("en-speaker-ranker-v1", "whisperbook-cast"),
                        local,
                        remote,
                    )
                }
                .exceptionOrNull()
        assertTrue("$failure", failure is IOException && failure !is ServerUnreachable)
        assertEquals(0, local.calls)
    }

    @Test
    fun transport_failures_wait_when_not_capable() {
        assumeFalse(ModelPacks(composition.context).installed(CastRouting.RANKER))
        for (cause in
            listOf<IOException>(
                java.net.ConnectException("refused"),
                java.net.SocketTimeoutException("slow"),
                // A server stopped mid-request, as OkHttp reports it (D2 F5).
                IOException(
                    "unexpected end of stream on com.android.okhttp.Address@1",
                    java.io.EOFException(),
                ),
            )) {
            val mapped = RemoteErrors.map("cast", "cast.attribute", "p", "server", cause)
            assertTrue("$mapped", mapped is ServerUnreachable)
            val remote = Fake(failure = mapped)
            val waiting =
                runCatching {
                        run(
                            "cast",
                            remoteAll,
                            profile("en-speaker-ranker-v1", "whisperbook-cast"),
                            Fake(),
                            remote,
                        )
                    }
                    .exceptionOrNull()
            assertTrue("$waiting", waiting is WaitingForServer)
        }
    }

    @Test
    fun remote_errors_map_by_what_they_mean() {
        fun map(e: IOException) = RemoteErrors.map("voice", "voice.timing", "prof", "server", e)
        // A dropped connection is the server being away; only a tagged local failure propagates.
        assertTrue(map(IOException("unexpected end of stream")) is ServerUnreachable)
        val disk = IOException("disk")
        assertSame(
            disk,
            RemoteErrors.map("voice", "voice.timing", "prof", "server", disk, localFailure = disk),
        )
        assertTrue(map(java.net.UnknownHostException("x")) is ServerUnreachable)
        assertTrue(map(javax.net.ssl.SSLHandshakeException("x")) is ServerUnreachable)
        assertTrue(map(java.net.SocketException("reset")) is ServerUnreachable)
        for (status in listOf(502, 503, 504)) assertTrue(
            map(CompanionClient.HttpException(status, JSONObject())) is ServerUnreachable
        )
        // A revoked or rotated token: pair again, never wait.
        assertTrue(map(CompanionClient.HttpException(401, JSONObject())) is PairAgain)
        // A certificate that is not the pinned one, as the handshake reports it.
        assertTrue(
            map(
                javax.net.ssl.SSLHandshakeException("x").apply {
                    initCause(
                        java.security.cert.CertificateException(
                            "Companion certificate fingerprint mismatch"
                        )
                    )
                }
            )
                is PairAgain
        )
        val http =
            map(
                CompanionClient.HttpException(
                    400,
                    JSONObject().put("error", JSONObject().put("code", "bad").put("message", "no")),
                )
            )
                as ProcessorFailure
        assertEquals("bad", http.code)
        assertEquals("prof", http.profileId)
        val remote =
            map(
                CompanionClient.RemoteExecutionException(
                    JSONObject().put("code", "failed_x").put("message", "boom"),
                    JSONObject(),
                )
            )
                as ProcessorFailure
        assertEquals("failed_x", remote.code)
        assertEquals("boom", remote.detail)
        assertEquals("voice", remote.module)
    }

    companion object {
        fun done(result: JSONObject = JSONObject().put("output_refs", JSONArray())) = result
    }
}
