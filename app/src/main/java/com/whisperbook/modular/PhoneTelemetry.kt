package com.whisperbook.modular

import android.app.Application
import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

/**
 * Where this phone's telemetry is written and how it is sent (ADR 0021, Q14). Records are made by
 * [TelemetryRecord] and kept by [TelemetryStore]; nothing leaves the phone unless the listener
 * turned sending on in the companion panel, and then only to the paired server, which forwards them
 * to its owner's collector. Telemetry never fails or slows the work it describes: every failure is
 * logged and dropped.
 */
internal object PhoneTelemetry {
    private const val TAG = "WhisperbookTelemetry"
    private const val BATCH = 500
    private const val SEND_EVERY_MS = 60_000L
    private val sender =
        Executors.newSingleThreadExecutor {
            Thread(it, "whisperbook-telemetry").apply { isDaemon = true }
        }
    @Volatile private var lastSent = 0L

    fun store(context: Context) =
        TelemetryStore(File(context.applicationContext.filesDir, "library/telemetry"))

    /** This process as the contract names it: main, import, preparation or modelsetup. */
    private fun process(): String {
        val name =
            if (android.os.Build.VERSION.SDK_INT >= 28) Application.getProcessName()
            else
                runCatching { File("/proc/self/cmdline").readText().trim('\u0000', ' ') }
                    .getOrDefault("")
        return name.substringAfter(':', "main").takeIf { it in TelemetryAttributes.PROCESSES }
            ?: "main"
    }

    /**
     * What every record of this phone carries: its process, the app's version, the device's hash.
     */
    fun base(context: Context): TelemetryAttributes =
        TelemetryAttributes(
            process = process(),
            appVersion = BuildConfig.VERSION_NAME,
            deviceHash = store(context).hash("device"),
        )

    fun bookHash(context: Context, bookId: String): String = store(context).hash("book/$bookId")

    /** Keeps one record, made from [base]; one that breaks a rule is not kept. */
    fun record(
        context: Context,
        name: TelemetryName,
        value: Double? = null,
        severity: TelemetrySeverity = TelemetrySeverity.INFO,
        attributes: (TelemetryAttributes) -> TelemetryAttributes = { it },
    ) {
        runCatching {
                store(context)
                    .append(
                        TelemetryRecord.encode(
                            name,
                            attributes(base(context)),
                            System.currentTimeMillis(),
                            value,
                            severity,
                        )
                    )
            }
            .onFailure { Log.w(TAG, "A record was not kept: ${it.message}") }
        sendSoon(context)
    }

    /**
     * At most once a minute per process, in the background, when the listener turned sending on.
     */
    private fun sendSoon(context: Context) {
        val app = context.applicationContext
        if (!store(app).sending) return
        val now = System.currentTimeMillis()
        if (now - lastSent < SEND_EVERY_MS) return
        lastSent = now
        sender.execute {
            runCatching { send(app) }
                .onFailure { Log.w(TAG, "Records were not sent: ${it.message}") }
        }
    }

    /**
     * Sends the oldest records to the paired server, when sending is on and the server relays
     * telemetry. Returns how many it accepted. Records it refuses are dropped too: they break a
     * rule, and sending them again would fail again.
     */
    fun send(context: Context): Int {
        val store = store(context)
        if (!store.sending) return 0
        val client = CompanionClient(context)
        if (client.connectionSummary() == null || !client.relaysTelemetry()) return 0
        val batch = store.oldest(BATCH)
        if (batch.isEmpty()) return 0
        val accepted =
            try {
                client.relayTelemetry(batch)
            } catch (e: CompanionClient.HttpException) {
                if (e.status != 400) throw e
                Log.w(TAG, "The server refused ${batch.size} records: ${e.message}")
                0
            }
        store.dropOldest(batch.size)
        return accepted
    }
}
