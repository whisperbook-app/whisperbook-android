package com.whisperbook.modular.ui

import com.whisperbook.modular.Benchmark
import com.whisperbook.modular.BenchmarkResult
import com.whisperbook.modular.CastRouting.RANKER
import com.whisperbook.modular.CastRouting.RANKER_GPU
import com.whisperbook.modular.CastRouting.RANKER_NPU
import com.whisperbook.modular.PackResult
import com.whisperbook.modular.PackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkScreenTest {
    private val plan =
        listOf(
            PackResult(RANKER, PackState.Done),
            PackResult(RANKER_GPU, PackState.NotInstalled),
            PackResult(RANKER_NPU, PackState.NotOnThisPhone),
        )

    @Test
    fun rows_before_any_run() {
        val rows = BenchmarkRows.build(plan, null)
        assertEquals(listOf(RANKER, RANKER_GPU, RANKER_NPU), rows.map { it.module })
        assertEquals(listOf(RowValue.NotRun, RowValue.NotInstalled, RowValue.NotOnThisPhone), rows.map { it.value })
        assertEquals(listOf(true, false, false), rows.map { it.reference })
    }

    @Test
    fun rows_after_run() {
        val installed = plan.map { if (it.module == RANKER_GPU) it.copy(state = PackState.Done) else it }
        val last =
            BenchmarkResult(
                listOf(
                    PackResult(RANKER, PackState.Done, seconds = 41.2),
                    PackResult(RANKER_GPU, PackState.Done, seconds = 18.7, agreement = 0.99),
                    PackResult(RANKER_NPU, PackState.NotOnThisPhone),
                ),
                "1.7.3",
                0,
            )
        val rows = BenchmarkRows.build(installed, last).associateBy { it.module }
        assertEquals(RowValue.Seconds(41.2), rows.getValue(RANKER).value)
        assertNull(rows.getValue(RANKER).agreement)
        assertEquals(RowValue.Seconds(18.7), rows.getValue(RANKER_GPU).value)
        assertEquals(0.99, rows.getValue(RANKER_GPU).agreement!!, 1e-9)
    }

    @Test
    fun a_pack_removed_since_the_run_says_so() {
        val last = BenchmarkResult(listOf(PackResult(RANKER_GPU, PackState.Done, seconds = 18.7)), "1.7.3", 0)
        val gpu = BenchmarkRows.build(plan, last).first { it.module == RANKER_GPU }
        assertEquals(RowValue.NotInstalled, gpu.value)
    }

    @Test
    fun a_failed_run_shows_failed() {
        val last = BenchmarkResult(listOf(PackResult(RANKER, PackState.Failed, error = "x")), "1.7.3", 0)
        assertEquals(RowValue.Failed, BenchmarkRows.build(plan, last).first().value)
    }

    @Test
    fun benchmark_sits_under_settings() {
        val stack = Navigation.stackFor(Screen.Benchmark)
        assertEquals(listOf(Screen.Home, Screen.Settings, Screen.Benchmark), stack)
        assertEquals(stack, Navigation.without(stack, story = false))
        assertEquals(Navigation.stackFor(Screen.Settings), Navigation.back(stack))
    }
}
