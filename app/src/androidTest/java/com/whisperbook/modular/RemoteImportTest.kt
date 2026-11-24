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

        override fun paired() = "https://nas.local:8443" to "pairing-1"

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
        savedSelection = selection.takeIf { it.exists() }?.readBytes()
        CastRouting.MODULES.forEach { packs.select(it, false) }
    }

    @After
    fun tearDown() {
        if (!::composition.isInitialized) return
        savedSelection?.let { NativeComposition.atomic(selection, it) } ?: selection.delete()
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
    fun a_server_that_holds_nothing_is_not_offered_and_its_stages_are_dropped() {
        composition.serverFactsOverride = Facts(held = false)
        assertNull(composition.remoteOffer("en"))
        val book =
            composition.importDocument(
                "Empty ${UUID.randomUUID()}.txt",
                MainActivity.SAMPLE_EN.toByteArray(),
                "text/plain",
                "en",
                chosenRoute = StageRoute(setOf(Stage.CAST, Stage.VOICE), "pairing-1"),
            )
        assertNull("no route when nothing can run there", book.optJSONObject("route"))
        assertEquals("default", book.getJSONObject("cast_profile").getString("profile_id"))
    }

    @Test
    fun a_server_that_was_down_is_asked_again_within_a_minute() {
        val client = CompanionClient(composition.context)
        var now = 1_000_000L
        client.clock = { now }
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
                    UUID.randomUUID().toString(),
                )
        CompanionClient::class
            .java
            .getDeclaredMethod("saveConnection", type)
            .apply { isAccessible = true }
            .invoke(client, connection)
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
}
