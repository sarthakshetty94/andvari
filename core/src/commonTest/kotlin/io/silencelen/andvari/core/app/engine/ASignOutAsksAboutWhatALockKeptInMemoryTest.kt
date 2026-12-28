package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * With "Keep me signed in" off, a vault is in memory only, and so is a change in it that hasn't synced. A lock keeps that
 * change for the next unlock. While the vault is locked, andvari can't tell what waits, so a sign-out asks first.
 */
class ASignOutAsksAboutWhatALockKeptInMemoryTest {
    @Test fun lockedASignOutCantTellAndAsks() = runBlocking<Unit> {
        val e = RestoredStopRig.env(createCryptoProvider(), desktop = true)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Waits"), null), "rig: the login is saved, and waits")
        e.consent.on = false
        e.app.atRestConsentChanged()
        val v = assertNotNull(e.app.vault, "rig: the vault stays open")
        assertFalse(v.keptAtRest, "rig: it's in memory only")
        val waits = v.queued().pending.single().mutationId
        e.app.lock()
        assertEquals(1, e.app.waitingInMemory(), "rig: the lock kept the change")

        val asked = assertNotNull(e.app.signOutCheck())
        assertNull(asked.unsentChanges, "the question can't tell how many changes wait")
        assertTrue(asked.needsConfirmation, "so the sign-out asks first")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut(), "and it isn't made without a yes")

        e.server.down = false
        e.unlock()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertTrue(waits in e.server.takenIds, "the server has the change after the next unlock")
    }
}
