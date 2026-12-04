package com.whisperbook.modular

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Parses `whisperbook://pair?...` QR / deep-link pairing URIs emitted by `whisperbook-companion` v2
 * (ADR 0028).
 */
internal data class PairingUri(
    val endpoint: String,
    val pinSha256: String,
    val clientId: String,
    val token: String,
    val syncSupported: Boolean = false,
) {
    companion object {
        fun parse(raw: String): PairingUri {
            val trimmed = raw.trim()
            val uri = URI(trimmed)
            require(uri.scheme == "whisperbook" && uri.host == "pair") {
                "Expected a whisperbook://pair pairing URI."
            }
            val query = uri.rawQuery.orEmpty()
            val params =
                query
                    .split('&')
                    .filter { it.isNotEmpty() }
                    .associate { part ->
                        val eq = part.indexOf('=')
                        if (eq < 0) decode(part) to ""
                        else decode(part.substring(0, eq)) to decode(part.substring(eq + 1))
                    }
            val endpoint =
                params["url"]?.takeIf { it.isNotBlank() }
                    ?: run {
                        val host = params["host"]?.takeIf { it.isNotBlank() }
                            ?: error("Pairing URI is missing url or host.")
                        val port = params["port"]?.takeIf { it.isNotBlank() }
                        if (port != null) "https://$host:$port" else "https://$host"
                    }
            val normalizedEndpoint = CompanionClient.validateEndpoint(endpoint)
            val pin =
                CompanionClient.validatePin(
                    params["spki"] ?: params["pin"] ?: params["cert"]
                        ?: error("Pairing URI is missing certificate/SPKI fingerprint.")
                )
            val token = params["token"]?.takeIf { it.length >= 16 }
                ?: error("Pairing URI is missing a valid pairing token.")
            val client = params["client"]?.takeIf { it.isNotBlank() } ?: "android-phone"
            val sync = params["sync"] == "1" || params["sync"] == "true"
            return PairingUri(normalizedEndpoint, pin, client, token, sync)
        }

        private fun decode(s: String): String = URLDecoder.decode(s, "UTF-8")
    }
}

/**
 * Discovers Whisperbook Companion v2 hosts on the local network via Android NSD / mDNS
 * (`_whisperbook._tcp.`, ADR 0028).
 */
internal class CompanionDiscovery(private val context: Context) {
    data class DiscoveredHost(
        val serviceName: String,
        val endpoint: String,
        val spkiSha256: String?,
        val version: String?,
        val syncEnabled: Boolean,
    )

    private val nsd by lazy { context.applicationContext.getSystemService(NsdManager::class.java) }
    private val found = CopyOnWriteArrayList<DiscoveredHost>()
    private val _hosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val hosts: StateFlow<List<DiscoveredHost>> = _hosts.asStateFlow()
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (discoveryListener != null) return
        val manager = nsd ?: return
        found.clear()
        _hosts.value = emptyList()
        val listener =
            object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}

                override fun onServiceFound(service: NsdServiceInfo) {
                    if (!service.serviceType.contains("_whisperbook")) return
                    @Suppress("DEPRECATION")
                    runCatching {
                        manager.resolveService(
                            service,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}

                                override fun onServiceResolved(info: NsdServiceInfo) {
                                    @Suppress("DEPRECATION")
                                    val hostAddr = info.host?.hostAddress ?: return
                                    val port = info.port
                                    if (port !in 1..65535) return
                                    val attrs = info.attributes
                                    val spki =
                                        attrs["spki"]?.toString(Charsets.UTF_8)?.takeIf {
                                            it.matches(Regex("[0-9a-fA-F]{64}"))
                                        }
                                    val version = attrs["version"]?.toString(Charsets.UTF_8)
                                    val sync = attrs["sync"]?.toString(Charsets.UTF_8) == "1"
                                    val formattedHost =
                                        if (hostAddr.contains(':')) "[$hostAddr]" else hostAddr
                                    val endpoint = "https://$formattedHost:$port"
                                    val entry =
                                        DiscoveredHost(
                                            serviceName = info.serviceName,
                                            endpoint = endpoint,
                                            spkiSha256 = spki?.lowercase(),
                                            version = version,
                                            syncEnabled = sync,
                                        )
                                    found.removeAll { it.serviceName == entry.serviceName }
                                    found.add(entry)
                                    _hosts.value = found.toList()
                                }
                            },
                        )
                    }
                }

                override fun onServiceLost(service: NsdServiceInfo) {
                    found.removeAll { it.serviceName == service.serviceName }
                    _hosts.value = found.toList()
                }

                override fun onDiscoveryStopped(serviceType: String) {}

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    stop()
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
        discoveryListener = listener
        runCatching { manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { discoveryListener = null }
    }

    fun stop() {
        val listener = discoveryListener ?: return
        discoveryListener = null
        runCatching { nsd?.stopServiceDiscovery(listener) }
    }

    companion object {
        const val SERVICE_TYPE = "_whisperbook._tcp."
    }
}
