package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An account that signed out here left no copy on the device, but its signed changes to shared vaults wait. Where "Forget
 * this server" counts some of those, its line says that the changes are lost, and not that they go with a copy.
 */
class TheForgettingNamesNoCopyOfAnAccountThatSignedOutTest {
    private fun line(unsent: Int?, signedOut: Boolean): String? =
        ForgetServerCheck("https://h.example", false, unsent, false, signedOutChanges = signedOut).countLine?.english

    @Test fun theLineSaysThatTheChangesAreLost() {
        assertEquals("1 change made on this device hasn't synced. If the server doesn't have it, it's lost when you forget this server.", line(1, signedOut = true))
        assertEquals("3 changes made on this device haven't synced. Any the server doesn't have are lost when you forget this server.", line(3, signedOut = true))
    }

    @Test fun elsewhereItSaysWhatItSaid() {
        assertEquals("1 change made on this device hasn't synced. If the server doesn't have it, it goes with this device's copy.", line(1, signedOut = false))
        assertEquals("3 changes made on this device haven't synced. Any the server doesn't have go with this device's copy.", line(3, signedOut = false))
        assertEquals(null, line(0, signedOut = false))
    }
}
