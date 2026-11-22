package com.whisperbook.modular

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeepAwakeAcceptanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** The partial wake locks the system holds now, as `dumpsys power` lists them. */
    private fun partialWakeLocks(): List<String> {
        val descriptor = instrumentation.uiAutomation.executeShellCommand("dumpsys power")
        val text = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        return text.lines().filter { it.trimStart().startsWith("PARTIAL_WAKE_LOCK") }
    }

    @Test
    fun aHeldWorkerKeepsAPartialWakeLockUntilReleased() {
        val tag = "whisperbook:keep-awake-test"
        val awake = KeepAwake.of(instrumentation.targetContext, tag)
        try {
            awake.hold()
            assertTrue(partialWakeLocks().joinToString("\n"), partialWakeLocks().any { "'$tag'" in it })
        } finally {
            awake.release()
        }
        assertFalse(partialWakeLocks().joinToString("\n"), partialWakeLocks().any { "'$tag'" in it })
    }
}
