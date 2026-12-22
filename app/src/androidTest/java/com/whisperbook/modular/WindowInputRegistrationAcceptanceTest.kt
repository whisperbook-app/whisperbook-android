package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WindowInputRegistrationAcceptanceTest {
    private fun ref(schema: String, digest: Char) = JSONObject().put("schema_id", "whisperbook.$schema")
        .put("schema_version", 1).put("sha256", digest.toString().repeat(64)).put("media_type", "application/json").put("byte_length", 128)
    private fun inputs() = JSONObject().put("reading_book", ref("reading_book", 'a'))
        .put("segmentation", ref("segmentation", 'b')).put("attribution", ref("attribution", 'c'))
        .put("voice_assignment", ref("voice_assignment", 'd'))
    private fun key(inputs: JSONObject): String {
        val fields = JSONObject().put("schema_version", 2)
        listOf("reading_book", "segmentation", "attribution", "voice_assignment").forEach {
            fields.put(it, inputs.getJSONObject(it))
        }
        return NativeComposition.digest(NativeComposition.canonical(fields).toByteArray())
    }
    private fun manifest(inputs: JSONObject) = JSONObject().put("chapter_id", "chapter")
        .put("inputs", inputs).put("plan_key", key(inputs))
    private fun head(inputs: JSONObject) = JSONObject().put("reading_book", inputs.getJSONObject("reading_book"))
    private fun chapter(plan: String? = null) = JSONObject().put("chapter_id", "chapter")
        .put("coverage", JSONObject().put("plan_key", plan ?: JSONObject.NULL))

    @Test fun firstWindowRegistersOnlyThreeNewInputsAndNeverTheCurrentReading() {
        val inputs = inputs()
        val actual = WindowInputRegistration.requiredRoots(head(inputs), chapter(), manifest(inputs), inputs)
        assertEquals(listOf("whisperbook.segmentation", "whisperbook.attribution", "whisperbook.voice_assignment"), actual.map { it.getString("schema_id") })
        assertEquals(listOf("segmentation", "attribution", "voice_assignment").map { NativeComposition.canonical(inputs.getJSONObject(it)) }, actual.map(NativeComposition::canonical))
    }

    @Test fun nativeSameBasisProofSkipsRegistrationForLaterDisjointWindows() {
        val inputs = inputs()
        val manifest = manifest(inputs).put("start_ordinal", 128).put("end_ordinal", 180)
        assertTrue(WindowInputRegistration.requiredRoots(head(inputs), chapter(key(inputs)), manifest, inputs).isEmpty())
    }

    @Test fun fullReadingTupleMustMatchEvenWhenItsDigestIsUnchanged() {
        val original = inputs()
        for ((field, value) in listOf("schema_version" to 2, "media_type" to "application/octet-stream", "byte_length" to 129)) {
            val changed = JSONObject(original.toString())
            changed.getJSONObject("reading_book").put(field, value)
            assertTrue(runCatching { WindowInputRegistration.requiredRoots(head(original), chapter(), manifest(changed), changed) }.isFailure)
        }
    }

    @Test fun forgedManifestOrDifferentNativeBasisCannotAuthorizeSkipping() {
        val inputs = inputs()
        assertTrue(runCatching { WindowInputRegistration.requiredRoots(head(inputs), chapter(), manifest(inputs).put("plan_key", "0".repeat(64)), inputs) }.isFailure)
        assertTrue(runCatching { WindowInputRegistration.requiredRoots(head(inputs), chapter("0".repeat(64)), manifest(inputs), inputs) }.isFailure)
        val changed = JSONObject(inputs.toString()).put("attribution", ref("attribution", 'e'))
        assertTrue(runCatching { WindowInputRegistration.requiredRoots(head(inputs), chapter(), manifest(changed), inputs) }.isFailure)
        assertTrue(runCatching { WindowInputRegistration.requiredRoots(head(inputs), chapter().put("chapter_id", "other"), manifest(inputs), inputs) }.isFailure)
    }
}
