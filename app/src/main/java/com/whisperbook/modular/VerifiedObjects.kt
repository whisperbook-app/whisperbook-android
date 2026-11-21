package com.whisperbook.modular

import android.os.Build
import android.system.ErrnoException
import android.system.Os
import java.io.File

/**
 * Store objects this process has hashed and found to match their reference, remembered while
 * each is still the same file. Resolving an artifact's references (grants, closures) used to
 * re-hash every file of a book on every operation: about 65 MB and 3 s per call on a phone for a
 * 2,390-page PDF, 57% of a passage's preparation. A file counts as unchanged while its device,
 * inode, length, modification and change times are the ones it had when it was hashed; then one
 * stat replaces the hash. Anything else (a missing file, another length, a changed or replaced
 * file) is hashed in full again.
 */
internal class VerifiedObjects(
    private val identity: (File) -> FileIdentity?,
    private val digest: (File) -> String,
    private val maxEntries: Int = 65_536,
) {
    data class FileIdentity(
        val device: Long,
        val inode: Long,
        val size: Long,
        val modified: Long,
        val changed: Long,
    )

    private data class Entry(val sha256: String, val identity: FileIdentity)

    private val entries =
        object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) =
                size > maxEntries
        }

    /** Whether [file] is [byteLength] bytes whose SHA-256 is [sha256]. */
    fun verified(file: File, sha256: String, byteLength: Long): Boolean {
        val before = identity(file) ?: return false
        if (before.size != byteLength) return false
        synchronized(entries) { if (entries[file.path] == Entry(sha256, before)) return true }
        if (digest(file) != sha256) {
            synchronized(entries) { entries.remove(file.path) }
            return false
        }
        // Remember it only if the file stayed the same file while it was read.
        if (identity(file) == before) synchronized(entries) { entries[file.path] = Entry(sha256, before) }
        return true
    }

    companion object {
        /** This process's verified store objects. */
        val process by lazy { VerifiedObjects(::stat, NativeComposition::digest) }

        private fun stat(file: File): FileIdentity? =
            try {
                val s = Os.stat(file.path)
                val (modified, changed) =
                    if (Build.VERSION.SDK_INT >= 27)
                        s.st_mtim.tv_sec * 1_000_000_000 + s.st_mtim.tv_nsec to
                            s.st_ctim.tv_sec * 1_000_000_000 + s.st_ctim.tv_nsec
                    else s.st_mtime * 1_000_000_000 to s.st_ctime * 1_000_000_000
                FileIdentity(s.st_dev, s.st_ino, s.st_size, modified, changed)
            } catch (_: ErrnoException) {
                null
            }
    }
}
