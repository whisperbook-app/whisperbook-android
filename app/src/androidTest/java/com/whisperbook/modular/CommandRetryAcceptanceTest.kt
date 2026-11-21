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

/**
 * A bounded command that loses a revision race to another writer is retried, as when the player
 * writes while the preparation worker plans a long book's next part. Real Conductor, no speech.
 */
@RunWith(AndroidJUnit4::class)
class CommandRetryAcceptanceTest {
    @Test(timeout = 180_000)
    fun aBoundedCommandThatLosesARevisionRaceIsRetried() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        val preserved = listOf(File(host.home, "models/selection.json"), host.bookFile, File(host.home, "pending-import.json"))
            .associateWith { it.takeIf(File::exists)?.readBytes() }
        try {
            val packs = ModelPacks(context)
            packs.select("voice", false); packs.select("voice-fr", false); packs.select("cast", false)
            val book = host.importText("Revision race ${UUID.randomUUID()}",
                (0 until 20).joinToString("\n\n") { "The lantern at marker $it shines across the quiet garden." }, "en")
            val id = book.getString("id")
            val before = host.windowHead(id).getLong("revision")
            val actions = mutableListOf<String>()
            var raced = false
            host.onConductorAction = { action ->
                actions += action
                if (action == "command_bounded" && !raced) {
                    raced = true
                    // Lands between this command's head read and its send, as a playback write does.
                    host.commandBounded(id, "set_playback", JSONObject().put("intent", "paused"))
                }
            }
            val ack = try {
                host.commandBounded(id, "set_playback", JSONObject().put("intent", "paused"))
            } finally { host.onConductorAction = null }
            assertTrue(raced)
            assertTrue(ack.getBoolean("accepted"))
            assertEquals("the lost attempt, the competing write, the retry",
                3, actions.count { it == "command_bounded" })
            assertEquals(before + 2, host.windowHead(id).getLong("revision"))
        } finally {
            preserved.forEach { (file, bytes) -> if (bytes == null) file.delete() else NativeComposition.atomic(file, bytes) }
        }
    }
}
