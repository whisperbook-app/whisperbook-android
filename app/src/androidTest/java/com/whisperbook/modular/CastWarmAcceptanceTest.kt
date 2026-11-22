package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CastWarmAcceptanceTest {
    private val speakers = listOf("Alice", "Bruno", "Clara", "Dmitri")

    /**
     * While the import attributes the next chapter, preparation has Cast read what the chapter's
     * reconciliation will (`wb_cast_warm`, Cast 1.5.4): the first reconciliation in a process took
     * 15–16 s on a phone for a long book, against 4–5 s warm (whisperbook-speaker-model, phase 4,
     * step 5). Through the real library: the warm-up answers, writes nothing, and the acceptance
     * after it reconciles once, as without it.
     */
    @Test(timeout = 300_000)
    fun castIsWarmedForTheNextReconciliationWithoutWritingAnything() {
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
            val book = host.importText("Warmed speakers ${UUID.randomUUID()}", text, "en")
            val id = book.getString("id")
            val candidates = speakers.map { name ->
                WindowPlanningInputs.firstCandidate(host.objectFile(book.getJSONObject("candidates")).bufferedReader()) {
                    it.getJSONArray("labels").let { labels -> (0 until labels.length()).any { n -> labels.getString(n) == name } }
                }?.getString("candidate_id") ?: error("The authored $name evidence must produce a Cast candidate")
            }
            val objects = File(host.store, "objects")
            val before = objects.list()!!.toSet()

            val answer = host.warmCastReconcile(id)
            assertTrue("Cast 1.5.4 warms a reconciliation: $answer", answer.getBoolean("ok"))
            assertTrue(answer.getInt("mention_sets") > 0)
            assertEquals("A warm-up writes nothing", before, objects.list()!!.toSet())

            host.castReconciles = 0
            val ids = host.acceptCharacterProposals(id, candidates)
            assertEquals(1, host.castReconciles)
            assertEquals(candidates.map { "character-$it" }, ids)
        } finally {
            preserved.forEach { (file, bytes) -> if (bytes == null) file.delete() else NativeComposition.atomic(file, bytes) }
        }
    }
}
