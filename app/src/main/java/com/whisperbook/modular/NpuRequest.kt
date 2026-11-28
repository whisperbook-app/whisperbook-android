package com.whisperbook.modular

import android.content.Intent
import android.os.Build
import androidx.core.net.toUri
import java.util.Locale

/** What the listener asks for: an NPU model for a Qualcomm phone, or any faster model otherwise. */
internal enum class RequestKind { Npu, Faster }

/** The phone's facts a request carries. Nothing about the listener's books. */
internal data class DeviceFacts(
    val manufacturer: String,
    val model: String,
    val socMaker: String?,
    val socModel: String?,
    val sdk: Int,
    val abis: List<String>,
    val appVersion: String,
    val appCode: Int,
) {
    companion object {
        fun read(): DeviceFacts =
            DeviceFacts(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                socMaker = CastRouting.deviceSocManufacturer(),
                socModel = CastRouting.deviceSoc(),
                sdk = Build.VERSION.SDK_INT,
                abis = Build.SUPPORTED_ABIS.toList(),
                appVersion = BuildConfig.VERSION_NAME,
                appCode = BuildConfig.VERSION_CODE,
            )
    }
}

/**
 * The request for a model that uses this phone's NPU (or, off Qualcomm, any faster model), sent as
 * an email draft the listener sends from their own mail app. The address is the owner's, from
 * `local.properties` at build time (`BuildConfig.NPU_REQUEST_EMAIL`), never from the source.
 */
internal object NpuRequest {
    /** Shown on every phone whose NPU the NPU pack has not been measured on. */
    fun shown(socModel: String?): Boolean = !CastRouting.npuDevice(socModel)

    fun kind(socMaker: String?): RequestKind = if (socMaker == "QTI") RequestKind.Npu else RequestKind.Faster

    private fun soc(facts: DeviceFacts) = "${facts.socModel ?: "unknown"} (${facts.socMaker ?: "unknown"})"

    fun subject(facts: DeviceFacts): String =
        when (kind(facts.socMaker)) {
            RequestKind.Npu -> "NPU model request: ${soc(facts)}"
            RequestKind.Faster -> "Faster model request: ${soc(facts)}"
        }

    /** Plain text. A failed pack is named without its error message, which can hold a path. */
    fun body(facts: DeviceFacts, last: BenchmarkResult?, estimate: EstimateResult? = null): String = buildString {
        appendLine("Phone: ${facts.manufacturer} ${facts.model}")
        appendLine("SoC: ${soc(facts)}")
        appendLine("Android SDK: ${facts.sdk}")
        appendLine("ABIs: ${facts.abis.joinToString(", ")}")
        appendLine("App: ${facts.appVersion} (${facts.appCode})")
        appendLine()
        if (last == null) appendLine("No benchmark run yet.")
        else
            for (r in last.results) {
                val value =
                    when (r.state) {
                        PackState.Done ->
                            if (r.seconds == null) "not run"
                            else
                                String.format(Locale.ROOT, "%.1f s", r.seconds) +
                                    (r.agreement?.let {
                                        String.format(Locale.ROOT, ", %d%% same answers", Math.round(it * 100))
                                    } ?: "")
                        PackState.Failed -> "failed"
                        PackState.NotInstalled -> "not installed"
                        PackState.NotOnThisPhone -> "not on this phone"
                    }
                appendLine("${r.module}: $value")
            }
        for (v in last?.voices.orEmpty())
            appendLine(
                "${v.module}: " +
                    (v.rtf?.let { "${Estimates.figure(it)}x real time, measured" } ?: "failed")
            )
        appendLine()
        if (estimate == null) appendLine("No quick estimate yet.")
        else {
            appendLine("Quick estimate (calibration ${estimate.calibrationVersion}):")
            for (r in estimate.rows) appendLine("${r.module}: ${describe(r)}")
            estimate.probeMs["cpu"]?.let { appendLine(String.format(Locale.ROOT, "CPU probe: %.1f ms", it)) }
            estimate.probeMs["gpu"]?.let { appendLine(String.format(Locale.ROOT, "GPU probe: %.1f ms", it)) }
        }
        if (kind(facts.socMaker) == RequestKind.Faster) {
            appendLine()
            appendLine("This phone has no NPU or GPU support in the app yet.")
        }
        appendLine()
        appendLine("You can add anything before sending.")
    }

    /** One estimate row as plain text; a failure's message is left out, as it can hold a path. */
    private fun describe(r: Estimate): String {
        val f = Estimates::figure
        return when (r.source) {
            Source.Estimated,
            Source.Measured -> {
                val tag = if (r.source == Source.Measured) "measured" else "estimate"
                val about = if (r.source == Source.Estimated) "about " else ""
                when {
                    r.seconds != null ->
                        if (r.source == Source.Estimated && r.low != null && r.high != null && r.low != r.high)
                            "about ${f(r.seconds)} s (${f(r.low)}-${f(r.high)} s), $tag"
                        else "$about${f(r.seconds)} s, $tag"
                    r.rtf != null -> "$about${f(r.rtf)}x real time, $tag"
                    else -> tag
                }
            }
            Source.NoModel -> "no model"
            Source.NotCalibrated -> "not calibrated"
            Source.NotOnThisPhone -> "not on this phone"
            Source.Failed -> "failed"
        }
    }

    /**
     * The `mailto:` link with the subject and body in it too (RFC 6068), for mail apps that read
     * only the link and not the intent's extras. The address is the build's own, used as it is.
     */
    fun mailto(address: String, subject: String, body: String): String {
        fun encode(value: String) =
            java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
        return "mailto:$address?subject=${encode(subject)}&body=${encode(body)}"
    }

    /** A `mailto:` draft; with no address, one with no recipient. */
    fun intent(address: String, facts: DeviceFacts, last: BenchmarkResult?, estimate: EstimateResult? = null): Intent =
        Intent(Intent.ACTION_SENDTO, mailto(address, subject(facts), body(facts, last, estimate)).toUri())
            .apply { if (address.isNotBlank()) putExtra(Intent.EXTRA_EMAIL, arrayOf(address)) }
            .putExtra(Intent.EXTRA_SUBJECT, subject(facts))
            .putExtra(Intent.EXTRA_TEXT, body(facts, last, estimate))
}
