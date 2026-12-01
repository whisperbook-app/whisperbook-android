package com.whisperbook.modular

import java.io.File
import org.json.JSONObject

/**
 * The pause after a line, as its accepted Script plans it (`pause_after_ms`). The host reads it
 * from the Script the Conductor names for the line and never invents one: no Script, an unknown
 * line or an unreadable Script means no pause, as before 1.8.19.
 */
internal class PassagePauses(private val keep: Int = 16) {
    private val scripts =
        object : LinkedHashMap<String, Map<String, Long>>(keep, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, Long>>) =
                size > keep
        }

    /** Milliseconds of silence after [utteranceId], read from [script] (opened with [open]). */
    fun afterMs(script: JSONObject?, utteranceId: String, open: (JSONObject) -> File): Long {
        val sha = script?.optString("sha256").orEmpty()
        if (sha.isEmpty()) return 0
        val pauses =
            synchronized(scripts) { scripts[sha] }
                ?: read(script!!, open).also { read -> synchronized(scripts) { scripts[sha] = read } }
        return pauses[utteranceId] ?: 0
    }

    private fun read(script: JSONObject, open: (JSONObject) -> File): Map<String, Long> =
        runCatching {
                val lines = JSONObject(open(script).readText()).getJSONArray("utterances")
                (0 until lines.length()).associate {
                    val line = lines.getJSONObject(it)
                    line.getString("utterance_id") to
                        line.optLong("pause_after_ms", 0).coerceIn(0, MAX_MS)
                }
            }
            .getOrDefault(emptyMap())

    companion object {
        /** A Script's pause beyond this is treated as this: a line never waits longer. */
        const val MAX_MS = 5_000L

        /** Shared by the activity and the player: Scripts are content-addressed, so never stale. */
        val process = PassagePauses()

        /** A silent PCM WAV of [milliseconds] in the takes' format, written once under [dir]. */
        fun silenceFile(dir: File, sampleRate: Int, channels: Int, milliseconds: Long): File {
            val file = File(dir, "silence-$sampleRate-$channels-$milliseconds.wav")
            if (file.isFile) return file
            dir.mkdirs()
            val partial = File.createTempFile("silence", ".part", dir)
            partial.writeBytes(Wav.silence(sampleRate, channels, milliseconds))
            if (!partial.renameTo(file)) partial.delete()
            return file
        }
    }
}
