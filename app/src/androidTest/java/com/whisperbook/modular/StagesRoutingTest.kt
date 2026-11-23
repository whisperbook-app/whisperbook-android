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

        override fun execute(
            module: String,
            invocation: JSONObject,
            granted: List<JSONObject>,
            call: StageCall,
        ): JSONObject {
            calls++
            failure?.let { throw it }
            return result
        }
    }

    private lateinit var composition: NativeComposition

    @Before
    fun setUp() {
        composition = NativeComposition(InstrumentationRegistry.getInstrumentation().targetContext)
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
    fun unreachable_and_capable_runs_local() {
        val local = Fake()
        val remote = Fake(failure = ServerUnreachable("server", IOException("down")))
        run("cast", remoteAll, castDefault, local, remote)
        assertEquals(1, remote.calls)
        assertEquals(1, local.calls)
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

    companion object {
        fun done(result: JSONObject = JSONObject().put("output_refs", JSONArray())) = result
    }
}
