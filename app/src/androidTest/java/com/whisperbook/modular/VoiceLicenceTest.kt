package com.whisperbook.modular

import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.whisperbook.modular.ui.ServerLicenceSheet
import com.whisperbook.modular.ui.WhisperbookTheme
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Supertonic 3's licence travels in the app, and a listener accepts it once per pairing. */
@RunWith(AndroidJUnit4::class)
class VoiceLicenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(File(context.noBackupFilesDir, "companion"), "voice-licence-accepted.txt")

    @After fun clean() { file.delete() }

    @Test
    fun licence_asset_matches_pin() {
        // The SHA-256 pinned in whisperbook-voice/models/README.md for SUPERTONIC3-WEIGHTS-LICENSE.
        assertEquals(
            "0d944a9110fed9a9602d60e0423a272903e7bd21ab060490774efc77c2275e9f",
            VoiceLicence.sha256(context),
        )
        assertEquals(15_007, context.assets.open(VoiceLicence.ASSET).use { it.readBytes().size })
        val restrictions = VoiceLicence.attachmentA(VoiceLicence.text(context))
        assertTrue(restrictions.startsWith("Attachment A"))
        assertTrue(restrictions.contains("(m) To generate or disseminate information"))
    }

    @Test
    fun accepting_once_per_pairing() {
        file.delete()
        val hash = VoiceLicence.sha256(context)
        val store = VoiceLicenceAcceptances(context)
        assertFalse(store.isAccepted("pairing-1", hash))
        store.accept("pairing-1", hash)
        // a new store reads what the first wrote
        assertTrue(VoiceLicenceAcceptances(context).isAccepted("pairing-1", hash))
        assertFalse(VoiceLicenceAcceptances(context).isAccepted("pairing-2", hash))
        assertFalse(VoiceLicenceAcceptances(context).isAccepted("pairing-1", "f".repeat(64)))
        val route = StageRoute(setOf(Stage.CAST, Stage.VOICE), "pairing-1")
        assertFalse(VoiceLicence.needsAcceptance(route, "pairing-1", hash, store.all()))
        assertTrue(VoiceLicence.needsAcceptance(route.copy(pairingId = "pairing-2"), "pairing-2", hash, store.all()))
        // the acceptance is not in the encrypted credentials
        assertFalse(File(context.noBackupFilesDir, "companion/connection.enc").readTextOrEmpty().contains("pairing-1"))
    }

    /**
     * Opt-in (`-Pandroid.testInstrumentationRunnerArguments.screenshots=true`): composes the sheet
     * over the app and saves a screenshot, looked at by hand and not asserted.
     */
    @Test
    fun licence_sheet_screenshot() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("screenshots") == "true")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val text = VoiceLicence.text(context)
                activity.addContentView(
                    ComposeView(activity).apply {
                        setContent {
                            WhisperbookTheme {
                                ServerLicenceSheet("nas.local", VoiceLicence.attachmentA(text), {}, {}, {}, {})
                            }
                        }
                    },
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
            }
            Thread.sleep(3000)
            // The shell writes it where it outlives the test app's uninstall.
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("screencap -p /data/local/tmp/c7-licence-sheet-2.png").close()
            Thread.sleep(1500)
        }
    }

    private fun File.readTextOrEmpty() = if (exists()) String(readBytes(), Charsets.ISO_8859_1) else ""
}
