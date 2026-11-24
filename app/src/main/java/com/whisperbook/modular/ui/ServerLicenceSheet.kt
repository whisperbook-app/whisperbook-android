package com.whisperbook.modular.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.whisperbook.modular.R
import com.whisperbook.modular.VoiceLicence

/**
 * Shown before a server's Voice is first used: names the server and the model, gives Attachment A
 * (the use restrictions) in the licence's own words, and waits for a tap on accept. The buttons
 * stay in view below the scrolling restrictions. Dismissing the sheet changes nothing; only the
 * two buttons do.
 */
@Composable
internal fun ServerLicenceSheet(
    server: String,
    attachmentA: String,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onOpenFull: () -> Unit,
    onDismiss: () -> Unit,
) {
    WbSheet(onDismiss, scrolls = false) {
        SheetHead(
            stringResource(R.string.licence_title, server),
            stringResource(R.string.licence_note, server),
        )
        val scroll = rememberScrollState()
        val fade = wb.surface
        Column(
            Modifier.weight(1f)
                .drawWithContent {
                    drawContent()
                    // The bottom edge fades while there is more to read below.
                    if (scroll.canScrollForward)
                        drawRect(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, fade),
                                startY = size.height - 40.dp.toPx(),
                                endY = size.height,
                            )
                        )
                }
                .verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(Measure.GapTight),
        ) {
            LicencePieces(attachmentA)
        }
        QuietLink(
            stringResource(R.string.licence_read_full),
            onOpenFull,
            Modifier.align(Alignment.CenterHorizontally),
        )
        Column(verticalArrangement = Arrangement.spacedBy(Measure.GapTight)) {
            PrimaryButton(stringResource(R.string.licence_accept), onAccept, Modifier.fillMaxWidth())
            OutlineButton(stringResource(R.string.licence_decline), onDecline, Modifier.fillMaxWidth())
        }
    }
}

/** The whole licence on its own sheet, so reading it never moves the accept button. */
@Composable
internal fun ServerLicenceFullSheet(licence: String, onClose: () -> Unit) {
    WbSheet(onClose, scrolls = false) {
        SheetHead(stringResource(R.string.licence_full_title), null)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Measure.GapTight),
        ) {
            LicencePieces(licence)
        }
        PrimaryButton(stringResource(R.string.licence_close), onClose, Modifier.fillMaxWidth())
    }
}

/** The licence's words with its line breaks reflowed (see [VoiceLicence.pieces]). */
@Composable
private fun LicencePieces(text: String) {
    for (piece in VoiceLicence.pieces(text)) {
        when (piece) {
            is VoiceLicence.Piece.Heading ->
                Text(
                    piece.text,
                    style = Type.RowStrong,
                    color = wb.ink,
                    modifier = Modifier.semantics { heading() },
                )
            is VoiceLicence.Piece.Lead -> Text(piece.text, style = Type.Secondary, color = wb.ink)
            is VoiceLicence.Piece.Item ->
                Row {
                    Text(
                        piece.label,
                        style = Type.Secondary,
                        color = wb.soft,
                        modifier = Modifier.width(32.dp),
                    )
                    Text(
                        piece.text,
                        style = Type.Secondary,
                        color = wb.ink,
                        modifier = Modifier.weight(1f),
                    )
                }
        }
    }
}
