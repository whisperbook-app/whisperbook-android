package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Choosing a server at import: it is offered, never applied; only the listener's tap writes a route
 * into the book, and only the stages the server holds, never French Voice.
 */
@RunWith(AndroidJUnit4::class)
class RemoteImportTest {
    private class Facts(val owns: Boolean = true, val held: Boolean = true) : ServerFacts {
        var refreshes = 0
        val asked = mutableListOf<String>()
        @Volatile var pairing: String? = "pairing-1"
        val deleted = java.util.Collections.synchronizedList(mutableListOf<String>())
        @Volatile var serverDown = false

        override fun paired() = pairing?.let { "https://nas.local:8443" to it }

        override fun deleteBook(bookId: String, pairingId: String) {
            deleted += bookId
            if (serverDown) throw java.io.IOException("down")
        }

        override fun ownBooks() = owns

        override fun holds(profile: JSONObject): Boolean {
            asked += profile.getString("profile_id")
            return held
        }

        override fun refresh() {
            refreshes++
        }
    }

    /**
     * The server's Cast, played by this phone's own rules: the pinned model files are not needed.
     */
    private class StandIn(private val composition: NativeComposition) : Stages {
        var calls = 0

        override fun execute(
            module: String,
            invocation: JSONObject,
            granted: List<JSONObject>,
            call: StageCall,
        ): JSONObject {
            calls++
            val request = invocation.getJSONObject("request")
            val profile = request.getJSONObject("execution_profile")
            val models =
                profile.getJSONArray("model_assets").let { a ->
                    (0 until a.length()).map { a.getJSONObject(it).getString("sha256") }.toSet()
                }
            request.put(
                "execution_profile",
                JSONObject()
                    .put("profile_id", "default")
                    .put("adapter_id", "whisperbook-cast")
                    .put("adapter_version", "1.0.0")
                    .put("model_assets", JSONArray())
                    .put("settings", JSONObject()),
            )
            // The server's ranker honours the gender feature; the rules standing in for it do not.
            request.put("required_features", JSONArray())
            request.put(
                "input_artifacts",
                JSONArray(granted.filter { it.getString("sha256") !in models }),
            )
            return composition.localStages.execute(
                module,
                invocation,
                granted.filter { it.getString("sha256") !in models },
                call,
            )
        }
    }

    /**
     * This phone's own rules without the gender feature: the native library on the test emulator
     * predates it (BookTitleAcceptanceTest fails the same way at the base commit).
     */
    private class Rules(private val real: Stages) : Stages {
        override fun execute(
            module: String,
            invocation: JSONObject,
            granted: List<JSONObject>,
            call: StageCall,
        ): JSONObject {
            invocation.getJSONObject("request").put("required_features", JSONArray())
            return real.execute(module, invocation, granted, call)
        }
    }

    private lateinit var composition: NativeComposition
    private val selection
        get() = File(composition.home, "models/selection.json")

    private var savedSelection: ByteArray? = null

    @Before
    fun setUp() {
        composition = NativeComposition(InstrumentationRegistry.getInstrumentation().targetContext)
        composition.localStages = Rules(composition.localStages)
        val packs = ModelPacks(composition.context)
        // These tests are about a phone that cannot run the models itself.
        assumeFalse(CastRouting.MODULES.any { packs.installed(it) } || packs.installed("voice"))
        // The listener accepted Supertonic 3's use restrictions for this pairing (tests of the gate clear it).
        VoiceLicenceAcceptances(composition.context)
            .accept("pairing-1", VoiceLicence.sha256(composition.context))
        savedSelection = selection.takeIf { it.exists() }?.readBytes()
        CastRouting.MODULES.forEach { packs.select(it, false) }
    }

    /** The names these tests give the books they make, an interrupted run's included. */
    private val testBook =
        Regex(
            "(Offered|Chosen|Choisi|Refused|Empty|Resumed|CastOnly|Routed|Local|Failing|Cancelled|Resent|Interrupted) [0-9a-f-]{36}\\.txt"
        )

    @After
    fun tearDown() {
        if (!::composition.isInitialized) return
        savedSelection?.let { NativeComposition.atomic(selection, it) } ?: selection.delete()
        // The library keeps only its own books: what these tests made goes, and no server is told.
        composition.serverFactsOverride = Facts().apply { pairing = null }
        File(composition.home, "books")
            .listFiles()
            .orEmpty()
            .filter { it.extension == "json" && LibraryDeletion.field(it, "name")?.matches(testBook) == true }
            .forEach { runCatching { composition.deleteBook(it.nameWithoutExtension) } }
        val end = System.currentTimeMillis() + 10_000
        while (pending.exists() && System.currentTimeMillis() < end) Thread.sleep(50)
    }

    @Test
    fun server_offer_only_after_tap_writes_route() {
        val facts = Facts()
        val standIn = StandIn(composition)
        composition.serverFactsOverride = facts
        composition.remoteStages = standIn
        val offer = composition.remoteOffer("en")!!
        assertEquals("nas.local", offer.server)
        assertEquals(StageRoute(setOf(Stage.CAST, Stage.VOICE), "pairing-1"), offer.route)
        assertTrue("the server was asked what it holds", "en-speaker-ranker-v1" in facts.asked)

        // Offered, not tapped: nothing goes to the server and the book records no route.
        val untapped =
            composition.importText("Offered ${UUID.randomUUID()}.txt", MainActivity.SAMPLE_EN, "en")
        assertNull(untapped.optJSONObject("route"))
        assertEquals(0, standIn.calls)
        assertNull(composition.savedBook(untapped.getString("id")).optJSONObject("route"))

        // Tapped: the route is in the book's first record, and Cast is the server's ranker.
        val tapped =
            composition.importDocument(
                "Chosen ${UUID.randomUUID()}.txt",
                MainActivity.SAMPLE_EN.toByteArray(),
                "text/plain",
                "en",
                chosenRoute = offer.route,
            )
        val saved = composition.savedBook(tapped.getString("id"))
        assertEquals(offer.route, StageRoute.parse(saved.optJSONObject("route")))
        assertEquals(
            "en-speaker-ranker-v1",
            saved.getJSONObject("cast_profile").getString("profile_id"),
        )
        assertTrue("Cast ran on the server", standIn.calls > 0)
        assertTrue("the import asked the server again first", facts.refreshes >= 2)
    }

    @Test
    fun an_interrupted_local_import_from_1_5_keeps_its_book_id() {
        // Check 1: an import cut short on 1.5.x left the fingerprint it made then, with the key
        // "target" (null for a local import); the same import after the update resumes that book.
        val name = "Interrupted ${UUID.randomUUID()}.txt"
        val bytes = MainActivity.SAMPLE_EN.toByteArray()
        val fingerprint =
            NativeComposition.digest(
                NativeComposition.canonical(
                        JSONObject()
                            .put("source_digest", NativeComposition.digest(bytes))
                            .put("name", name)
                            .put("language", "en")
                            .put("target", JSONObject.NULL)
                    )
                    .toByteArray()
            )
        val id = UUID.randomUUID().toString()
        NativeComposition.atomic(
            File(composition.home, "pending-import.json"),
            JSONObject().put("fingerprint", fingerprint).put("book_id", id).toString().toByteArray(),
        )
        assertEquals(id, composition.importDocument(name, bytes, "text/plain", "en").getString("id"))
    }

    @Test
    fun french_route_never_contains_voice() {
        composition.serverFactsOverride = Facts()
        composition.remoteStages = StandIn(composition)
        assertEquals(setOf(Stage.CAST), composition.remoteOffer("fr")!!.route.remote)
        // Even a route that names Voice for a French book comes out without it.
        val book =
            composition.importDocument(
                "Choisi ${UUID.randomUUID()}.txt",
                MainActivity.SAMPLE_FR.toByteArray(),
                "text/plain",
                "fr",
                chosenRoute = StageRoute(setOf(Stage.CAST, Stage.VOICE), "pairing-1"),
            )
        val route =
            StageRoute.parse(composition.savedBook(book.getString("id")).optJSONObject("route"))
        assertEquals(setOf(Stage.CAST), route.remote)
        assertEquals("pairing-1", route.pairingId)
    }

    @Test
    fun a_server_that_cannot_own_books_is_not_offered_and_not_used() {
        composition.serverFactsOverride = Facts(owns = false)
        assertNull(composition.remoteOffer("en"))
        val failure =
            runCatching {
                    composition.importDocument(
                        "Refused ${UUID.randomUUID()}.txt",
                        MainActivity.SAMPLE_EN.toByteArray(),
                        "text/plain",
                        "en",
                        chosenRoute = StageRoute(setOf(Stage.CAST), "pairing-1"),
                    )
                }
                .exceptionOrNull()
        assertTrue(failure?.message.orEmpty(), failure?.message?.contains("nas.local") == true)
    }

    @Test
    fun a_server_that_holds_nothing_is_not_offered_and_a_chosen_import_stops() {
        composition.serverFactsOverride = Facts(held = false)
        assertNull(composition.remoteOffer("en"))
        val failure =
            runCatching {
                    composition.importDocument(
                        "Empty ${UUID.randomUUID()}.txt",
                        MainActivity.SAMPLE_EN.toByteArray(),
                        "text/plain",
                        "en",
                        chosenRoute = StageRoute(setOf(Stage.CAST, Stage.VOICE), "pairing-1"),
                    )
                }
                .exceptionOrNull()
        assertTrue(failure?.message.orEmpty(), failure?.message?.contains("nas.local no longer holds") == true)
    }

    @Test
    fun a_resumed_voice_route_without_acceptance_stops() {
        composition.serverFactsOverride = Facts()
        composition.remoteStages = StandIn(composition)
        File(File(composition.context.noBackupFilesDir, "companion"), "voice-licence-accepted.txt").delete()
        val failure =
            runCatching {
                    composition.importDocument(
                        "Resumed ${UUID.randomUUID()}.txt",
                        MainActivity.SAMPLE_EN.toByteArray(),
                        "text/plain",
                        "en",
                        chosenRoute = StageRoute(setOf(Stage.CAST, Stage.VOICE), "pairing-1"),
                    )
                }
                .exceptionOrNull()
        assertTrue(failure?.message.orEmpty(), failure?.message?.contains("Supertonic 3") == true)
        assertTrue(failure?.message.orEmpty(), failure?.message?.contains("nas.local") == true)
        // A Cast-only route is not gated.
        composition.importDocument(
            "CastOnly ${UUID.randomUUID()}.txt",
            MainActivity.SAMPLE_EN.toByteArray(),
            "text/plain",
            "en",
            chosenRoute = StageRoute(setOf(Stage.CAST), "pairing-1"),
        )
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < end) Thread.sleep(50)
        assertTrue(what, condition())
    }

    private fun routedBook(): String {
        val route = StageRoute(setOf(Stage.CAST, Stage.VOICE), "pairing-1")
        return composition
            .importDocument(
                "Routed ${UUID.randomUUID()}.txt",
                MainActivity.SAMPLE_EN.toByteArray(),
                "text/plain",
                "en",
                chosenRoute = route,
            )
            .getString("id")
    }

    private val pending
        get() = File(composition.home, "pending-remote-deletions")

    @Test
    fun an_unrouted_book_is_never_sent_to_the_server() {
        val facts = Facts()
        composition.serverFactsOverride = facts
        composition.remoteStages = StandIn(composition)
        val id = composition.importText("Local ${UUID.randomUUID()}.txt", MainActivity.SAMPLE_EN, "en").getString("id")
        composition.deleteBook(id)
        Thread.sleep(500)
        assertEquals(emptyList<String>(), facts.deleted.toList())
        assertFalse(pending.exists())
    }

    @Test
    fun a_failed_remote_import_queues_its_server_copy_for_deletion() {
        val facts = Facts()
        composition.serverFactsOverride = facts
        facts.serverDown = true
        composition.remoteStages =
            object : Stages {
                override fun execute(
                    module: String,
                    invocation: JSONObject,
                    granted: List<JSONObject>,
                    call: StageCall,
                ): JSONObject = throw IllegalStateException("The server refused the request")
            }
        val name = "Failing ${UUID.randomUUID()}.txt"
        val route = StageRoute(setOf(Stage.CAST), "pairing-1")
        fun run() =
            composition.importDocument(
                name,
                MainActivity.SAMPLE_EN.toByteArray(),
                "text/plain",
                "en",
                chosenRoute = route,
            )
        try {
            run()
            fail("The import should have failed")
        } catch (_: IllegalStateException) {}
        val id = JSONObject(File(composition.home, "pending-import.json").readText()).getString("book_id")
        // No record of the book here; the server's copy is owed, with the pairing it was sent to.
        assertFalse(File(composition.home, "books/$id.json").exists())
        waitFor("the server was asked") { facts.deleted.size == 1 }
        assertEquals(listOf(id), facts.deleted.toList())
        assertEquals("$id\tpairing-1", pending.readText())

        // The same import again, before the entry is sent: the entry goes, and so does no deletion.
        composition.remoteStages = StandIn(composition)
        assertEquals(id, run().getString("id"))
        assertFalse(pending.exists())
        composition.sweepIfPending()
        Thread.sleep(300)
        assertEquals(listOf(id), facts.deleted.toList())
    }

    @Test
    fun a_cancelled_routed_import_leaves_an_owed_deletion_and_a_retry_clears_it() {
        val facts = Facts()
        composition.serverFactsOverride = facts
        val name = "Cancelled ${UUID.randomUUID()}.txt"
        val route = StageRoute(setOf(Stage.CAST), "pairing-1")
        fun run() =
            composition.importDocument(
                name,
                MainActivity.SAMPLE_EN.toByteArray(),
                "text/plain",
                "en",
                chosenRoute = route,
            )
        var seen: String? = null
        composition.remoteStages =
            object : Stages {
                override fun execute(
                    module: String,
                    invocation: JSONObject,
                    granted: List<JSONObject>,
                    call: StageCall,
                ): JSONObject {
                    // Owed before the first stage, and not sent while the attempt works.
                    seen = pending.readText()
                    throw java.util.concurrent.CancellationException("Cancelled by the listener")
                }
            }
        facts.serverDown = true
        try {
            run()
            fail("The import should have been cancelled")
        } catch (_: java.util.concurrent.CancellationException) {}
        val id = JSONObject(File(composition.home, "pending-import.json").readText()).getString("book_id")
        assertEquals("$id\tpairing-1\tdirect", seen)
        waitFor("the cancelled import's copy was asked for") { facts.deleted.size == 1 }
        assertEquals("$id\tpairing-1", pending.readText())

        // The same import again marks the same entry active; its success removes it.
        composition.remoteStages =
            object : Stages {
                val inner = StandIn(composition)

                override fun execute(
                    module: String,
                    invocation: JSONObject,
                    granted: List<JSONObject>,
                    call: StageCall,
                ): JSONObject {
                    assertEquals("$id\tpairing-1\tdirect", pending.readText())
                    return inner.execute(module, invocation, granted, call)
                }
            }
        assertEquals(id, run().getString("id"))
        assertFalse(pending.exists())
    }

    @Test
    fun an_attempt_that_was_killed_owes_its_copy_at_the_next_resume() {
        val facts = Facts()
        composition.serverFactsOverride = facts
        val id = UUID.randomUUID().toString()
        // A worker that died: its entry still carries the attempt's mark, and no import runs.
        NativeComposition.atomic(pending, "$id\tpairing-1\t${UUID.randomUUID()}".toByteArray())
        composition.sweepIfPending()
        waitFor("the copy was asked for") { facts.deleted.toList() == listOf(id) }
        waitFor("nothing owed") { !pending.exists() }
    }

    @Test
    fun a_copy_already_deleted_does_not_stop_the_same_import_from_succeeding() {
        val facts = Facts()
        composition.serverFactsOverride = facts
        val name = "Resent ${UUID.randomUUID()}.txt"
        val route = StageRoute(setOf(Stage.CAST), "pairing-1")
        fun run() =
            composition.importDocument(
                name,
                MainActivity.SAMPLE_EN.toByteArray(),
                "text/plain",
                "en",
                chosenRoute = route,
            )
        composition.remoteStages =
            object : Stages {
                override fun execute(
                    module: String,
                    invocation: JSONObject,
                    granted: List<JSONObject>,
                    call: StageCall,
                ): JSONObject = throw IllegalStateException("The server refused the request")
            }
        try {
            run()
            fail("The import should have failed")
        } catch (_: IllegalStateException) {}
        val id = JSONObject(File(composition.home, "pending-import.json").readText()).getString("book_id")
        // The entry is sent now (the server is up): its copy is gone.
        waitFor("the copy was deleted and the entry gone") { facts.deleted.toList() == listOf(id) && !pending.exists() }
        // The same import, with a server that answers (a stand-in: the saved executions are cleared
        // by the client's own deleteBook, covered in RemotePreparationTest), succeeds.
        composition.remoteStages = StandIn(composition)
        assertEquals(id, run().getString("id"))
        assertFalse(pending.exists())
    }

    @Test
    fun an_unpaired_phone_makes_no_call_and_queues_nothing() {
        val facts = Facts()
        composition.serverFactsOverride = facts
        composition.remoteStages = StandIn(composition)
        val id = routedBook()
        facts.pairing = null
        composition.deleteBook(id)
        Thread.sleep(500)
        assertEquals(emptyList<String>(), facts.deleted.toList())
        // Unpaired now, the entry (if any) is dropped by the retry without a call.
        composition.sweepIfPending()
        waitFor("nothing pending") { !pending.exists() }
        assertEquals(emptyList<String>(), facts.deleted.toList())
    }

    @Test
    fun a_failed_send_stays_pending_and_is_retried() {
        val facts = Facts()
        composition.serverFactsOverride = facts
        composition.remoteStages = StandIn(composition)
        val id = routedBook()
        facts.serverDown = true
        composition.deleteBook(id)
        waitFor("first send") { facts.deleted.size == 1 }
        assertTrue(pending.readText().startsWith("$id\tpairing-1"))
        facts.serverDown = false
        composition.sweepIfPending()
        waitFor("retry sent") { facts.deleted.size == 2 && !pending.exists() }
        assertEquals(listOf(id, id), facts.deleted.toList())
    }

    @Test
    fun before_the_pairing_goes_what_is_owed_is_sent_or_counted() {
        val facts = Facts()
        composition.serverFactsOverride = facts
        composition.remoteStages = StandIn(composition)
        val id = routedBook()
        facts.serverDown = true
        composition.deleteBook(id)
        waitFor("first send") { facts.deleted.size == 1 }
        // Before a disconnect, with the server still down: counted for the listener, and kept.
        assertEquals(1, composition.sendOwedDeletions())
        assertEquals(listOf(id, id), facts.deleted.toList())
        assertTrue(pending.readText().startsWith("$id\tpairing-1"))
        // Back up: sent now, before the pairing goes, and nothing stays.
        facts.serverDown = false
        assertEquals(0, composition.sendOwedDeletions())
        assertEquals(listOf(id, id, id), facts.deleted.toList())
        assertFalse(pending.exists())
    }

    @Test
    fun a_pairing_replaced_after_the_listeners_yes_drops_the_entry_and_sends_nothing() {
        val facts = Facts()
        composition.serverFactsOverride = facts
        composition.remoteStages = StandIn(composition)
        val id = routedBook()
        facts.serverDown = true
        composition.deleteBook(id)
        waitFor("first send") { facts.deleted.size == 1 }
        assertEquals(1, composition.sendOwedDeletions())
        // The listener disconnected anyway and paired another device: the new server is told nothing.
        facts.serverDown = false
        facts.pairing = "pairing-2"
        composition.sweepIfPending()
        waitFor("entry dropped") { !pending.exists() }
        assertEquals(listOf(id, id), facts.deleted.toList())
    }

    @Test
    fun a_server_that_was_down_is_asked_again_within_a_minute() {
        val client = CompanionClient(composition.context)
        var now = 1_000_000L
        client.clock = { now }
        connectionTo(client, UUID.randomUUID().toString())
        try {
            assertTrue(runCatching { client.ownBooks() }.isFailure)
            assertEquals(1, client.capabilityAttempts)
            now += 59_000
            assertTrue(runCatching { client.ownBooks() }.isFailure)
            assertEquals("kept for a minute", 1, client.capabilityAttempts)
            now += 2_000
            assertTrue(runCatching { client.ownBooks() }.isFailure)
            assertEquals("then asked again", 2, client.capabilityAttempts)
        } finally {
            client.disconnect()
        }
    }

    private fun connectionTo(client: CompanionClient, pairing: String) {
        val type = Class.forName("com.whisperbook.modular.CompanionClient\$Connection")
        val connection =
            type.declaredConstructors
                .first()
                .apply { isAccessible = true }
                .newInstance(
                    "https://127.0.0.1:1",
                    "a".repeat(64),
                    "t".repeat(32),
                    "synthetic-android",
                    listOf("book-a"),
                    "book-a",
                    pairing,
                )
        CompanionClient::class
            .java
            .getDeclaredMethod("saveConnection", type)
            .apply { isAccessible = true }
            .invoke(client, connection)
    }

    /** Saves a pairing the server granted, as `pair` does after the server's answer. */
    private fun savePaired(client: CompanionClient, clientId: String) {
        CompanionClient::class
            .java
            .getDeclaredMethod(
                "savePaired",
                String::class.java,
                String::class.java,
                String::class.java,
                String::class.java,
                List::class.java,
                String::class.java,
            )
            .apply { isAccessible = true }
            .invoke(client, "https://127.0.0.1:1", "a".repeat(64), "u".repeat(32), clientId, listOf("book-a"), "book-a")
    }

    @Test
    fun a_book_id_is_sent_after_pairing_again_as_the_same_client_and_not_as_another() {
        val client = CompanionClient(composition.context)
        connectionTo(client, "pairing-now")
        try {
            // Companion's invite rotation: the same client pairs again with a new token, and keeps
            // the pairing, so the book's copy is still asked for (the send fails here: nothing
            // listens).
            savePaired(client, "synthetic-android")
            assertEquals("pairing-now", client.connectionSummary()!!.pairingId)
            assertTrue(runCatching { client.deleteBook("some-book", "pairing-now") }.isFailure)
            // Paired as another client since: a new pairing, and the book's id is not sent to it.
            savePaired(client, "another-android")
            assertNotEquals("pairing-now", client.connectionSummary()!!.pairingId)
            client.deleteBook("some-book", "pairing-now")
        } finally {
            client.disconnect()
        }
    }

    @Test
    fun a_routed_record_that_cannot_be_read_is_still_sent() {
        val facts = Facts()
        composition.serverFactsOverride = facts
        val id = "unreadable-${UUID.randomUUID()}"
        val record = File(composition.home, "books/$id.json")
        record.parentFile?.mkdirs()
        record.writeText("{ not json")
        composition.deleteBook(id)
        waitFor("sent anyway") { facts.deleted.toList() == listOf(id) }
    }
}
