package com.whisperbook.modular.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * First-run onboarding sheet introducing Whisperbook v2's private offline narration, tap-to-jump
 * controls, and optional Companion desktop offload.
 */
@Composable
internal fun OnboardingSheet(
    onOpenModels: () -> Unit,
    onDone: () -> Unit,
) {
    WbSheet(onDismiss = onDone) {
        SheetHead(
            title = "Welcome to Whisperbook 2",
            note = "Multi-voice audiobook narration, privately on your phone.",
        )
        Column(verticalArrangement = Arrangement.spacedBy(Measure.GapItem)) {
            OnboardingPoint(
                heading = "1. Add any EPUB, PDF, or text",
                detail = "Import books directly or share them from Files. Every character gets their own consistent voice.",
            )
            OnboardingPoint(
                heading = "2. Tap to jump · Hold to cast",
                detail = "Tap any sentence to start listening there. Hold a sentence to change who speaks it or bookmark it.",
            )
            OnboardingPoint(
                heading = "3. Offline voices or LAN Companion",
                detail = "Install Supertonic 3 offline voices (English & French), or pair a desktop Companion over Wi-Fi for even faster preparation.",
            )
        }
        PrimaryButton("Start reading", onDone, Modifier.fillMaxWidth())
        QuietLink("Download offline voices", {
            onDone()
            onOpenModels()
        })
    }
}

@Composable
private fun OnboardingPoint(heading: String, detail: String) {
    Column(verticalArrangement = Arrangement.spacedBy(Measure.GapHair)) {
        Text(heading, style = Type.RowStrong, color = wb.ink)
        Text(detail, style = Type.Secondary, color = wb.soft)
    }
}

/**
 * Maps raw runtime/network/model error messages onto actionable [Notice] banners with direct fix
 * CTAs (Open Models, Pair Again, Compact Storage, Retry).
 */
internal object ErrorHints {
    enum class FixAction {
        OPEN_MODELS,
        OPEN_COMPANION,
        COMPACT_STORAGE,
        RETRY,
    }

    data class ActionableError(
        val message: String,
        val actionLabel: String?,
        val action: FixAction?,
    )

    fun classify(rawMessage: String): ActionableError {
        val lower = rawMessage.lowercase()
        return when {
            lower.contains("offline models") ||
                lower.contains("needs supertonic") ||
                lower.contains("model pack") ||
                lower.contains("needs neural") ->
                ActionableError(rawMessage, "Open Models", FixAction.OPEN_MODELS)
            lower.contains("pair") && (lower.contains("again") || lower.contains("token") || lower.contains("certificate")) ->
                ActionableError(rawMessage, "Pair Again", FixAction.OPEN_COMPANION)
            lower.contains("storage") || lower.contains("space") || lower.contains("disk") ->
                ActionableError(rawMessage, "Free Space", FixAction.COMPACT_STORAGE)
            lower.contains("background limit") || lower.contains("interrupted") || lower.contains("unreachable") ->
                ActionableError(rawMessage, "Retry", FixAction.RETRY)
            else -> ActionableError(rawMessage, null, null)
        }
    }
}
