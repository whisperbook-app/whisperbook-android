package com.whisperbook.modular

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NeuralIntegrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun foreground() {
        InstrumentationRegistry.getInstrumentation()
            .startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
    }

    /**
     * Host provisioning uses the same verifier as user-visible import, never a trusted adb marker.
     */
    @Test
    fun installPinnedPacks() {
        val packs = ModelPacks(context)
        val directory = File(context.filesDir, "model-provision")
        val voice = File(directory, "voice.zip")
        if (voice.exists()) {
            packs.import("voice", Uri.fromFile(voice))
            voice.delete()
        }
        val cast = File(directory, "cast.gguf")
        if (cast.exists()) {
            packs.import("cast", Uri.fromFile(cast))
            cast.delete()
        }
        for (entry in ReaderLibrary.objects(packs.catalog("voice-fr").getJSONArray("files"))) {
            val archive = File(directory, entry.getString("filename"))
            if (archive.exists()) {
                packs.import("voice-fr", Uri.fromFile(archive))
                archive.delete()
            }
        }
        for (module in listOf("voice", "voice-fr", "cast")) {
            if (
                packs.refs(module).all {
                    File(context.filesDir, "library/store/objects/${it.getString("sha256")}").isFile
                }
            )
                packs.verifyAndActivate(module)
        }
        assertTrue(
            "Provide voice.zip via the provisioning script, or install it from Models",
            packs.installed("voice"),
        )
        assertTrue(
            "Provide both exact French archives or install them from Models",
            packs.installed("voice-fr"),
        )
        println(
            "PINNED_PACKS voice=${packs.installed("voice")} french=${packs.installed("voice-fr")} cast=${packs.installed("cast")}"
        )
    }

    @Test
    fun castInstallationKeepsExplicitExperimentalOptIn() {
        val packs = ModelPacks(context)
        assertTrue(packs.installed("cast"))
        val selection = File(context.filesDir, "library/models/selection.json")
        val original = if (selection.exists()) selection.readBytes() else null
        try {
            selection.delete()
            assertTrue("English neural narration is the default", packs.selected("voice"))
            assertTrue("French neural narration is the default", packs.selected("voice-fr"))
            assertFalse("Experimental Cast needs an explicit selection", packs.selected("cast"))
            packs.verifyAndActivate("cast")
            assertFalse("Installing Cast must not enable it", packs.selected("cast"))
            packs.select("cast", true)
            packs.verifyAndActivate("cast")
            assertTrue(
                "A user's explicit opt-in must survive pack verification",
                packs.selected("cast"),
            )
        } finally {
            if (original == null) selection.delete()
            else NativeComposition.atomic(selection, original)
        }
    }

    @Test
    fun missingCastWeightsProduceTypedUnavailableWithoutFallback() {
        val packs = ModelPacks(context)
        val host = NativeComposition(context)
        val book = host.current() ?: error("Prepare a neural fixture before this check")
        val plan = book.getJSONArray("chapter_plans").getJSONObject(0)
        val refs =
            listOf(
                    book.getJSONObject("reading_ref"),
                    plan.getJSONObject("segmentation"),
                    book.getJSONObject("candidates"),
                )
                .flatMap { host.closure(it) }
                .distinctBy { it.getString("sha256") } + packs.refs("cast")
        val profile = packs.profile("cast", JSONObject())
        val model = File(host.store, "objects/${packs.refs("cast").single().getString("sha256")}")
        val held = File(host.home, "cast-model-test-held")
        check(model.renameTo(held))
        try {
            val invocation =
                JSONObject()
                    .put("execution_id", java.util.UUID.randomUUID().toString())
                    .put("attempt_id", java.util.UUID.randomUUID().toString())
                    .put(
                        "request",
                        JSONObject()
                            .put("operation_id", "cast.attribute")
                            .put("operation_version", 1)
                            .put(
                                "payload",
                                JSONObject()
                                    .put("reading_book", book.getJSONObject("reading_ref"))
                                    .put("segmentation", plan.getJSONObject("segmentation"))
                                    .put("cast_candidates", book.getJSONObject("candidates")),
                            )
                            .put("input_artifacts", JSONArray(refs))
                            .put("required_features", JSONArray())
                            .put("execution_profile", profile),
                    )
            val events =
                NativeBridge.call("cast", host.store.path, invocation.toString())
                    .lineSequence()
                    .filter { it.isNotBlank() }
                    .map { JSONObject(it) }
                    .toList()
            val failed = events.last { it.optString("type") == "failed" }.getJSONObject("error")
            assertEquals("unavailable", failed.getString("code"))
            assertTrue(failed.getString("message").startsWith("artifact_io:"))
            assertFalse(
                "Missing selected weights must not fall back to completed rules output",
                events.any { it.optString("type") == "completed" },
            )
        } finally {
            check(held.renameTo(model))
        }
    }

    @Test
    fun neuralCastStaysLocalWithDocumentCompanionSelected() {
        val packs = ModelPacks(context)
        assertTrue(packs.installed("cast"))
        packs.select("cast", true)
        val host = NativeComposition(context)
        val all = mutableListOf<JSONObject>()
        fun document(operation: String, payload: JSONObject): JSONObject {
            val output = host.invoke("document", operation, payload, all)
            all.addAll(output)
            val schema =
                when (operation) {
                    "document.capture" -> "whisperbook.source_snapshot"
                    "document.extract" -> "whisperbook.raw_book"
                    else -> "whisperbook.reading_book"
                }
            return output.first { it.getString("schema_id") == schema }
        }
        val source =
            document(
                "document.capture",
                JSONObject()
                    .put("source_name", "Local neural routing")
                    .put("media_type", "text/plain")
                    .put("language", "en")
                    .put("content_utf8", "Alice waited in the garden."),
            )
        val raw = document("document.extract", JSONObject().put("source_snapshot", source))
        val reading =
            document("document.prepare", JSONObject().put("raw_book", raw).put("language", "en"))
        val chapter =
            host.artifact(reading).getJSONArray("chapters").getJSONObject(0).getString("chapter_id")
        // An unpaired companion would reject before any request. Selected neural Cast must stay
        // local.
        val unpaired =
            OffloadTarget("https://unpaired.invalid", "a".repeat(64), "route-test", "remote-book")
        val result =
            host.invoke(
                "cast",
                "cast.segment",
                JSONObject().put("reading_book", reading).put("chapter_id", chapter),
                all,
                offload = unpaired,
                localScope = "route-test",
            )
        assertEquals("whisperbook.segmentation", result.single().getString("schema_id"))
        assertTrue(host.artifact(result.single()).getJSONArray("spans").length() > 0)
    }

    @Test
    fun neuralVoiceEnglishAndFrenchProducesAdoptedWav() = runBlocking {
        foreground()
        val packs = ModelPacks(context)
        assertTrue("Install the pinned Neural voices pack first", packs.installed("voice"))
        packs.select("voice", true)
        packs.select("voice-fr", true)
        assertTrue("Install the pinned French voices pack first", packs.installed("voice-fr"))
        packs.select("cast", false)
        val host = NativeComposition(context)
        for ((language, text) in
            listOf(
                "en" to "The garden is quiet this morning.",
                "fr" to "Le jardin est calme ce matin.",
            )) {
            val book =
                host.importOnWorker(
                    "Neural voice $language",
                    text.toByteArray(),
                    "text/plain",
                    language,
                )
            File(host.home, "preparation.json").delete()
            ContextCompat.startForegroundService(
                context,
                Intent(context, PreparationService::class.java),
            )
            val deadline = System.currentTimeMillis() + 180_000
            var status = JSONObject()
            while (System.currentTimeMillis() < deadline) {
                status =
                    runCatching { JSONObject(File(host.home, "preparation.json").readText()) }
                        .getOrDefault(JSONObject())
                if (status.optString("state") in listOf("ready", "error")) break
                Thread.sleep(200)
            }
            assertEquals(status.optString("message"), "ready", status.optString("state"))
            val snapshot = host.observe(book.getString("id")).getJSONObject("snapshot")
            assertEquals(
                if (language == "fr") "piper-fr-v1" else "supertonic3-v1",
                snapshot.getJSONObject("profile").getString("profile_id"),
            )
            assertEquals("1.1.0", snapshot.getJSONObject("profile").getString("adapter_version"))
            val utterances = snapshot.getJSONArray("utterances")
            assertTrue(utterances.length() > 0)
            for (n in 0 until utterances.length()) {
                val adopted = utterances.getJSONObject(n).getJSONObject("adopted_take")
                val take = host.artifact(adopted.getJSONObject("take"))
                val render = host.artifact(take.getJSONObject("render_request"))
                assertEquals(
                    if (language == "fr") "piper-vits" else "supertonic3",
                    render.getString("engine_id"),
                )
                val bytes = host.objectFile(take.getJSONObject("audio")).readBytes()
                val info = WavInfo.parse(bytes)
                assertEquals(44100, info.sampleRate)
                assertTrue(info.frames > 1000)
                val export = File(context.filesDir, "verification/neural-$language-$n.wav")
                NativeComposition.atomic(export, bytes)
                println(
                    "ACTUAL_NEURAL_WAV language=$language frames=${info.frames} bytes=${bytes.size} engine=${render.getString("engine_id")}"
                )
            }
            assertEquals(
                utterances.length(),
                JSONArray(File(host.home, "playlist.json").readText()).length(),
            )
        }
    }

    @Test fun offlineNeuralCastAndVoiceEnglishAndFrench() = runBlocking { neuralPipeline(true) }

    @Test fun silentNeuralCastAndVoiceEnglishAndFrench() = runBlocking { neuralPipeline(false) }

    @Test
    fun freshNeuralAudioCheckpointsWithoutClassifierLatency() = runBlocking {
        neuralPipeline(true, false)
    }

    private suspend fun neuralPipeline(requireOffline: Boolean, neuralCast: Boolean = true) {
        if (requireOffline) foreground()
        val connection = context.getSystemService(android.net.ConnectivityManager::class.java)
        if (requireOffline)
            assertNull(
                "Disable emulator Wi-Fi and mobile data before this proof",
                connection.activeNetwork,
            )
        val packs = ModelPacks(context)
        assertTrue(packs.installed("voice"))
        assertTrue(packs.installed("cast"))
        packs.select("voice", true)
        packs.select("voice-fr", true)
        assertTrue(packs.installed("voice-fr"))
        packs.select("cast", neuralCast)
        val host = NativeComposition(context)
        for ((language, text) in
            listOf(
                "en" to
                    "Alice waited in the garden. Bob opened the gate.\n\n\"Good morning,\" Alice said to Bob.",
                "fr" to
                    "Alice attendait dans le jardin. Bob ouvrit le portail.\n\n« Bonjour », dit Alice à Bob.",
            )) {
            val book =
                host.importOnWorker(
                    "Offline neural $language",
                    text.toByteArray(),
                    "text/plain",
                    language,
                )
            val plans = book.getJSONArray("chapter_plans")
            val attribution = host.artifact(plans.getJSONObject(0).getJSONObject("attribution"))
            assertTrue(attribution.getJSONArray("decisions").length() > 0)
            assertExplicitSpeaker(host, attribution, "Alice")
            NativeComposition.atomic(
                File(context.filesDir, "verification/offline-cast-$language.json"),
                attribution.toString(2).toByteArray(),
            )
            File(host.home, "preparation.json").delete()
            ContextCompat.startForegroundService(
                context,
                Intent(context, PreparationService::class.java),
            )
            val deadline = System.currentTimeMillis() + 180_000
            var status = JSONObject()
            while (System.currentTimeMillis() < deadline) {
                status =
                    runCatching { JSONObject(File(host.home, "preparation.json").readText()) }
                        .getOrDefault(JSONObject())
                if (status.optString("state") in listOf("ready", "error")) break
                Thread.sleep(200)
            }
            assertEquals(status.optString("message"), "ready", status.optString("state"))
            val snapshot = host.observe(book.getString("id")).getJSONObject("snapshot")
            assertEquals(
                if (language == "fr") "piper-fr-v1" else "supertonic3-v1",
                snapshot.getJSONObject("profile").getString("profile_id"),
            )
            assertEquals("1.1.0", snapshot.getJSONObject("profile").getString("adapter_version"))
            val utterances = snapshot.getJSONArray("utterances")
            for (n in 0 until utterances.length()) {
                val adopted = utterances.getJSONObject(n).getJSONObject("adopted_take")
                val take = host.artifact(adopted.getJSONObject("take"))
                val render = host.artifact(take.getJSONObject("render_request"))
                assertEquals(
                    if (language == "fr") "piper-vits" else "supertonic3",
                    render.getString("engine_id"),
                )
                val bytes = host.objectFile(take.getJSONObject("audio")).readBytes()
                val info = WavInfo.parse(bytes)
                assertTrue(info.frames > 1000)
                assertEquals(44100, info.sampleRate)
                NativeComposition.atomic(
                    File(context.filesDir, "verification/offline-voice-$language-$n.wav"),
                    bytes,
                )
            }
            if (requireOffline) playEveryTake(host, book, utterances.length())
            if (requireOffline)
                assertNull(
                    "Inference must finish with the device still offline",
                    connection.activeNetwork,
                )
            println(
                "LOCAL_NEURAL_PIPELINE offline_verified=$requireOffline language=$language cast_profile=${if (neuralCast) packs.catalog("cast").getString("profile_id") else "default"} voice_profile=${if (language == "fr") "piper-fr-v1" else "supertonic3-v1"} passages=${utterances.length()}"
            )
        }
    }

    private fun assertExplicitSpeaker(
        host: NativeComposition,
        attribution: JSONObject,
        expected: String,
    ) {
        val spans = host.artifact(attribution.getJSONObject("segmentation")).getJSONArray("spans")
        val dialogue =
            (0 until spans.length())
                .map { spans.getJSONObject(it) }
                .filter { it.getString("kind") == "dialogue" }
                .map { it.getString("span_id") }
                .toSet()
        assertTrue("Fixture must contain actual dialogue", dialogue.isNotEmpty())
        val candidates =
            host.artifact(attribution.getJSONObject("cast_candidates")).getJSONArray("candidates")
        val decisions = attribution.getJSONArray("decisions")
        for (i in 0 until decisions.length()) {
            val decision = decisions.getJSONObject(i)
            if (decision.getString("span_id") !in dialogue) continue
            assertEquals(
                "Explicit reporting clause must identify its speaker",
                "candidate",
                decision.getString("speaker_kind"),
            )
            val candidate =
                (0 until candidates.length())
                    .map { candidates.getJSONObject(it) }
                    .single { it.getString("candidate_id") == decision.getString("candidate_id") }
            val labels = candidate.getJSONArray("labels")
            assertTrue(
                "Expected $expected, received $candidate",
                (0 until labels.length()).any { labels.getString(it) == expected },
            )
            assertTrue(
                "Neural attribution must cite source evidence",
                decision.getJSONArray("evidence").length() > 0,
            )
        }
    }

    private fun playEveryTake(host: NativeComposition, book: JSONObject, count: Int) {
        val entries = JSONArray(File(host.home, "playlist.json").readText())
        assertEquals(count, entries.length())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val token =
            androidx.media3.session.SessionToken(
                context,
                android.content.ComponentName(context, PlaybackService::class.java),
            )
        val player =
            androidx.media3.session.MediaController.Builder(context, token)
                .buildAsync()
                .get(15, java.util.concurrent.TimeUnit.SECONDS)
        try {
            instrumentation.runOnMainSync {
                val queueToken = java.util.UUID.randomUUID().toString()
                val items =
                    (0 until entries.length()).map { index ->
                        val entry = entries.getJSONObject(index)
                        androidx.media3.common.MediaItem.Builder()
                            .setMediaId(entry.getString("logical_id"))
                            .setUri(Uri.fromFile(host.objectFile(entry.getJSONObject("audio"))))
                            .setMediaMetadata(
                                androidx.media3.common.MediaMetadata.Builder()
                                    .setTitle(book.getString("name"))
                                    .setExtras(
                                        android.os.Bundle().apply {
                                            putString("book_id", book.getString("id"))
                                            putString("queue_token", queueToken)
                                            putLong("requested_start_frame", 0)
                                            putInt("sample_rate", entry.getInt("sample_rate"))
                                            putLong("sample_frames", entry.getLong("sample_frames"))
                                            putString(
                                                "take",
                                                entry.getJSONObject("take").toString(),
                                            )
                                        }
                                    )
                                    .build()
                            )
                            .build()
                    }
                player.setMediaItems(items)
                player.prepare()
                player.play()
            }
            val audioMillis =
                (0 until entries.length()).sumOf {
                    entries.getJSONObject(it).getLong("sample_frames") * 1000 /
                        entries.getJSONObject(it).getInt("sample_rate")
                }
            val deadline = System.currentTimeMillis() + audioMillis + 15_000
            var heard = 0
            while (System.currentTimeMillis() < deadline) {
                val utterances =
                    host
                        .observe(book.getString("id"))
                        .getJSONObject("snapshot")
                        .getJSONArray("utterances")
                heard =
                    (0 until utterances.length()).count {
                        utterances.getJSONObject(it).optBoolean("heard_complete")
                    }
                if (heard == count) break
                Thread.sleep(200)
            }
            assertEquals(
                "Actual neural Media3 playback must checkpoint every exact take",
                count,
                heard,
            )
            println("ACTUAL_NEURAL_PLAYBACK book=${book.getString("id")} heard=$heard total=$count")
        } finally {
            instrumentation.runOnMainSync {
                player.pause()
                player.release()
            }
        }
    }

    @Test
    fun neuralCastEnglishAndFrenchRunsInImportWorker() = runBlocking {
        foreground()
        val packs = ModelPacks(context)
        assertTrue("Install Character understanding pack first", packs.installed("cast"))
        packs.select("cast", true)
        val host = NativeComposition(context)
        for ((language, text) in
            listOf(
                "en" to
                    "Alice entered the garden. Bob waited by the gate.\n\n\"Good morning,\" Alice said to Bob.",
                "fr" to
                    "Alice entra dans le jardin. Bob attendait près du portail.\n\n« Bonjour », dit Alice à Bob.",
            )) {
            val book =
                host.importOnWorker(
                    "Neural cast $language",
                    text.toByteArray(),
                    "text/plain",
                    language,
                )
            val plans = book.getJSONArray("chapter_plans")
            assertTrue(plans.length() > 0)
            val attribution = host.artifact(plans.getJSONObject(0).getJSONObject("attribution"))
            assertTrue(attribution.getJSONArray("decisions").length() > 0)
            NativeComposition.atomic(
                File(context.filesDir, "verification/neural-cast-$language.json"),
                attribution.toString(2).toByteArray(),
            )
            println("ACTUAL_NEURAL_CAST language=$language attribution=$attribution")
        }
    }
}
