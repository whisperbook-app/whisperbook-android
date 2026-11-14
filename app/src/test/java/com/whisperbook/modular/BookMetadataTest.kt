package com.whisperbook.modular

import org.junit.Assert.*
import org.junit.Test

class BookMetadataTest {
    private fun command(id: String, revision: Long, target: String = "utterance-3") =
        mapOf(
            "command_id" to id,
            "book_id" to "book",
            "expected_revision" to revision,
            "type" to "set_listening_position",
            "payload" to mapOf("logical_utterance_id" to target, "sample_frame" to 0),
        )

    private fun plan(id: String) = mapOf("chapter_id" to id, "attribution" to mapOf("sha256" to id))

    private fun grant(id: String) = mapOf("sha256" to id.repeat(64))

    private fun book(): Map<String, Any?> =
        mapOf(
            "id" to "book",
            "metadata_revision" to 1L,
            "opened_at" to 10L,
            "reading" to mapOf("chapters" to (1..3).map { mapOf("chapter_id" to "chapter-$it") }),
            "chapter_segments" to (1..3).map { mapOf("chapter_id" to "chapter-$it") },
            "chapter_plans" to listOf(plan("chapter-1")),
            "pending_chapters" to listOf("chapter-2", "chapter-3"),
            "grants" to listOf(grant("a")),
            "voice_assignment" to grant("v"),
            "script_refs" to mapOf("chapter-1" to "script-1"),
            "script_revision" to 5L,
        )

    @Test
    fun olderWorkerFinishingMustNotOverwriteNewStartHereRequest() {
        val olderWorker = book()
        val requested = BookMetadata.request(olderWorker, "chapter-3", "new-request")
        val committed = BookMetadata.merge(requested, olderWorker)
        assertEquals("chapter-3", committed["requested_chapter_id"])
        assertEquals("new-request", committed["requested_chapter_token"])
        assertEquals(3L, committed["metadata_revision"])
    }

    @Test
    fun staleWorkerCannotReintroduceAConsumedRequest() {
        val olderWorker = BookMetadata.request(book(), "chapter-2", "request-2")
        val consumed = BookMetadata.consume(olderWorker, "chapter-2", "request-2")!!
        val committed = BookMetadata.merge(consumed, olderWorker)
        assertFalse(committed.containsKey("requested_chapter_id"))
        assertFalse(committed.containsKey("requested_chapter_token"))
    }

    @Test
    fun sameChapterRenewalStillRejectsAnOlderConsumptionToken() {
        val first = BookMetadata.request(book(), "chapter-3", "first")
        val renewed = BookMetadata.request(first, "chapter-3", "renewed")
        assertNull(BookMetadata.consume(renewed, "chapter-3", "first"))
        assertNull(BookMetadata.consume(renewed, "chapter-2", "renewed"))
        assertNotNull(BookMetadata.consume(renewed, "chapter-3", "renewed"))
    }

    @Test
    fun appendedChapterAndGrantsSurviveAnOlderVoiceSnapshot() {
        val olderWorker = book()
        val appended =
            olderWorker +
                mapOf(
                    "metadata_revision" to 3L,
                    "chapter_plans" to listOf(plan("chapter-1"), plan("chapter-2")),
                    "pending_chapters" to listOf("chapter-3"),
                    "grants" to listOf(grant("a"), grant("b")),
                    "script_refs" to
                        mapOf("chapter-1" to "script-1-new", "chapter-2" to "script-2"),
                    "script_revision" to 8L,
                )
        val committed = BookMetadata.merge(appended, olderWorker)
        assertEquals(appended["chapter_plans"], committed["chapter_plans"])
        assertEquals(listOf("chapter-3"), committed["pending_chapters"])
        assertEquals(appended["grants"], committed["grants"])
        assertEquals(appended["script_refs"], committed["script_refs"])
    }

    @Test
    fun validStageAppendIsMergedWithoutDiscardingTheListenersNewerRequest() {
        val stageSnapshot =
            book() +
                mapOf(
                    "chapter_plans" to listOf(plan("chapter-1"), plan("chapter-2")),
                    "grants" to listOf(grant("a"), grant("b")),
                )
        val requested = BookMetadata.request(book(), "chapter-3", "newer-request")
        val committed = BookMetadata.merge(requested, stageSnapshot)
        assertEquals("chapter-3", committed["requested_chapter_id"])
        assertEquals(stageSnapshot["chapter_plans"], committed["chapter_plans"])
        assertEquals(listOf("chapter-3"), committed["pending_chapters"])
        assertEquals(stageSnapshot["grants"], committed["grants"])
    }

    @Test
    fun staleWorkerCannotReplaceTheFrozenAssignmentOrRewindLibraryRecency() {
        val current = book() + mapOf("metadata_revision" to 4L, "opened_at" to 100L)
        val stale = book() + mapOf("voice_assignment" to grant("x"), "opened_at" to 20L)
        val committed = BookMetadata.merge(current, stale)
        assertEquals(current["voice_assignment"], committed["voice_assignment"])
        assertEquals(100L, committed["opened_at"])
    }

    @Test
    fun preTokenRequestCanBeConsumedButNeverAfterAnExplicitRenewal() {
        val legacy = book() + ("requested_chapter_id" to "chapter-3")
        assertNotNull(BookMetadata.consume(legacy, "chapter-3", null))
        val renewed = BookMetadata.request(legacy, "chapter-3", "new-token")
        assertNull(BookMetadata.consume(renewed, "chapter-3", null))
    }

    @Test
    fun explicitSeekCancellationCannotBeUndoneByAnOlderWorker() {
        val request = BookMetadata.request(book(), "chapter-3", "pending")
        val journal =
            BookMetadata.journalConsumption(request, "chapter-3", "pending", command("seek", 5))!!
        val cancelled = BookMetadata.cancelRequest(journal)
        val committed = BookMetadata.merge(cancelled, journal)
        assertNull(BookMetadata.consume(committed, "chapter-3", "pending"))
        assertFalse(committed.containsKey("requested_chapter_id"))
        assertFalse(committed.containsKey("requested_chapter_command"))
    }

    @Test
    fun aRenewedRequestDoesNotInheritTheOldSeekEnvelope() {
        val request = BookMetadata.request(book(), "chapter-3", "old")
        val journal =
            BookMetadata.journalConsumption(request, "chapter-3", "old", command("old-id", 5))!!
        val renewed = BookMetadata.request(journal, "chapter-3", "new")
        assertFalse(renewed.containsKey("requested_chapter_command"))
        assertNull(
            BookMetadata.journalConsumption(renewed, "chapter-3", "old", command("wrong", 6))
        )
        val current =
            BookMetadata.journalConsumption(renewed, "chapter-3", "new", command("new-id", 6))!!
        assertEquals(command("new-id", 6), current["requested_chapter_command"])
    }

    @Test
    fun crashRecoveryReplaysTheEntireOriginalCommandDespiteLaterCursorRevisions() {
        val request = BookMetadata.request(book(), "chapter-3", "pending")
        val original = command("stable-id", 5)
        val beforeCrash =
            BookMetadata.journalConsumption(request, "chapter-3", "pending", original)!!
        // Even if playback/Conductor advanced to revision 99, the first retry must get the
        // original accepted receipt, not execute a fresh seek that rewinds its new position.
        val recovered =
            BookMetadata.journalConsumption(
                beforeCrash,
                "chapter-3",
                "pending",
                command("fresh-id", 99, "changed-target"),
            )!!
        assertEquals(original, recovered["requested_chapter_command"])
        val consumed = BookMetadata.consume(recovered, "chapter-3", "pending")!!
        assertFalse(consumed.containsKey("requested_chapter_command"))
        assertFalse(
            BookMetadata.merge(consumed, beforeCrash).containsKey("requested_chapter_command")
        )
    }

    @Test
    fun onlyTheRejectedEnvelopeIdCanBeRetiredBeforeJournalingANewFingerprint() {
        val request = BookMetadata.request(book(), "chapter-3", "pending")
        val original = command("rejected-id", 5)
        val rejected = BookMetadata.journalConsumption(request, "chapter-3", "pending", original)!!
        assertNull(BookMetadata.retireRejectedCommand(rejected, "some-other-id"))
        val retired = BookMetadata.retireRejectedCommand(rejected, "rejected-id")!!
        val replacement = command("new-id", 99)
        val retried =
            BookMetadata.journalConsumption(retired, "chapter-3", "pending", replacement)!!
        assertEquals(replacement, retried["requested_chapter_command"])
        assertEquals(original, rejected["requested_chapter_command"])
    }
}
