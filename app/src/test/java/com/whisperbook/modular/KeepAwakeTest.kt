package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Test

class KeepAwakeTest {
    private class Recorded : KeepAwake.Lock {
        val calls = mutableListOf<String>()
        override fun acquire(timeoutMs: Long) {
            calls += "acquire $timeoutMs"
        }
        override fun release() {
            calls += "release"
        }
    }

    private var now = 0L
    private val lock = Recorded()
    private val awake = KeepAwake(lock, clock = { now }, lapseMs = 600_000, renewMs = 60_000)

    @Test
    fun holdingAcquiresTheLockForTheLapse() {
        awake.hold()
        assertEquals(listOf("acquire 600000"), lock.calls)
    }

    @Test
    fun progressRenewsTheLockAtMostOnceAMinute() {
        awake.hold()
        now = 59_999
        awake.renew()
        now = 60_000
        awake.renew()
        now = 90_000
        awake.renew()
        now = 120_000
        awake.renew()
        assertEquals(listOf("acquire 600000", "acquire 600000", "acquire 600000"), lock.calls)
    }

    @Test
    fun progressAfterTheLapseTakesTheLockAgain() {
        awake.hold()
        now = 3_600_000
        awake.renew()
        assertEquals(listOf("acquire 600000", "acquire 600000"), lock.calls)
    }

    @Test
    fun progressNeverTakesALockThatWasReleasedOrNeverHeld() {
        now = 120_000
        awake.renew()
        awake.hold()
        awake.release()
        now = 300_000
        awake.renew()
        assertEquals(listOf("acquire 600000", "release"), lock.calls)
    }

    @Test
    fun releasingTwiceReleasesOnce() {
        awake.release()
        awake.hold()
        awake.release()
        awake.release()
        assertEquals(listOf("acquire 600000", "release"), lock.calls)
    }

    @Test
    fun aWorkerHeldAgainAfterReleaseIsHeld() {
        awake.hold()
        awake.release()
        now = 10_000
        awake.hold()
        now = 80_000
        awake.renew()
        assertEquals(listOf("acquire 600000", "release", "acquire 600000", "acquire 600000"), lock.calls)
    }
}
