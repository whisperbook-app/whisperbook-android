package com.whisperbook.modular

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pause after a line (1.8.19): the accepted Script plans `pause_after_ms` for each line; the
 * player plays that much silence after the line's take instead of dropping it.
 */
class PassagePauseTest {
    private val dir = Files.createTempDirectory("passage-pause").toFile()

    private fun script(name: String, vararg pauses: Pair<String, Long>): JSONObject {
        val utterances = JSONArray()
        pauses.forEach { (id, pause) ->
            utterances.put(JSONObject().put("utterance_id", id).put("text", "x").put("pause_after_ms", pause))
        }
        val file = File(dir, name)
        file.writeText(
            JSONObject().put("schema_id", "whisperbook.script").put("schema_version", 1)
                .put("utterances", utterances).toString()
        )
        return JSONObject().put("schema_id", "whisperbook.script").put("sha256", name)
            .put("byte_length", file.length())
    }

    private val open: (JSONObject) -> File = { File(dir, it.getString("sha256")) }

    @Test
    fun theScriptsPauseIsReadForItsLine() {
        val ref = script("a".repeat(64), "u-1" to 250L, "u-2" to 0L)
        val pauses = PassagePauses()
        assertEquals(250L, pauses.afterMs(ref, "u-1", open))
        assertEquals(0L, pauses.afterMs(ref, "u-2", open))
    }

    @Test
    fun noScriptAnUnknownLineOrAnUnreadableScriptPausesNothing() {
        val ref = script("b".repeat(64), "u-1" to 250L)
        val pauses = PassagePauses()
        assertEquals(0L, pauses.afterMs(null, "u-1", open))
        assertEquals(0L, pauses.afterMs(ref, "u-9", open))
        val missing = JSONObject().put("sha256", "c".repeat(64)).put("byte_length", 10)
        assertEquals(0L, pauses.afterMs(missing, "u-1", open))
    }

    @Test
    fun aScriptIsReadOnceForAllItsLines() {
        val ref = script("d".repeat(64), "u-1" to 250L, "u-2" to 250L)
        var reads = 0
        val pauses = PassagePauses()
        repeat(3) { pauses.afterMs(ref, "u-${it % 2 + 1}") { reads++; open(it) } }
        assertEquals(1, reads)
    }

    @Test
    fun aPauseIsBounded() {
        val ref = script("e".repeat(64), "u-1" to 600_000L, "u-2" to -5L)
        val pauses = PassagePauses()
        assertEquals(PassagePauses.MAX_MS, pauses.afterMs(ref, "u-1", open))
        assertEquals(0L, pauses.afterMs(ref, "u-2", open))
    }

    @Test
    fun silenceIsAPcmWavOfTheTakesFormat() {
        val bytes = Wav.silence(sampleRate = 44_100, channels = 1, milliseconds = 250)
        assertEquals(0.25, Wav.seconds(bytes)!!, 1e-9)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, b.getShort(20).toInt()) // PCM
        assertEquals(1, b.getShort(22).toInt())
        assertEquals(44_100, b.getInt(24))
        assertEquals(16, b.getShort(34).toInt())
        assertEquals(44 + 44_100 / 4 * 2, bytes.size)
        assertTrue((44 until bytes.size).all { bytes[it] == 0.toByte() })
        val stereo = Wav.silence(sampleRate = 22_050, channels = 2, milliseconds = 100)
        assertEquals(0.1, Wav.seconds(stereo)!!, 1e-9)
    }

    @Test
    fun aSilenceFileIsWrittenOnceAndReused() {
        val first = PassagePauses.silenceFile(dir, 44_100, 1, 250)
        val modified = first.lastModified()
        val again = PassagePauses.silenceFile(dir, 44_100, 1, 250)
        assertEquals(first, again)
        assertEquals(modified, again.lastModified())
        assertEquals(0.25, Wav.seconds(again.readBytes())!!, 1e-9)
        assertTrue(PassagePauses.silenceFile(dir, 44_100, 1, 400) != first)
    }

    private fun take(sha: String) =
        JSONObject().put("wanted_key", "k").put("channels", 1).put("sample_rate", 44_100)
            .put("sample_frames", 4410L)
            .put("audio", JSONObject().put("sha256", sha).put("byte_length", 8864))
            .put("take", JSONObject().put("sha256", sha).put("byte_length", 100))

    private fun utterance(id: String, chapter: String) =
        JSONObject().put("logical_utterance_id", "lu-$id").put("script_utterance_id", "u-$id")
            .put("chapter_id", chapter).put("text", "Line $id.").put("wanted_key", "k")
            .put("included", true).put("adopted_take", take(id.repeat(64).take(64)))

    @Test
    fun aWholeBooksQueueNamesEachLinesScriptAndChannels() {
        val scriptRef = JSONObject().put("schema_id", "whisperbook.script").put("sha256", "f".repeat(64))
            .put("byte_length", 10)
        val snapshot = JSONObject()
            .put("utterances", JSONArray().put(utterance("1", "c1")).put(utterance("2", "c1")))
            .put("reading", JSONObject().put("chapters", JSONArray().put(JSONObject().put("chapter_id", "c1"))))
            .put("script_refs", JSONObject().put("c1", scriptRef))
            .put("playback", JSONObject().put("logical_utterance_id", "lu-1"))
        val queue = ReaderLibrary.objects(ReaderLibrary.playlist("book", snapshot))
        assertEquals(listOf("u-1", "u-2"), queue.map { it.getString("utterance_id") })
        queue.forEach {
            assertEquals(scriptRef.toString(), it.getJSONObject("script").toString())
            assertEquals(1, it.getInt("channels"))
        }
    }

    @Test
    fun aWindowedBooksQueueNamesEachRowsOwnScript() {
        fun ref(c: Char) = JSONObject().put("schema_id", "whisperbook.script")
            .put("sha256", c.toString().repeat(64)).put("byte_length", 10)
        val rows = JSONArray()
            .put(JSONObject().put("utterance", utterance("1", "c1")).put("script", ref('a')).put("ordinal", 0))
            .put(JSONObject().put("utterance", utterance("2", "c1")).put("script", ref('b')).put("ordinal", 1))
        val chapter = JSONObject().put("chapter_id", "c1").put("selected", true).put("source_index", 0)
            .put("coverage", JSONObject().put("complete", true)).put("selected_gap_prefix", 0)
        val view = JSONObject().put("window_rows", rows)
            .put("window_visible_chapters", JSONArray().put(chapter))
            .put("playback", JSONObject().put("logical_utterance_id", "lu-1"))
            .put("window_head", JSONObject())
        val queue = ReaderLibrary.objects(WindowReader.playlist("book", view, null, null))
        assertEquals(listOf("u-1", "u-2"), queue.map { it.getString("utterance_id") })
        assertEquals(listOf("a", "b"), queue.map { it.getJSONObject("script").getString("sha256").take(1) })
        queue.forEach { assertEquals(1, it.getInt("channels")) }
    }
}
