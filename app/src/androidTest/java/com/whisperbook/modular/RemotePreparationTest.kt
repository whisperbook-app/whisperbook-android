package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.whisperbook.modular.ui.PreparationNotice
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A book whose Cast or Voice run on a paired server waits for it, quietly, and paces only local work. */
@RunWith(AndroidJUnit4::class)
class RemotePreparationTest {
    private class Answering(private val unreachable: Int) : Stages {
        var calls = 0
        var answers = 0

        override fun execute(
            module: String,
            invocation: JSONObject,
            granted: List<JSONObject>,
            call: StageCall,
        ): JSONObject {
            calls++
            if (calls <= unreachable) throw ServerUnreachable("https://nas.local:8443", IOException("down"))
            answers++
            return JSONObject().put("output_refs", JSONArray().put(JSONObject().put("sha256", "one")))
        }
    }

    private lateinit var composition: NativeComposition

    @Before
    fun setUp() {
        composition = NativeComposition(InstrumentationRegistry.getInstrumentation().targetContext)
    }

    private val ranker =
        JSONObject()
            .put("profile_id", "en-speaker-ranker-v1")
            .put("adapter_id", "whisperbook-cast")
            .put("adapter_version", "1")
            .put("model_assets", JSONArray())
            .put("settings", JSONObject())

    @Test
    fun unreachable_then_back_resumes_without_duplicates() {
        // The ranker pack is not on the test emulator: this phone cannot run the step, so it waits.
        assumeFalse(ModelPacks(composition.context).installed(CastRouting.RANKER))
        val remote = Answering(unreachable = 3)
        val local = Answering(unreachable = 0)
        composition.remoteStages = remote
        composition.localStages = local
        val said = mutableListOf<String>()
        val slept = mutableListOf<Long>()
        var refreshed = 0
        var resumed = 0
        composition.serverWait =
            ServerWait(
                active = { true },
                waiting = { said += it },
                refresh = { refreshed++ },
                resumed = { resumed++ },
                sleep = { slept += it },
            )
        val out =
            composition.invoke(
                "cast",
                "cast.attribute",
                JSONObject(),
                pinnedProfile = ranker,
                route = StageRoute(setOf(Stage.CAST), "p"),
            )
        assertEquals(1, out.size)
        assertEquals("the step ran once on the server", 1, remote.answers)
        assertEquals("never on this phone", 0, local.calls)
        assertEquals(listOf("nas.local", "nas.local", "nas.local"), said)
        assertEquals(listOf(5_000L, 10_000L, 20_000L), slept)
        assertEquals("capabilities are asked again before each retry", 3, refreshed)
        assertEquals(1, resumed)
    }

    @Test
    fun waiting_ends_when_the_service_stops() {
        assumeFalse(ModelPacks(composition.context).installed(CastRouting.RANKER))
        composition.remoteStages = Answering(unreachable = Int.MAX_VALUE)
        var active = true
        composition.serverWait =
            ServerWait(
                active = { active },
                waiting = {},
                refresh = {},
                resumed = {},
                sleep = { active = false },
            )
        val ended =
            runCatching {
                    composition.invoke(
                        "cast",
                        "cast.attribute",
                        JSONObject(),
                        pinnedProfile = ranker,
                        route = StageRoute(setOf(Stage.CAST), "p"),
                    )
                }
                .exceptionOrNull()
        assertTrue(ended.toString(), ended is java.util.concurrent.CancellationException)
    }

    @Test
    fun waiting_is_not_an_error_notice() {
        val waiting =
            JSONObject()
                .put("state", "waiting")
                .put("server", "nas.local")
                .put("message", "Waiting for nas.local")
                .put("updated_at", 7L)
        val quiet = PreparationNotice.of(waiting, closedAt = 0L, tryAgain = "Try again", onTryAgain = {})
        assertNotNull(quiet)
        assertFalse(quiet!!.problem)
        assertNull(quiet.action)
        assertEquals("Waiting for nas.local", quiet.text)
        assertNull("a closed note stays closed", PreparationNotice.of(waiting, 7L, "Try again", {}))
        val failed = JSONObject(waiting.toString()).put("state", "error").put("message", "No")
        val problem = PreparationNotice.of(failed, 0L, "Try again", {})!!
        assertTrue(problem.problem)
        assertEquals("Try again", problem.action)
    }

    @Test
    fun heat_pace_is_skipped_for_remote_steps() {
        val slept = mutableListOf<Long>()
        val hot =
            object : HeatPace.Sensor {
                override fun status() = HeatPace.MODERATE
                override fun headroom(forecastSeconds: Int) = 1.2f
                override fun moderateHeadroom(): Float? = 0.9666667f
            }
        val pace = HeatPace(hot, clock = { slept.sum() }, sleep = { slept += it })
        var told = 0
        runBlocking {
            assertEquals(0L, pace.before(Where.REMOTE) { told++ })
            assertEquals(0L, pace.before(Where.WAIT) { told++ })
        }
        assertTrue("no wait and no rest for steps that run on the server", slept.isEmpty() && told == 0)
        runBlocking { assertTrue(pace.before(Where.LOCAL) { told++ } > 0) }
        assertEquals(1, told)
        assertFalse(slept.isEmpty())
    }

    @Test
    fun a_book_with_no_route_asks_nothing_and_is_paced() {
        val before = composition.routingChecks
        val where =
            composition.stageWhere("voice", StageRoute.LOCAL, JSONObject().put("profile_id", "android-system-tts-v1"))
        assertEquals(Where.LOCAL, where)
        assertEquals(before, composition.routingChecks)
    }
}
