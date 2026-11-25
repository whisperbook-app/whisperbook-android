package com.whisperbook.modular

import com.whisperbook.modular.CastRouting.RANKER
import com.whisperbook.modular.CastRouting.RANKER_GPU
import com.whisperbook.modular.CastRouting.RANKER_NPU
import com.whisperbook.modular.PackState.Done
import com.whisperbook.modular.PackState.Failed
import com.whisperbook.modular.PackState.NotInstalled
import com.whisperbook.modular.PackState.NotOnThisPhone
import org.junit.Assert.*
import org.junit.Test

class BenchmarkTest {
    private val all: (String) -> Boolean = { true }

    @Test
    fun plan_on_sm8735_runs_all_installed() {
        val plan = Benchmark.plan("SM8735", "QTI", all)
        assertEquals(listOf(Done, Done, Done), plan.map { it.state })
        assertEquals(Benchmark.ORDER, Benchmark.toRun(plan))
    }

    @Test
    fun plan_on_other_qualcomm_skips_npu() {
        val plan = Benchmark.plan("SM8650", "QTI", all).associate { it.module to it.state }
        assertEquals(Done, plan[RANKER_GPU])
        assertEquals(NotOnThisPhone, plan[RANKER_NPU])
    }

    @Test
    fun plan_before_android_12_is_cpu_only() {
        val plan = Benchmark.plan(null, null, all).associate { it.module to it.state }
        assertEquals(mapOf(RANKER to Done, RANKER_GPU to NotOnThisPhone, RANKER_NPU to NotOnThisPhone), plan)
    }

    @Test
    fun plan_marks_missing_packs() {
        val plan = Benchmark.plan("SM8735", "QTI") { it == RANKER }
        assertEquals(listOf(Done, NotInstalled, NotInstalled), plan.map { it.state })
        assertEquals(listOf(RANKER), Benchmark.toRun(plan))
    }

    @Test
    fun agreement_counts_equal_spans() {
        val reference = mapOf("a" to "x", "b" to "y", "c" to "z", "d" to "w")
        assertEquals(0.5, Benchmark.agreement(reference, mapOf("a" to "x", "b" to "y", "c" to "q"))!!, 1e-9)
        assertNull(Benchmark.agreement(emptyMap(), mapOf("a" to "x")))
    }

    @Test
    fun recommendation_is_fastest_done() {
        val results =
            listOf(
                PackResult(RANKER, Done, seconds = 40.0),
                PackResult(RANKER_GPU, Done, seconds = 18.0, agreement = 0.99),
                PackResult(RANKER_NPU, Failed, error = "x"),
            )
        assertEquals(RANKER_GPU, Benchmark.recommend(results))
    }

    @Test
    fun recommendation_ties_go_to_the_reference_order() {
        val results = listOf(PackResult(RANKER, Done, seconds = 10.0), PackResult(RANKER_GPU, Done, seconds = 10.0))
        assertEquals(RANKER, Benchmark.recommend(results))
    }

    @Test
    fun recommendation_skips_failed() {
        val results = Benchmark.ORDER.map { PackResult(it, Failed, error = "x") }
        assertNull(Benchmark.recommend(results))
        // Planned packs that never ran (no seconds) are not a recommendation either.
        assertNull(Benchmark.recommend(Benchmark.plan("SM8735", "QTI", all)))
    }

    @Test
    fun selection_keeps_slower_fallbacks() {
        assertEquals(mapOf(RANKER_GPU to true, RANKER_NPU to false), Benchmark.selectionFor(RANKER_GPU))
        assertEquals(
            mapOf(RANKER to true, RANKER_GPU to false, RANKER_NPU to false),
            Benchmark.selectionFor(RANKER),
        )
        assertEquals(mapOf(RANKER_NPU to true), Benchmark.selectionFor(RANKER_NPU))
    }
}
