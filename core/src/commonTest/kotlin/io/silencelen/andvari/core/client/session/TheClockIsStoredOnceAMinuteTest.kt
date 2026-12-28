package io.silencelen.andvari.core.client.session

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * With quick unlock on, every page that the open vault publishes asks whether it can still be used, and that asks for the
 * latest time this device's clock has shown. The device's records are one file, written whole, so that time is stored once a
 * minute at most. If the clock is set back later, the stored time still counts.
 */
class TheClockIsStoredOnceAMinuteTest {
    /** The device's records, which count how often the clock's latest time is stored. */
    private class Records(private val inner: DeviceState) : DeviceState by inner {
        var stored = 0

        override fun set(key: String, value: String?) {
            if (key == QuickUnlockKeeper.KEY_HIGH_WATER) stored++
            inner.set(key, value)
        }
    }

    @Test
    fun askedManyTimesInAMinuteItIsStoredOnce() = runBlocking<Unit> {
        val records = Records(MemoryDeviceState())
        val d = QuickUnlockDevice.make(records)
        assertTrue(d.usable(), "bed: quick unlock can be used")
        records.stored = 0
        repeat(50) {
            d.clocks.advance(1_000)
            assertTrue(d.quick.status().usable, "bed: quick unlock can still be used")
        }
        assertTrue(records.stored <= 1, "fifty questions in fifty seconds store it once at most: ${records.stored} times")
    }

    @Test
    fun afterTheClockIsSetBackTheStoredTimeStillCounts() = runBlocking<Unit> {
        val d = QuickUnlockDevice.make()
        assertTrue(d.usable(), "bed: quick unlock can be used")
        val day = 24L * 3600 * 1000
        // Only the wall clock moves: the time since the device started says nothing here.
        d.clocks.wall += day
        assertTrue(d.usable(), "bed: a day later it can be used")
        d.clocks.wall += 30 * day
        assertFalse(d.usable(), "after 31 days the master password is due")
        d.clocks.wall -= 30 * day
        assertFalse(d.usable(), "and setting the clock back 30 days changes nothing")
    }
}
