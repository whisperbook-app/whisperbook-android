package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Exports public observation metadata without changing model defaults or copying artifact bytes. */
@RunWith(AndroidJUnit4::class)
class ObservationAcceptanceTest {
    @Test
    fun exportCurrentObservationMetadata() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        val current = host.current() ?: error("No authored verification book is available")
        val observation = host.observe(current.getString("id"))
        assertEquals(1, observation.getInt("schema_version"))
        NativeComposition.atomic(
            File(context.filesDir, "verification/current-observation.json"),
            observation.toString().toByteArray(),
        )
    }
}
