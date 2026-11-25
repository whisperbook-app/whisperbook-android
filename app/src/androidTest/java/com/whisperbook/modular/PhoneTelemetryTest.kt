package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** ADR 0021 (Q14–Q17): this phone's telemetry stays here unless the listener turns sending on. */
@RunWith(AndroidJUnit4::class)
class PhoneTelemetryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dir = File(context.filesDir, "library/telemetry")

    @Before
    @After
    fun clear() {
        dir.deleteRecursively()
    }

    @Test
    fun recordsStayOnThePhoneWhileSendingIsOff() {
        PhoneTelemetry.record(context, TelemetryName.STAGE_DURATION, 279.0) {
            it.copy(
                component = "cast",
                operationId = "cast.attribute",
                profileId = "en-speaker-ranker-v1",
            )
        }
        PhoneTelemetry.record(
            context,
            TelemetryName.PREPARATION_PAUSED,
            severity = TelemetrySeverity.WARN,
        )
        val store = PhoneTelemetry.store(context)
        val kept = store.oldest(10).map { JSONObject(it) }
        assertEquals(
            listOf("stage.duration", "preparation.paused"),
            kept.map { it.getString("name") },
        )
        val attributes = kept[0].getJSONObject("attributes")
        assertEquals("phone", attributes.getString("host"))
        assertTrue(TelemetryAttributes.HASH.matches(attributes.getString("device_hash")))
        assertEquals(BuildConfig.VERSION_NAME, attributes.getString("app_version"))
        assertFalse(store.sending)
        assertEquals(0, PhoneTelemetry.send(context))
        assertEquals(2, store.size())
    }

    /**
     * Opt-in live proof against a Companion 0.5.0 or later that forwards telemetry: pairs, turns
     * sending on, and sends. Runner arguments companion_endpoint/pin/pairing_token/client_id, with
     * adb reverse to the server's port.
     */
    @Test
    fun recordsGoThroughThePairedServerWhenSendingIsOn() {
        val args = InstrumentationRegistry.getArguments()
        val endpoint = args.getString("companion_endpoint")
        assumeTrue("Live companion is an explicit opt-in fixture", endpoint != null)
        val client = CompanionClient(context)
        client.pair(
            endpoint!!,
            args.getString("companion_pin")!!,
            args.getString("companion_pairing_token")!!,
            args.getString("companion_client_id") ?: "synthetic-android",
        )
        try {
            assertTrue("The server must forward telemetry", client.relaysTelemetry())
            PhoneTelemetry.record(context, TelemetryName.STAGE_DURATION, 279.0) {
                it.copy(
                    component = "cast",
                    operationId = "cast.attribute",
                    profileId = "en-speaker-ranker-v1",
                )
            }
            PhoneTelemetry.record(context, TelemetryName.BOOK_RESTARTED) {
                it.copy(bookHash = PhoneTelemetry.bookHash(context, "synthetic-book"))
            }
            val store = PhoneTelemetry.store(context)
            assertEquals(0, PhoneTelemetry.send(context))
            store.sending = true
            assertEquals(2, PhoneTelemetry.send(context))
            assertEquals(0, store.size())
        } finally {
            client.disconnect()
        }
    }
}
