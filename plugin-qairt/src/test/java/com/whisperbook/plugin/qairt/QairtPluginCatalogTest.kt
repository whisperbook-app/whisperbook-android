package com.whisperbook.plugin.qairt

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class QairtPluginCatalogTest {
    private fun readAsset(rel: String): JSONObject {
        val file =
            listOf("src/main/assets/$rel", "plugin-qairt/src/main/assets/$rel")
                .map(::File)
                .first { it.isFile }
        return JSONObject(file.readText())
    }

    @Test
    fun npuAndGpuCatalogsCarryExactV2Pins() {
        val npu = readAsset("models/cast-ranker-npu.json")
        assertEquals(QairtModelStore.NPU_PROFILE, npu.getString("profile_id"))
        val npuFiles = npu.getJSONArray("files")
        assertEquals(11, npuFiles.length())
        for (i in 0 until npuFiles.length()) {
            val art = npuFiles.getJSONObject(i).getJSONObject("artifact")
            assertEquals("whisperbook.model_asset", art.getString("schema_id"))
            assertEquals(2, art.getInt("schema_version"))
            assertTrue(art.getString("sha256").matches(Regex("[0-9a-f]{64}")))
            assertTrue(art.getLong("byte_length") > 0L)
        }

        val gpu = readAsset("models/cast-ranker-gpu.json")
        assertEquals(QairtModelStore.GPU_PROFILE, gpu.getString("profile_id"))
        val gpuFiles = gpu.getJSONArray("files")
        assertEquals(3, gpuFiles.length())
        for (i in 0 until gpuFiles.length()) {
            val f = gpuFiles.getJSONObject(i)
            assertTrue(f.getString("url").startsWith("https://huggingface.co/"))
            val art = f.getJSONObject("artifact")
            assertEquals(2, art.getInt("schema_version"))
            assertTrue(art.getString("sha256").matches(Regex("[0-9a-f]{64}")))
        }
    }

    @Test
    fun qairtRuntimePinsAndAdspPathMatchCast() {
        assertEquals(4, QairtModelStore.QAIRT_NPU_PINS.size)
        assertEquals(2, QairtModelStore.QAIRT_GPU_PINS.size)
        assertEquals(
            QairtModelStore.QAIRT_NPU_PINS["libQnnSystem.so"],
            QairtModelStore.QAIRT_GPU_PINS["libQnnSystem.so"],
        )
        assertEquals(
            "/data/app/x/lib/arm64;/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp",
            QairtPluginApplication.adspLibraryPath("/data/app/x/lib/arm64"),
        )
    }
}
