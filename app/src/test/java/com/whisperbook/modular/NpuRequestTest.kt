package com.whisperbook.modular

import com.whisperbook.modular.CastRouting.RANKER
import com.whisperbook.modular.CastRouting.RANKER_GPU
import com.whisperbook.modular.CastRouting.RANKER_NPU
import org.junit.Assert.*
import org.junit.Test

class NpuRequestTest {
    private fun facts(socModel: String? = "SM8650", socMaker: String? = "QTI") =
        DeviceFacts(
            manufacturer = "Maker",
            model = "Phone 9",
            socMaker = socMaker,
            socModel = socModel,
            sdk = 35,
            abis = listOf("arm64-v8a"),
            appVersion = "1.7.1",
            appCode = 105,
        )

    private val last =
        BenchmarkResult(
            listOf(
                PackResult(RANKER, PackState.Done, seconds = 41.2),
                PackResult(RANKER_GPU, PackState.Done, seconds = 18.7, agreement = 0.99),
                PackResult(RANKER_NPU, PackState.NotOnThisPhone),
            ),
            "1.7.1",
            0,
        )

    @Test
    fun request_shown_off_measured_npus() {
        assertFalse(NpuRequest.shown("SM8735"))
        assertTrue(NpuRequest.shown("SM8650"))
        assertTrue(NpuRequest.shown(null))
    }

    @Test
    fun kind_by_maker() {
        assertEquals(RequestKind.Npu, NpuRequest.kind("QTI"))
        for (maker in listOf("Google", "Samsung", null)) assertEquals(RequestKind.Faster, NpuRequest.kind(maker))
    }

    @Test
    fun subject_names_soc() {
        assertEquals("NPU model request: SM8650 (QTI)", NpuRequest.subject(facts()))
        assertEquals("Faster model request: unknown (unknown)", NpuRequest.subject(facts(null, null)))
    }

    @Test
    fun body_lists_facts_and_results() {
        val body = NpuRequest.body(facts(), last)
        assertTrue(body, "Phone: Maker Phone 9" in body)
        assertTrue(body, "SoC: SM8650 (QTI)" in body)
        assertTrue(body, "Android SDK: 35" in body)
        assertTrue(body, "ABIs: arm64-v8a" in body)
        assertTrue(body, "App: 1.7.1 (105)" in body)
        assertTrue(body, "cast-ranker: 41.2 s" in body)
        assertTrue(body, "cast-ranker-gpu: 18.7 s, 99% same answers" in body)
        assertTrue(body, "cast-ranker-npu: not on this phone" in body)
        assertFalse(body, "no NPU or GPU support" in body)
        assertTrue(body, body.trimEnd().endsWith("You can add anything before sending."))
    }

    @Test
    fun body_without_benchmark() {
        assertTrue("No benchmark run yet." in NpuRequest.body(facts(), null))
    }

    @Test
    fun faster_body_says_no_support() {
        assertTrue("no NPU or GPU support" in NpuRequest.body(facts("Tensor G4", "Google"), null))
    }

    @Test
    fun failed_and_missing_packs_are_named() {
        val body =
            NpuRequest.body(
                facts(),
                BenchmarkResult(
                    listOf(
                        PackResult(RANKER, PackState.Failed, error = "/data/user/0/secret"),
                        PackResult(RANKER_GPU, PackState.NotInstalled),
                    ),
                    "1.7.1",
                    0,
                ),
            )
        assertTrue(body, "cast-ranker: failed" in body)
        assertTrue(body, "cast-ranker-gpu: not installed" in body)
        // An error message can carry a path; the request never does.
        assertFalse(body, "/data/" in body)
    }

    @Test
    fun body_has_no_book_fields() {
        val body = NpuRequest.body(facts(), last).lowercase()
        for (word in listOf("title", "/data/", "book")) assertFalse(word, word in body)
    }

    /** Some mail apps read only the link: subject and body travel in it too. */
    @Test
    fun mailto_carries_subject_and_body() {
        assertEquals(
            "mailto:owner@example.com?subject=NPU%20model%20request%3A%20SM8650%20%28QTI%29&body=a%20b%0Ac%2B1%25",
            NpuRequest.mailto("owner@example.com", "NPU model request: SM8650 (QTI)", "a b\nc+1%"),
        )
        assertEquals("mailto:?subject=s&body=b", NpuRequest.mailto("", "s", "b"))
    }
    @Test
    fun request_body_marks_estimates() {
        val estimate =
            EstimateResult(
                listOf(
                    Estimate(RANKER, 25.0, 20.0, 31.0, source = Source.Estimated),
                    Estimate(RANKER_GPU, source = Source.NotOnThisPhone),
                    Estimate(RANKER_NPU, source = Source.NoModel),
                    Estimate("voice", low = 0.4, high = 0.8, rtf = 0.6, source = Source.Estimated),
                    Estimate("voice-fr", source = Source.Failed, note = "/data/user/0/x/probe-cpu.onnx: not the CPU probe"),
                    Estimates.systemVoice(0.3, 41.9),
                ),
                "1.8.3",
                1,
                1,
                0,
                mapOf("cpu" to 37.1),
            )
        val body = NpuRequest.body(facts(), last, estimate)
        assertTrue(body, body.contains("Quick estimate (calibration 1):"))
        assertTrue(body, body.contains("cast-ranker: about 25 s (20-31 s), estimate"))
        assertTrue(body, body.contains("cast-ranker-npu: no model"))
        assertTrue(body, body.contains("voice: about 0.6x real time, estimate"))
        assertTrue(body, body.contains("voice-fr: failed"))
        assertTrue(body, body.contains("system-voice: 0.01x real time, measured"))
        assertTrue(body, body.contains("CPU probe: 37.1 ms"))
        // A failure's message can hold a path: it is not sent.
        assertFalse(body, body.contains("/data/"))
        assertTrue(body.endsWith("You can add anything before sending.\n"))
    }

    @Test
    fun body_without_estimate() {
        assertTrue(NpuRequest.body(facts(), last, null).contains("No quick estimate yet."))
    }

}
