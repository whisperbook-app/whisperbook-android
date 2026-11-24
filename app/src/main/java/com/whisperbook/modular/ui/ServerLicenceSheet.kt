package com.whisperbook.modular.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.whisperbook.modular.R

/**
 * Shown before a server's Voice is first used: names the server and the model, gives Attachment A
 * (the use restrictions) verbatim, offers the whole licence, and waits for a tap on accept.
 */
@Composable
internal fun ServerLicenceSheet(
    server: String,
    attachmentA: String,
    fullLicence: String,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    WbSheet(onDecline) {
        SheetHead(
            stringResource(R.string.licence_title, server),
            stringResource(R.string.licence_note, server),
        )
        Text(attachmentA, style = Type.Secondary, color = wb.ink)
        var full by remember { mutableStateOf(false) }
        Text(
            stringResource(if (full) R.string.licence_hide_full else R.string.licence_read_full),
            style = Type.RowStrong,
            color = wb.ink,
            modifier =
                Modifier.fillMaxWidth()
                    .heightIn(min = Measure.Button)
                    .clickable(role = Role.Button) { full = !full },
        )
        if (full) Text(fullLicence, style = Type.Secondary, color = wb.soft)
        Column(verticalArrangement = Arrangement.spacedBy(Measure.GapTight)) {
            PrimaryButton(
                stringResource(R.string.licence_accept),
                onAccept,
                Modifier.fillMaxWidth(),
            )
            OutlineButton(
                stringResource(R.string.licence_decline),
                onDecline,
                Modifier.fillMaxWidth(),
            )
        }
    }
}
