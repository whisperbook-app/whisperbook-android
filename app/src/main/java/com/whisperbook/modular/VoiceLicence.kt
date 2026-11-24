package com.whisperbook.modular

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * Supertonic 3's weights are under OpenRAIL-M. A server that runs Voice for this phone hosts the
 * model for its listener, so the listener is shown Attachment A (the use restrictions) and given the
 * licence, and accepts them once per pairing and per licence text (ADR 0020, Licences).
 */
internal object VoiceLicence {
    /** The licence text, byte for byte the file Voice pins (SHA-256 0d944a91...). */
    const val ASSET = "licences/supertonic3-openrail-m.txt"

    fun text(context: Context): String =
        context.assets.open(ASSET).use { String(it.readBytes(), Charsets.UTF_8) }

    /** SHA-256 of the licence file's bytes, in lower-case hex. */
    fun sha256(context: Context): String =
        context.assets.open(ASSET).use {
            MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { b ->
                "%02x".format(b)
            }
        }

    /** The use restrictions: the licence from its last "Attachment A" heading line, verbatim. */
    fun attachmentA(licence: String): String {
        var start = -1
        var at = 0
        for (line in licence.split("\n")) {
            if (line.trim() == "Attachment A") start = at
            at += line.length + 1
        }
        return if (start < 0) licence else licence.substring(start)
    }

    /** Whether choosing [route] must first be accepted: it runs Voice and this pairing and licence were not. */
    fun needsAcceptance(
        route: StageRoute?,
        pairingId: String,
        licenceSha256: String,
        accepted: Set<Pair<String, String>>,
    ): Boolean =
        route != null && Stage.VOICE in route.remote && (pairingId to licenceSha256) !in accepted

    /** The route left when the listener declines: Voice stays on the phone, Cast is still possible. */
    fun withoutVoice(route: StageRoute): StageRoute? {
        val rest = route.remote - Stage.VOICE
        return if (rest.isEmpty()) null else route.copy(remote = rest)
    }
}

/** Acceptances, one line per pairing and licence hash, in the app's private storage (not the credentials). */
internal class VoiceLicenceAcceptances(context: Context) {
    private val file = File(File(context.noBackupFilesDir, "companion").apply { mkdirs() }, "voice-licence-accepted.txt")

    @Synchronized
    fun all(): Set<Pair<String, String>> =
        runCatching {
                file.readLines().mapNotNull {
                    it.split('\t').takeIf { p -> p.size == 2 && p[0].isNotEmpty() }?.let { p -> p[0] to p[1] }
                }
            }
            .getOrDefault(emptyList())
            .toSet()

    @Synchronized
    fun accept(pairingId: String, licenceSha256: String) {
        require(pairingId.isNotEmpty() && '\t' !in pairingId && '\n' !in pairingId) { "pairing id" }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText((all() + (pairingId to licenceSha256)).joinToString("") { "${it.first}\t${it.second}\n" })
        check(tmp.renameTo(file)) { "Could not record the acceptance" }
    }

    fun isAccepted(pairingId: String, licenceSha256: String) = (pairingId to licenceSha256) in all()
}
