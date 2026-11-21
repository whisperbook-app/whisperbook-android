package com.whisperbook.modular.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.whisperbook.modular.ListeningSession.Boundary
import com.whisperbook.modular.ListeningSession.Offer
import com.whisperbook.modular.R
import com.whisperbook.modular.ReaderLibrary
import org.json.JSONObject

/**
 * The prompt of a long book: prepare the next set of chapters, or not now. It names the set and
 * its estimated listening time; [onNotNow] is also what tapping outside it means.
 */
@Composable
internal fun SessionPrompt(
    book: JSONObject,
    offer: Offer,
    boundary: Boundary,
    onPrepare: () -> Unit,
    onNotNow: () -> Unit,
) {
    val chapters = ReaderLibrary.objects(book.optJSONObject("reading")?.optJSONArray("chapters"))
    fun name(id: String): ChapterName {
        val index = chapters.indexOfFirst { it.optString("chapter_id") == id }
        return ChapterName(id, chapters.getOrNull(index)?.optString("title").orEmpty(), index.takeIf { it >= 0 })
    }
    val first = Wording.chapterLine(name(offer.chapterIds.first()))
    val next =
        if (offer.chapterIds.size == 1)
            pluralStringResource(R.plurals.session_next_one, offer.minutes, first, offer.minutes)
        else
            pluralStringResource(
                R.plurals.session_next_many,
                offer.minutes,
                first,
                Wording.chapterLine(name(offer.chapterIds.last())),
                offer.chapterIds.size,
                offer.minutes,
            )
    val why =
        stringResource(if (boundary == Boundary.NearEnd) R.string.session_near_end else R.string.session_ready)
    ConfirmDialog(
        title = stringResource(R.string.session_title),
        text = "$why $next",
        confirm = stringResource(R.string.session_prepare),
        dismiss = stringResource(R.string.session_not_now),
        onConfirm = onPrepare,
        onDismiss = onNotNow,
    )
}
