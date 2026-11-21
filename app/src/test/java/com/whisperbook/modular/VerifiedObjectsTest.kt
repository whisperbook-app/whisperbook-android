package com.whisperbook.modular

import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedObjectsTest {
    private val dir = createTempDirectory().toFile()
    private val identities = mutableMapOf<String, VerifiedObjects.FileIdentity>()
    private var hashes = 0
    private val objects =
        VerifiedObjects(
            identity = { file -> if (file.isFile) identities[file.path] ?: identityOf(file, 1) else null },
            digest = { file ->
                hashes++
                sha(file.readBytes())
            },
            maxEntries = 2,
        )

    private fun identityOf(file: File, changed: Long) =
        VerifiedObjects.FileIdentity(1, file.path.hashCode().toLong(), file.length(), 0, changed)

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun put(name: String, text: String): Pair<File, String> {
        val file = File(dir, name).apply { writeText(text) }
        return file to sha(text.toByteArray())
    }

    @Test
    fun anUnchangedFileIsHashedOnceInAProcess() {
        val (file, sha) = put("a", "the reading book")
        repeat(5) { assertTrue(objects.verified(file, sha, file.length())) }
        assertEquals(1, hashes)
    }

    @Test
    fun aChangedFileIsHashedAgainAndCorruptionIsRefused() {
        val (file, sha) = put("a", "the reading book")
        assertTrue(objects.verified(file, sha, file.length()))
        file.writeText("the reading boox")
        identities[file.path] = identityOf(file, 2)
        assertFalse(objects.verified(file, sha, file.length()))
        assertFalse(objects.verified(file, sha, file.length()))
        assertEquals(3, hashes)
    }

    @Test
    fun aWrongLengthOrAMissingFileIsRefusedWithoutHashing() {
        val (file, sha) = put("a", "the reading book")
        assertFalse(objects.verified(file, sha, file.length() + 1))
        assertFalse(objects.verified(File(dir, "missing"), sha, file.length()))
        assertEquals(0, hashes)
    }

    @Test
    fun aFileThatChangesWhileItIsHashedIsNotRemembered() {
        val (file, sha) = put("a", "the reading book")
        val changing =
            VerifiedObjects(
                identity = { identityOf(it, hashes.toLong()) },
                digest = {
                    hashes++
                    sha(it.readBytes())
                },
            )
        assertTrue(changing.verified(file, sha, file.length()))
        assertTrue(changing.verified(file, sha, file.length()))
        assertEquals(2, hashes)
    }

    @Test
    fun aProcessRemembersAtMostItsLimit() {
        val files = (0 until 3).map { put("f$it", "artifact $it") }
        files.forEach { (file, sha) -> assertTrue(objects.verified(file, sha, file.length())) }
        // The newest two are remembered; the oldest was dropped and is hashed again.
        assertTrue(objects.verified(files[2].first, files[2].second, files[2].first.length()))
        assertEquals(3, hashes)
        assertTrue(objects.verified(files[0].first, files[0].second, files[0].first.length()))
        assertEquals(4, hashes)
    }
}
