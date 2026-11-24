package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.whisperbook.modular.ui.PreparationNotice
import java.io.IOException
import java.util.UUID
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
    private class Answering(
        private val unreachable: Int,
        /** What a request that fails raises: the transport's own failure, mapped as the app maps it. */
        private val failure: () -> Exception = {
            ServerUnreachable("https://nas.local:8443", IOException("down"))
        },
    ) : Stages {
        var calls = 0
        var answers = 0

        override fun execute(
            module: String,
            invocation: JSONObject,
            granted: List<JSONObject>,
            call: StageCall,
        ): JSONObject {
            calls++
            if (calls <= unreachable) throw failure()
            answers++
            return JSONObject().put("output_refs", JSONArray().put(JSONObject().put("sha256", "one")))
        }
    }

    private lateinit var composition: NativeComposition

    @Before
    fun setUp() {
        composition = NativeComposition(InstrumentationRegistry.getInstrumentation().targetContext)
        // The routes below are pairing "p"'s, whatever this device is paired with.
        composition.serverFactsOverride =
            object : ServerFacts {
                override fun paired() = "https://nas.local:8443" to "p"

                override fun ownBooks() = true

                override fun holds(profile: JSONObject) = true

                override fun refresh() {}

                override fun deleteBook(bookId: String, pairingId: String) {}
            }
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
        // What the services write for these events: waiting, then preparing again, then ready.
        val states = mutableListOf<String>()
        composition.serverWait =
            ServerWait(
                active = { true },
                waiting = {
                    said += it
                    states += "waiting"
                },
                refresh = { refreshed++ },
                resumed = {
                    resumed++
                    states += "preparing"
                },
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
        states += "ready"
        assertEquals(listOf("waiting", "waiting", "waiting", "preparing", "ready"), states)
        assertEquals("the result is recorded once", "one", out.single().getString("sha256"))
    }

    @Test
    fun the_chapter_step_shows_the_waiting_note_and_goes_back_when_the_server_answers() {
        assumeFalse(ModelPacks(composition.context).installed(CastRouting.RANKER))
        // This test's own books go with it (and any an earlier run left); the listener's stay.
        fun removeOwnBooks() =
            composition.books().forEach {
                if (it.optString("name").startsWith("Chapter wait ")) composition.deleteBook(it.getString("id"))
            }
        removeOwnBooks()
        val book = composition.importText("Chapter wait ${UUID.randomUUID()}.txt", MainActivity.SAMPLE_EN, "en")
        val bookId = book.getString("id")
        try {
            chapterStepWaits(book, bookId)
        } finally {
            removeOwnBooks()
        }
    }

    private fun chapterStepWaits(book: JSONObject, bookId: String) {
        val chapter = book.getJSONObject("reading").getJSONArray("chapters").getJSONObject(0).getString("chapter_id")
        val status = java.io.File(composition.home, "preparation.json")
        fun state() = JSONObject(status.readText()).let { it.getString("state") to it.getString("message") }
        val seen = mutableListOf<Pair<String, String>>()
        composition.remoteStages = Answering(unreachable = 2)
        composition.localStages = Answering(unreachable = 0)
        composition.serverWait =
            ChapterPipeline.chapterWait(
                composition,
                bookId,
                chapter,
                active = { true },
                waitingText = { composition.context.getString(R.string.waiting_for_server, it) },
                sleep = { seen += state() },
            )
        composition.invoke(
            "cast",
            "cast.attribute",
            JSONObject(),
            pinnedProfile = ranker,
            route = StageRoute(setOf(Stage.CAST), "p"),
        )
        // While it waited: the quiet note, not the chapter message.
        assertEquals(listOf("waiting" to "Waiting for nas.local", "waiting" to "Waiting for nas.local"), seen)
        // Resumed: the chapter step's own message again.
        assertEquals("preparing" to ChapterPipeline.UNDERSTANDING, state())
    }

    @Test
    fun a_connection_that_ends_mid_request_is_waited_for_in_preparation() {
        assumeFalse(ModelPacks(composition.context).installed(CastRouting.RANKER))
        // What OkHttp raises when a stopped server ends a request (D2 F5), through the app's mapping.
        val remote =
            Answering(
                unreachable = 2,
                failure = {
                    RemoteErrors.map(
                        "cast",
                        "cast.attribute",
                        "p",
                        "https://nas.local:8443",
                        IOException("unexpected end of stream on com.android.okhttp.Address@1", java.io.EOFException()),
                    )
                },
            )
        val local = Answering(unreachable = 0)
        composition.remoteStages = remote
        composition.localStages = local
        val said = mutableListOf<String>()
        composition.serverWait =
            ServerWait(
                active = { true },
                waiting = { said += it },
                refresh = {},
                resumed = {},
                sleep = {},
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
        assertEquals(listOf("nas.local", "nas.local"), said)
        assertEquals("never on this phone", 0, local.calls)
    }

    @Test
    fun a_failure_reading_a_local_input_is_not_waited_for_and_not_sent_elsewhere() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = CompanionClient(context)
        var stored: java.io.File? = null
        try {
            val connection = connectionTo(client, "https://127.0.0.1:1")
            // The server's capabilities are known (it keeps no books for phones), so the first thing
            // the call does is read the input from this phone's store, which has no such file.
            val cache = CompanionClient::class.java.getDeclaredField("capabilityCache").apply { isAccessible = true }
            val type = Class.forName("com.whisperbook.modular.CompanionClient\$CapabilityCache")
            val key =
                CompanionClient.sha256(
                    "https://127.0.0.1:1\n${"a".repeat(64)}\n${"t".repeat(32)}".toByteArray(Charsets.UTF_8)
                )
            val ctor = type.declaredConstructors.first().apply { isAccessible = true }
            cache.set(
                client,
                ctor.newInstance(
                    key,
                    JSONObject().put("features", JSONArray()).put("modules", JSONArray()),
                    null,
                    System.currentTimeMillis(),
                ),
            )
            // A stored object this phone can no longer read: a local failure, not the server's.
            val missing = composition.put("{\"a\":1}".toByteArray(), "whisperbook.mentions", "application/json")
            stored = composition.objectFile(missing)
            assertTrue(stored.setReadable(false, false))
            val request =
                JSONObject()
                    .put("operation_id", "cast.reconcile")
                    .put("operation_version", 1)
                    .put("payload", JSONObject().put("mention_sets", JSONArray().put(missing)))
                    .put("input_artifacts", JSONArray().put(missing))
                    .put("required_features", JSONArray())
                    .put("execution_profile", ranker.put("adapter_version", "1.0.0"))
            val failure =
                runCatching {
                        RemoteStages(composition, client)
                            .execute(
                                "cast",
                                JSONObject().put("request", request),
                                listOf(missing),
                                StageCall("book-a", "en-speaker-ranker-v1", null, null),
                            )
                    }
                    .exceptionOrNull()
            assertTrue("$failure", failure is IOException && failure !is java.net.SocketException)
            assertFalse("$failure", failure is ServerUnreachable)
            assertEquals("no request was sent", 0, client.capabilityAttempts)
        } finally {
            stored?.delete()
            client.disconnect()
        }
    }

    @Test
    fun a_deleted_book_leaves_no_saved_execution_to_resume() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = CompanionClient(context)
        try {
            val connection = connectionTo(client, "https://127.0.0.1:1")
            val job =
                CompanionClient::class
                    .java
                    .getDeclaredMethod(
                        "job",
                        connection.javaClass,
                        String::class.java,
                        JSONObject::class.java,
                    )
                    .apply { isAccessible = true }
            val request = JSONObject().put("operation_id", "cast.attribute").put("payload", JSONObject())
            val key = "book-a:cast.attribute:${UUID.randomUUID()}"
            fun id(j: Any) = j.javaClass.getDeclaredMethod("getId").apply { isAccessible = true }.invoke(j)
            val first = id(job.invoke(client, connection, key, request))
            // What deleting the book on the server leaves here (its DELETE is the network part).
            client.forgetBookState("book-a")
            val again = id(job.invoke(client, connection, key, JSONObject(request.toString())))
            assertNotEquals("a new execution, not the deleted one", first, again)
        } finally {
            client.disconnect()
        }
    }

    private fun connectionTo(client: CompanionClient, endpoint: String): Any {
        val type = Class.forName("com.whisperbook.modular.CompanionClient\$Connection")
        val ctor = type.declaredConstructors.first().apply { isAccessible = true }
        val connection =
            ctor.newInstance(
                endpoint,
                "a".repeat(64),
                "t".repeat(32),
                "synthetic-android",
                listOf("book-a"),
                "book-a",
                UUID.randomUUID().toString(),
            )
        CompanionClient::class
            .java
            .getDeclaredMethod("saveConnection", type)
            .apply { isAccessible = true }
            .invoke(client, connection)
        return connection
    }

    @Test
    fun a_remote_call_refuses_a_pairing_replaced_since_routing() {
        // Review of the pairing fix: between routing's check and the send, another server could be
        // paired; the call compares the route's pairing with the one it would use.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = CompanionClient(context)
        try {
            connectionTo(client, "https://127.0.0.1:1")
            val request =
                JSONObject()
                    .put("operation_id", "cast.reconcile")
                    .put("operation_version", 1)
                    .put("payload", JSONObject())
                    .put("input_artifacts", JSONArray())
                    .put("required_features", JSONArray())
                    .put("execution_profile", ranker)
            val failure =
                runCatching {
                        RemoteStages(composition, client)
                            .execute(
                                "cast",
                                JSONObject().put("request", request),
                                emptyList(),
                                StageCall("book-a", "en-speaker-ranker-v1", null, null, pairingId = "another"),
                            )
                    }
                    .exceptionOrNull()
            assertTrue("$failure", failure is ServerUnreachable)
            assertEquals("The paired server changed", failure!!.cause?.message)
            assertEquals("nothing was asked of the server", 0, client.capabilityAttempts)
        } finally {
            client.disconnect()
        }
    }

    private val heldModel =
        JSONObject()
            .put("profile_id", "gpu-v1")
            .put("adapter_id", "whisperbook-cast")
            .put(
                "model_assets",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("schema_id", "whisperbook.model_file")
                            .put("schema_version", 1)
                            .put("sha256", "a".repeat(64))
                            .put("media_type", "application/octet-stream")
                            .put("byte_length", 4)
                    ),
            )

    @Test
    fun a_server_that_is_down_is_asked_once_between_refreshes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = CompanionClient(context)
        try {
            connectionTo(client, "https://127.0.0.1:1")
            repeat(5) { assertFalse(runCatching { client.holds(heldModel) }.isSuccess) }
            assertEquals("five passages, one attempt", 1, client.capabilityAttempts)
            client.refreshCapabilities()
            repeat(5) { assertFalse(runCatching { client.holds(heldModel) }.isSuccess) }
            assertEquals("a refresh asks again, once", 2, client.capabilityAttempts)
        } finally {
            client.disconnect()
        }
    }

    @Test
    fun two_remote_executions_of_one_request_share_one_execution_id() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = CompanionClient(context)
        try {
            val connection = connectionTo(client, "https://127.0.0.1:1")
            val job =
                CompanionClient::class
                    .java
                    .getDeclaredMethod(
                        "job",
                        connection.javaClass,
                        String::class.java,
                        JSONObject::class.java,
                    )
                    .apply { isAccessible = true }
            val request = JSONObject().put("operation_id", "cast.attribute").put("payload", JSONObject())
            val key = "book-a:cast.attribute:${UUID.randomUUID()}"
            fun id(j: Any) = j.javaClass.getDeclaredMethod("getId").apply { isAccessible = true }.invoke(j)
            // The journal is written before any request is sent: a retry after a wait reuses the id.
            val first = id(job.invoke(client, connection, key, request))
            val second = id(job.invoke(client, connection, key, JSONObject(request.toString())))
            assertEquals(first, second)
        } finally {
            client.disconnect()
        }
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
            assertEquals(0L, pace.before(Where.REMOTE, onHot = { told++ }))
            assertEquals(0L, pace.before(Where.WAIT, onHot = { told++ }))
        }
        assertTrue("no wait and no rest for steps that run on the server", slept.isEmpty() && told == 0)
        runBlocking { assertTrue(pace.before(Where.LOCAL, onHot = { told++ }) > 0) }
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
