package com.whisperbook.modular

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Explicit user-initiated HTTPS acquisition. No credentials, cookies or narration network fallback.
 */
internal object UrlCapture {
    data class Captured(val name: String, val bytes: ByteArray, val mediaType: String)

    fun fetch(address: String): Captured {
        var url = URL(address.trim())
        repeat(6) {
            require(url.protocol == "https" && url.userInfo == null) {
                "Use an HTTPS link without embedded credentials."
            }
            val connection =
                (url.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty(
                        "Accept",
                        "text/html, application/xhtml+xml, text/plain, application/epub+zip, application/pdf",
                    )
                }
            try {
                val code = connection.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location =
                        connection.getHeaderField("Location")
                            ?: error("This page redirected without a destination.")
                    url = URL(url, location)
                } else {
                    check(code in 200..299) {
                        "This page could not be opened (HTTP $code). Try another link."
                    }
                    val media =
                        connection.contentType?.substringBefore(';')?.trim()?.lowercase()
                            ?: "text/html"
                    require(
                        media in
                            setOf(
                                "text/html",
                                "application/xhtml+xml",
                                "text/plain",
                                "application/epub+zip",
                                "application/pdf",
                            )
                    ) {
                        "This link does not contain a supported book or page."
                    }
                    require(connection.contentLengthLong <= 20_000_000) {
                        "Choose a page or book smaller than 20 MB."
                    }
                    val bytes =
                        connection.inputStream.use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                require(output.size() + count <= 20_000_000) {
                                    "Choose a page or book smaller than 20 MB."
                                }
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                    return Captured(
                        url.path.substringAfterLast('/').ifBlank { url.host },
                        bytes,
                        media,
                    )
                }
            } finally {
                connection.disconnect()
            }
        }
        error("This link redirected too many times. Use the final page address.")
    }
}
