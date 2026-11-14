package com.whisperbook.modular

import androidx.media3.common.Player

/** Controller seek/replacement intent supersedes scheduled Start here; internal handoffs do not. */
internal object PlaybackIntentPolicy {
    fun supersedesChapterRequest(command: Int, sameAppController: Boolean = false): Boolean {
        val seek =
            command in
                setOf(
                    Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                    Player.COMMAND_SEEK_BACK,
                    Player.COMMAND_SEEK_FORWARD,
                )
        // Same-app replacement intent is linearized explicitly by MainActivity.play. Its
        // asynchronous clear before Start here must not later cancel that newer request.
        val externalReplacement =
            !sameAppController &&
                command in setOf(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS)
        return seek || externalReplacement
    }
}
