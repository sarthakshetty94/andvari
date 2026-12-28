package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A copy of the account at rest beside a vault of it held in memory, readable and not stopped, keeping a vault under
 * Recently removed: the opening in memory does not see that vault, and the sign-out and "Forget this server" delete it
 * with the copy. The counts of held copies say "cannot tell" there, never 0. The rig's files give no check of whether a
 * copy is at rest, so they cannot tell that none is.
 */
class EngineHeldBesideMemoryCountTest {
    private val crypto = createCryptoProvider()

    private fun kept(id: String) =
        HeldVaultRecord(WireVault(id, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, emptyList(), Long.MAX_VALUE)

    @Test fun aCopyAtRestKeepingAVaultBesideAVaultHeldInMemoryMakesTheHeldCountsUnknown() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.copyAtRest()
        val name = e.cacheName()
        val (origin, user) = e.account()
        e.consent.on = false
        assertIs<EngineDesktopAppApi>(e.app).atRestConsentChanged()
        assertFalse(assertNotNull(e.app.vault, "rig: a vault is open").keptAtRest, "rig: the vault goes on in memory")
        // A copy of the account lies at rest beside it, held here, readable and not stopped, keeping one vault.
        e.files.open(name, user).putHeld(kept("kept-at-rest"))
        e.app.noteHeld(origin, user)
        assertEquals(false, e.files.stopMarked(name, user), "rig: the copy at rest is not stopped")
        val forget = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertFalse(forget.restoredStop, "rig: no copy there is stopped")
        assertNull(forget.heldCopies, "Forget this server: what the copy at rest keeps is not seen, so cannot tell, never 0")
        assertEquals("FORGET_HELD_UNKNOWN", forget.heldLine?.key?.name)
        assertTrue(forget.needsConfirmation)
        val signOut = assertNotNull(e.app.signOutCheck())
        assertNull(signOut.heldCopies, "the sign-out: cannot tell, never 0")
        assertEquals("SIGN_OUT_HELD_UNKNOWN", signOut.heldLine?.key?.name)
        assertTrue(signOut.needsConfirmation)
    }
}
