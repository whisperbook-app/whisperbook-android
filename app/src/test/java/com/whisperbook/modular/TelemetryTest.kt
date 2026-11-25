package com.whisperbook.modular

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class TelemetryTest {
    private val phone = TelemetryAttributes(process = "preparation", appVersion = "1.6.34")

    @Test
    fun names_follow_the_contract_table() {
        // whisperbook-contracts docs/telemetry.md (1.2.0 proposal), the names a phone uses.
        val contract =
            mapOf(
                "preparation.audio_rate" to ("1" to setOf("host")),
                "stage.duration" to ("ms" to setOf("component", "host", "operation_id")),
                "cast.line_time" to ("ms" to setOf("host", "profile_id")),
                "process.peak_memory" to ("By" to setOf("host", "process")),
                "device.thermal_status" to ("1" to setOf("host")),
                "chapter.first_recording_delay" to ("s" to setOf("host")),
                "job.failed" to (null to setOf("component", "host", "error_code")),
                "server.unreachable" to (null to setOf("host")),
                "preparation.paused" to (null to setOf("host")),
                "book.restarted" to (null to setOf("host")),
                "pack.installed" to (null to setOf("host", "component", "profile_id")),
            )
        assertEquals(contract.keys, TelemetryName.values().map { it.text }.toSet())
        for (name in TelemetryName.values()) {
            assertEquals(name.text, contract.getValue(name.text).first, name.unit)
            assertEquals(name.text, contract.getValue(name.text).second, name.required)
        }
    }

    @Test
    fun a_metric_record_has_the_contract_shape() {
        val record =
            TelemetryRecord.encode(
                TelemetryName.STAGE_DURATION,
                phone.copy(
                    component = "cast",
                    operationId = "cast.attribute",
                    thermalStatus = 1,
                    screenOn = true,
                ),
                1795600000000,
                value = 279.0,
            )
        assertEquals(
            """{"telemetry_version":1,"kind":"metric","name":"stage.duration","time_unix_ms":1795600000000,""" +
                """"value":279,"unit":"ms","attributes":{"host":"phone","component":"cast","process":"preparation",""" +
                """"operation_id":"cast.attribute","app_version":"1.6.34","thermal_status":1,"screen_on":true}}""",
            record,
        )
    }

    @Test
    fun content_never_enters_a_record() {
        val leaky =
            phone.copy(
                component = "Pride and Prejudice",
                operationId = "said Elizabeth",
                profileId = "Mrs. Bennet",
                errorCode = "Elizabeth was not found",
                bookHash = "book-78b21893",
                appVersion = "/data/user/0/books/pp.epub",
                thermalStatus = 9,
            )
        val checked = leaky.checked()
        assertEquals(mapOf<String, Any>("host" to "phone", "process" to "preparation"), checked)
        // Required attributes left out by the checks: no record at all.
        assertNull(TelemetryRecord.encode(TelemetryName.STAGE_DURATION, leaky, 1, value = 1.0))
        assertNull(
            TelemetryRecord.encode(
                TelemetryName.JOB_FAILED,
                leaky,
                1,
                severity = TelemetrySeverity.ERROR,
            )
        )
    }

    @Test
    fun kinds_and_values_are_checked() {
        assertNull(TelemetryRecord.encode(TelemetryName.SERVER_UNREACHABLE, phone, 1, value = 1.0))
        assertNull(TelemetryRecord.encode(TelemetryName.PREPARATION_AUDIO_RATE, phone, 1))
        assertNull(
            TelemetryRecord.encode(TelemetryName.PREPARATION_AUDIO_RATE, phone, 1, value = -1.0)
        )
        assertNull(
            TelemetryRecord.encode(TelemetryName.DEVICE_THERMAL_STATUS, phone, 1, value = 1.5)
        )
        assertNull(
            TelemetryRecord.encode(TelemetryName.DEVICE_THERMAL_STATUS, phone, 1, value = 7.0)
        )
        assertNotNull(
            TelemetryRecord.encode(TelemetryName.DEVICE_THERMAL_STATUS, phone, 1, value = 2.0)
        )
        val log =
            TelemetryRecord.encode(
                TelemetryName.PREPARATION_PAUSED,
                phone,
                1,
                severity = TelemetrySeverity.WARN,
            )!!
        assertTrue(log, log.contains("\"severity\":\"warn\"") && !log.contains("\"value\""))
    }

    @Test
    fun the_store_keeps_the_newest_and_sends_nothing_by_default() {
        val dir = Files.createTempDirectory("telemetry").toFile()
        val store = TelemetryStore(dir, capacity = 10)
        assertFalse(store.sending)
        repeat(25) { store.append("""{"n":$it}""") }
        assertTrue(store.size() in 10..12)
        assertEquals("""{"n":24}""", store.oldest(100).last())
        val first = store.oldest(3)
        store.dropOldest(3)
        assertFalse(store.oldest(100).any { it in first })
        store.append(null)
        store.sending = true
        assertTrue(TelemetryStore(dir).sending)
        store.sending = false
        assertFalse(store.sending)
    }

    @Test
    fun hashes_are_salted_per_installation() {
        val a = TelemetryStore(Files.createTempDirectory("a").toFile())
        val b = TelemetryStore(Files.createTempDirectory("b").toFile())
        assertEquals(a.hash("book-1"), a.hash("book-1"))
        assertNotEquals(a.hash("book-1"), b.hash("book-1"))
        assertTrue(TelemetryAttributes.HASH.matches(a.hash("book-1")))
    }
}
