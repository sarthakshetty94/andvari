package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A followed move whose rename was refused leaves the account's old copy at rest under the old address, which keeps no
 * pin. Where that copy holds only vaults kept under "Recently removed" and nothing to send, no mark says it may hold
 * changes, so the count of changes is 0. The end of the account at its server deletes that copy too, with the vaults in
 * it. A copy at rest that is not open is never opened to count them, so each question whose end deletes it says that it
 * cannot tell how many kept vaults go, never that none goes: the sign-out (the switch to another account asks the same
 * question), Delete account, and Forget this server for the account kept there.
 */
class EngineKeptVaultsAtAFormerAddressTest {
    private val crypto = createCryptoProvider()
    private val former = OriginCanon.canonicalOrigin("https://former.example")

    /** A vault kept under "Recently removed", with no change parked in it. */
    private fun kept(id: String) =
        HeldVaultRecord(WireVault(id, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, emptyList(), Long.MAX_VALUE)

    /**
     * Signed in, the copy at rest and open, and what such a move leaves: the old copy at rest under the old address, with
     * one vault kept under "Recently removed" and nothing to send, and the account still held there.
     */
    private suspend fun oldCopyLeftBehind(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, userId) = e.account()
        val name = EngineVault.cacheName(e.app, former, userId)
        e.files.open(name, userId).putHeld(kept("kept-at-the-old-address"))
        e.app.noteHeld(former, userId)
        assertEquals(listOf(userId), e.app.heldAt(former), "rig: the account is held at the old address")
        assertEquals(1, assertNotNull(e.files.caches[name], "rig: the old copy is at rest there").heldVaults().size, "rig: it keeps one vault under Recently removed")
        assertEquals(false, e.files.holdsUnsent(name, userId), "rig: nothing in it waits to be sent")
        assertNull(PinStore(e.state).get(former), "rig: the old address keeps no pin")
        assertEquals(listOf(former), e.app.formerAddresses(origin, userId), "rig: an end of the account at its server takes the old copy too")
        return e
    }

    @Test fun theSignOutCannotTellHowManyKeptVaultsGoWithTheOldCopy() = runBlocking<Unit> {
        val e = oldCopyLeftBehind()
        val check = assertNotNull(e.app.signOutCheck(), "rig: the sign-out's question")
        assertEquals(0, check.unsentChanges, "rig: no change waits, and nothing says the old copy may hold one")
        assertEquals(listOf(former), check.formerOrigins, "rig: the question knows its end takes the old address too")
        assertNull(check.heldCopies, "the old copy's kept vaults go with the sign-out and are not counted: cannot tell, never none")
        assertTrue(check.needsConfirmation, "so the sign-out asks first")
    }

    @Test fun deleteAccountCannotTellHowManyKeptVaultsGoWithTheOldCopy() = runBlocking<Unit> {
        val e = oldCopyLeftBehind()
        val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId, "rig: the account's own vault")
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "rig: the deletion's question opens")
        val screen = assertNotNull(e.app.snapshot.account?.deletion, "rig: the deletion's question")
        assertEquals(0, screen.unsentChanges, "rig: no change waits, and nothing says the old copy may hold one")
        assertEquals(listOf(former), screen.formerOrigins, "rig: the question knows its end takes the old address too")
        assertNull(screen.heldCopies, "the old copy's kept vaults go with the deletion and are not counted: cannot tell, never none")
    }

    @Test fun forgetThisServerCannotTellHowManyKeptVaultsGoWithTheOldCopy() = runBlocking<Unit> {
        val e = oldCopyLeftBehind()
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)), "rig: the question of Forget this server")
        assertEquals(0, check.unsentChanges, "rig: no change waits, and nothing says the old copy may hold one")
        assertEquals(listOf(former), check.formerOrigins, "rig: the question knows its end takes the old address too")
        assertNull(check.heldCopies, "the old copy's kept vaults go with the forgetting and are not counted: cannot tell, never none")
        assertTrue(check.needsConfirmation, "so the forgetting asks first")
    }
}
