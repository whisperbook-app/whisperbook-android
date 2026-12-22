package com.whisperbook.modular

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.whisperbook.modular.ui.CompanionPackCatalog
import com.whisperbook.modular.ui.CompanionPacksState
import com.whisperbook.modular.ui.ModelPackScreen
import com.whisperbook.modular.ui.ModelsActions
import com.whisperbook.modular.ui.ModelsScreen
import com.whisperbook.modular.ui.ModelsTarget
import com.whisperbook.modular.ui.Packs
import com.whisperbook.modular.ui.WhisperbookTheme
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModelInstallConsentTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val frenchPack = "phonon-40m-fr-q8-2026-10-20"
    private val accepted = AtomicReference<Pair<String, Boolean>>()
    private val actions = ModelsActions(
        onBack = {},
        onOpen = {},
        onDownload = { _, _ -> },
        onImport = { pack, consent -> accepted.set(pack to consent) },
        onSelect = { _, _ -> },
        onCompanionInstall = { pack, consent -> accepted.set(pack to consent) },
    )

    @Test
    fun frenchImportAsksBeforeOpeningTheFilePicker() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val packs = ModelPacks(activity)
                val facts = ModelPackFacts.read(activity, packs, false, false)
                val row = checkNotNull(Packs.build(facts).row(frenchPack))
                activity.setContent {
                    WhisperbookTheme { ModelPackScreen(row, busy = false, actions = actions, notice = {}) }
                }
            }

            val importLabel = instrumentation.targetContext.getString(R.string.pack_import)
            click(importLabel)
            node("Phonon French license")
            assertNull(accepted.get())
            click("Cancel")
            assertNull(accepted.get())

            click(importLabel)
            click("Accept and choose file")
            assertEquals(frenchPack to true, accepted.get())
        }
    }

    @Test
    fun bothPhononDetailsDescribeThePinnedFilesAndVoiceAdapter() {
        val context = instrumentation.targetContext
        val packs = ModelPacks(context)
        val facts = ModelPackFacts.read(context, packs, false, false)
        val phonon = listOf("phonon-31m-en-q8-2026-10-20", frenchPack)
        for (packId in phonon) {
            val pack = checkNotNull(packs.packOrNull(packId))
            val hint = facts.single { it.id == packId }.words.importHint
            for (file in pack.files) {
                val filename = file.getString("filename")
                assertTrue("Missing $filename in $hint", filename in hint)
            }
            assertEquals("2.2.2", packs.pinnedProfile(packId, JSONObject()).getString("adapter_version"))
        }
    }

    @Test
    fun companionDownloadRequiresConfirmationOnlyForGatedPacks() {
        for (gated in listOf(true, false)) {
            accepted.set(null)
            val catalog = CompanionPackCatalog.parse(JSONObject(
                """{"remote_management_enabled":true,"packs":[{
                    "pack_id":"fixture","title":"Test voice","license":"CC BY-NC 4.0",
                    "distribution":"direct_url","requires_acceptance":$gated
                }]}"""
            ))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        WhisperbookTheme {
                            ModelsScreen(
                                model = Packs.build(emptyList()),
                                actions = actions,
                                notice = {},
                                target = ModelsTarget.Companion,
                                companion = CompanionPacksState(paired = true, catalog = catalog),
                            )
                        }
                    }
                }

                click("Download")
                if (gated) {
                    node("Test voice license")
                    assertNull(accepted.get())
                    click("Cancel")
                    assertNull(accepted.get())
                    click("Download")
                    click("Accept and download")
                }
                assertEquals("fixture" to gated, accepted.get())
            }
        }
    }

    private fun click(label: String) {
        val button = node(label, forClick = true)
        assertTrue("Could not tap $label", button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    private fun node(label: String, forClick: Boolean = false): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 5_000
        val visible = linkedSetOf<String>()
        while (SystemClock.uptimeMillis() < deadline) {
            visible.clear()
            instrumentation.uiAutomation.rootInActiveWindow
                ?.let { findNode(it, label, forClick, visible) }
                ?.let { return it }
            SystemClock.sleep(50)
        }
        error("No visible control labeled $label. Visible labels: $visible")
    }

    private fun findNode(
        node: AccessibilityNodeInfo,
        label: String,
        forClick: Boolean,
        visible: MutableSet<String>,
        parentButton: AccessibilityNodeInfo? = null,
    ): AccessibilityNodeInfo? {
        val button = if (node.isClickable && node.isEnabled) node else parentButton
        if (node.isVisibleToUser) {
            val labels = listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
            visible.addAll(labels)
            if (labels.any { it.equals(label, ignoreCase = true) }) {
                if (!forClick) return node
                if (button != null) return button
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findNode(child, label, forClick, visible, button)?.let { return it }
        }
        return null
    }
}
