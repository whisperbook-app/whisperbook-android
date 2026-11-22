package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CharacterBatchAcceptanceTest {
    private val speakers = listOf("Alice", "Bruno", "Clara", "Dmitri")

    /**
     * What a book's cast says about each speaker: its aliases and voice, once its candidate is bound to
     * the logical character named after it. Candidate ids differ from book to book.
     */
    private fun cast(host: NativeComposition, bookId: String, candidates: Map<String, String>): Map<String, String> {
        val snapshot = host.observeForUi(bookId).getJSONObject("snapshot")
        val bindings = snapshot.getJSONObject("candidate_bindings")
        val characters = snapshot.getJSONObject("characters")
        return speakers.associateWith { name ->
            val logical = bindings.getString(candidates.getValue(name))
            assertEquals("character-${candidates.getValue(name)}", logical)
            val character = characters.getJSONObject(logical)
            "${NativeComposition.canonical(character.optJSONArray("aliases"))} ${character.optString("voice_id")}"
        }
    }

    /**
     * A chapter's new characters are accepted from one reconciliation, not one per character: each
     * reconciliation reads the whole book's mentions, 4–11 s on a phone for a long book
     * (whisperbook-speaker-model, phase 4, step 5). The cast is the same as when they are accepted one by
     * one; only its revision counts one acceptance instead of four.
     */
    @Test(timeout = 300_000)
    fun aChaptersNewCharactersAreAcceptedFromOneReconciliation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        val preserved = listOf(File(host.home, "models/selection.json"), host.bookFile, File(host.home, "pending-import.json"))
            .associateWith { it.takeIf(File::exists)?.readBytes() }
        try {
            val packs = ModelPacks(context)
            packs.select("voice", false); packs.select("voice-fr", false); packs.select("cast", false)
            val text = (0 until 12).joinToString("\n\n") { n ->
                speakers.joinToString("\n\n") { name -> "$name said, “Lantern $n is lit near the old gate.”" }
            }
            fun import(): Pair<String, Map<String, String>> {
                val book = host.importText("Four speakers ${UUID.randomUUID()}", text, "en")
                val candidates = speakers.associateWith { name ->
                    WindowPlanningInputs.firstCandidate(host.objectFile(book.getJSONObject("candidates")).bufferedReader()) {
                        it.getJSONArray("labels").let { labels -> (0 until labels.length()).any { n -> labels.getString(n) == name } }
                    }?.getString("candidate_id") ?: error("The authored $name evidence must produce a Cast candidate")
                }
                return book.getString("id") to candidates
            }

            val (oneByOne, oneCandidates) = import()
            val before = host.windowHead(oneByOne).getLong("cast_revision")
            host.castReconciles = 0
            val oneIds = speakers.map { host.acceptCharacterProposal(oneByOne, oneCandidates.getValue(it)) }
            assertEquals(4, host.castReconciles)
            assertEquals(before + 4, host.windowHead(oneByOne).getLong("cast_revision"))
            val oneCast = cast(host, oneByOne, oneCandidates)

            val (together, candidates) = import()
            val beforeTogether = host.windowHead(together).getLong("cast_revision")
            host.castReconciles = 0
            val ids = host.acceptCharacterProposals(together, speakers.map { candidates.getValue(it) })
            assertEquals("one reconciliation for the four", 1, host.castReconciles)
            assertEquals("one acceptance for the four", beforeTogether + 1, host.windowHead(together).getLong("cast_revision"))
            assertEquals(speakers.map { "character-${oneCandidates.getValue(it)}" }, oneIds)
            assertEquals(speakers.map { "character-${candidates.getValue(it)}" }, ids)
            assertEquals(oneCast, cast(host, together, candidates))

            // Characters already bound are answered from their bindings, without reconciling again.
            host.castReconciles = 0
            assertEquals(ids, host.acceptCharacterProposals(together, speakers.map { candidates.getValue(it) }))
            assertEquals(0, host.castReconciles)
            assertTrue(ids.all { it.startsWith("character-") })
        } finally {
            preserved.forEach { (file, bytes) -> if (bytes == null) file.delete() else NativeComposition.atomic(file, bytes) }
        }
    }
}
