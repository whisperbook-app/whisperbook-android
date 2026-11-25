package com.whisperbook.modular

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * This phone's content-free logs and metrics (ADR 0021, Q14–Q17). A record follows the contract's
 * `telemetry-record` (whisperbook-contracts, 1.2.0 proposal): its name fixes its kind, unit and
 * required attributes, and every attribute value is checked against its type or pattern, so no book
 * text, title, name, path or message can enter one. Book and device ids are SHA-256 hashes with a
 * salt that never leaves this phone. Records stay on the phone ([TelemetryStore]) unless the
 * listener turns sending on; they then go through the paired server ([CompanionClient]).
 */
internal enum class TelemetryName(val text: String, val unit: String?, val required: Set<String>) {
    PREPARATION_AUDIO_RATE("preparation.audio_rate", "1", setOf("host")),
    STAGE_DURATION("stage.duration", "ms", setOf("component", "host", "operation_id")),
    CAST_LINE_TIME("cast.line_time", "ms", setOf("host", "profile_id")),
    PROCESS_PEAK_MEMORY("process.peak_memory", "By", setOf("host", "process")),
    DEVICE_THERMAL_STATUS("device.thermal_status", "1", setOf("host")),
    CHAPTER_FIRST_RECORDING_DELAY("chapter.first_recording_delay", "s", setOf("host")),
    JOB_FAILED("job.failed", null, setOf("component", "host", "error_code")),
    SERVER_UNREACHABLE("server.unreachable", null, setOf("host")),
    PREPARATION_PAUSED("preparation.paused", null, setOf("host")),
    BOOK_RESTARTED("book.restarted", null, setOf("host")),
    PACK_INSTALLED("pack.installed", null, setOf("host", "component", "profile_id")),
}

internal enum class TelemetrySeverity(val text: String) {
    INFO("info"),
    WARN("warn"),
    ERROR("error"),
}

/**
 * The contract's attributes a phone uses. A value outside its type or pattern is left out, never
 * sent: [checked] returns only what passes.
 */
internal data class TelemetryAttributes(
    val component: String? = null,
    val process: String? = null,
    val operationId: String? = null,
    val profileId: String? = null,
    val accelerator: String? = null,
    val appVersion: String? = null,
    val errorCode: String? = null,
    val bookHash: String? = null,
    val deviceHash: String? = null,
    val thermalStatus: Int? = null,
    val screenOn: Boolean? = null,
    val charging: Boolean? = null,
) {
    /**
     * The attributes that pass their checks, in the contract's spelling; `host` is always phone.
     */
    fun checked(): Map<String, Any> {
        val out = linkedMapOf<String, Any>("host" to "phone")
        fun put(key: String, value: String?, ok: (String) -> Boolean) {
            if (value != null && ok(value)) out[key] = value
        }
        put("component", component) { it in COMPONENTS }
        put("process", process) { it in PROCESSES }
        put("operation_id", operationId) { OPERATION.matches(it) }
        put("profile_id", profileId) { PROFILE.matches(it) }
        put("accelerator", accelerator) { it in ACCELERATORS }
        put("app_version", appVersion) { VERSION.matches(it) }
        put("error_code", errorCode) { ERROR_CODE.matches(it) }
        put("book_hash", bookHash) { HASH.matches(it) }
        put("device_hash", deviceHash) { HASH.matches(it) }
        thermalStatus?.takeIf { it in 0..6 }?.let { out["thermal_status"] = it }
        screenOn?.let { out["screen_on"] = it }
        charging?.let { out["charging"] = it }
        return out
    }

    companion object {
        val COMPONENTS = setOf("app", "document", "cast", "voice", "conductor", "companion")
        val PROCESSES = setOf("main", "import", "preparation", "modelsetup", "worker", "server")
        val ACCELERATORS = setOf("cpu", "gpu", "npu")
        val OPERATION = Regex("^(document|cast|voice|conductor)\\.[a-z_]{1,32}$")
        val PROFILE = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")
        val VERSION = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+([-+][0-9A-Za-z.-]{1,32})?$")
        val ERROR_CODE = Regex("^[a-z][a-z0-9_]{0,63}$")
        val HASH = Regex("^[0-9a-f]{64}$")
    }
}

internal object TelemetryRecord {
    /**
     * One record as contract JSON, or null when it breaks a rule: a metric with no non-negative
     * value (an integer 0 to 6 for `device.thermal_status`), a log with a value, or a required
     * attribute missing after the checks.
     */
    fun encode(
        name: TelemetryName,
        attributes: TelemetryAttributes,
        timeMs: Long,
        value: Double? = null,
        severity: TelemetrySeverity = TelemetrySeverity.INFO,
    ): String? {
        val checked = attributes.checked()
        if (!checked.keys.containsAll(name.required)) return null
        val metric = name.unit != null
        if (metric) {
            if (value == null || value.isNaN() || value.isInfinite() || value < 0) return null
            if (name == TelemetryName.DEVICE_THERMAL_STATUS && (value % 1.0 != 0.0 || value > 6))
                return null
        } else if (value != null) return null
        val fields = buildList {
            add("\"telemetry_version\":1")
            add("\"kind\":\"${if (metric) "metric" else "log"}\"")
            add("\"name\":\"${name.text}\"")
            add("\"time_unix_ms\":$timeMs")
            if (metric) {
                add("\"value\":${number(value!!)}")
                add("\"unit\":${string(name.unit!!)}")
            } else add("\"severity\":\"${severity.text}\"")
            add(
                "\"attributes\":{" +
                    checked.entries.joinToString(",") { (k, v) ->
                        "\"$k\":" +
                            when (v) {
                                is String -> string(v)
                                else -> v.toString()
                            }
                    } +
                    "}"
            )
        }
        return fields.joinToString(",", "{", "}")
    }

    private fun number(value: Double): String =
        if (value % 1.0 == 0.0 && value < 9.0e15) value.toLong().toString() else value.toString()

    /**
     * A JSON string; the checked values hold no quote or control character, but nothing is assumed.
     */
    private fun string(text: String): String = buildString {
        append('"')
        for (c in text) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c < ' ' -> append("\\u%04x".format(c.code))
                else -> append(c)
            }
        }
        append('"')
    }
}

/**
 * The phone's records, one JSON line each in `records.jsonl`, at most [capacity] of them (the
 * oldest go first). Every process of the app writes here, under a file lock. Holds the
 * installation's salt and the listener's choice to send, off unless turned on.
 */
internal class TelemetryStore(private val dir: File, private val capacity: Int = 2_000) {
    private val records = File(dir, "records.jsonl")
    private val lockFile = File(dir, "lock")
    private val sendingFile = File(dir, "sending")
    private val saltFile = File(dir, "salt")

    private fun <T> locked(action: () -> T): T {
        dir.mkdirs()
        RandomAccessFile(lockFile, "rw").use { raf ->
            raf.channel.lock().use {
                return action()
            }
        }
    }

    private fun lines(): List<String> =
        if (records.isFile) records.readLines().filter { it.isNotBlank() } else emptyList()

    private fun write(lines: List<String>) {
        val temp = File(dir, "records.jsonl.tmp")
        temp.writeText(lines.joinToString("") { "$it\n" })
        check(temp.renameTo(records)) { "Could not write the telemetry records" }
    }

    fun append(record: String?) {
        if (record == null) return
        locked {
            records.appendText("$record\n")
            // Trimmed in steps, so most appends do not rewrite the file.
            val all = lines()
            if (all.size > capacity + capacity / 5) write(all.takeLast(capacity))
        }
    }

    /** Up to [max] of the oldest records. */
    fun oldest(max: Int): List<String> = locked { lines().take(max) }

    /** Removes the [count] oldest records: those just sent. */
    fun dropOldest(count: Int) = locked { write(lines().drop(count)) }

    fun size(): Int = locked { lines().size }

    /** Whether the listener turned sending on. Off by default (ADR 0021, Q14). */
    var sending: Boolean
        get() = sendingFile.isFile && sendingFile.readText().trim() == "on"
        set(value) {
            dir.mkdirs()
            if (value) sendingFile.writeText("on") else sendingFile.delete()
        }

    /** The salted SHA-256 of [id]; the salt is made once and never sent. */
    fun hash(id: String): String {
        val salt = locked {
            if (!saltFile.isFile || saltFile.length() != 32L)
                saltFile.writeBytes(ByteArray(32).also { SecureRandom().nextBytes(it) })
            saltFile.readBytes()
        }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        digest.update(id.toByteArray(Charsets.UTF_8))
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
