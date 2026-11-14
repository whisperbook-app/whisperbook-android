package com.whisperbook.modular

import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test

class PlaybackIntentPolicyTest {
    @Test
    fun controllerSeeksAndReplacementQueuesSupersedePendingChapterIntent() {
        for (command in
            listOf(
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
            )) {
            val pending = BookMetadata.request(mapOf("id" to "book"), "chapter-3", "pending")
            val after =
                if (PlaybackIntentPolicy.supersedesChapterRequest(command))
                    BookMetadata.cancelRequest(pending)
                else pending
            assertFalse(
                "Controller command $command must invalidate the old request",
                after.containsKey("requested_chapter_token"),
            )
        }
    }

    @Test
    fun pauseOrPrepareDoesNotCancelAnAwaitedChapter() {
        for (command in
            listOf(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            )) {
            assertFalse(PlaybackIntentPolicy.supersedesChapterRequest(command))
        }
    }

    @Test
    fun delayedAppQueueClearCannotCancelTheNewerStartHereToken() {
        assertFalse(
            PlaybackIntentPolicy.supersedesChapterRequest(
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
                sameAppController = true,
            )
        )
        assertFalse(
            PlaybackIntentPolicy.supersedesChapterRequest(
                Player.COMMAND_SET_MEDIA_ITEM,
                sameAppController = true,
            )
        )
        assertTrue(
            PlaybackIntentPolicy.supersedesChapterRequest(
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
                sameAppController = false,
            )
        )
        assertTrue(
            PlaybackIntentPolicy.supersedesChapterRequest(
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                sameAppController = true,
            )
        )
    }
}
