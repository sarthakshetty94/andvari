package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * "Forget this server" deletes the vaults kept on this device under Recently removed with the copies held there: vaults
 * the account no longer has on the server, so this device's copy of them may be the last. With nothing else to ask about,
 * the check still asks first, and a yes given before a vault was kept there covers none. Read only through calls that
 * exist before the check counts kept vaults, so each check reads the same before and after the count exists; the line
 * keys are named as text.
 */
class EngineForgetServerCountsHeldTest {
    private val crypto = createCryptoProvider()

    /** A vault kept under Recently removed, with no change parked in it, so the count of changes stays as it was. */
    private fun kept(id: String) =
        HeldVaultRecord(WireVault(id, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, emptyList(), Long.MAX_VALUE)

    /** A copy at rest, open, not stopped, with nothing waiting and nothing asked; then [n] vaults kept in it. */
    private suspend fun keeping(n: Int): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val before = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertFalse(before.needsConfirmation, "rig: nothing kept and nothing waiting, nothing is asked")
        val cache = assertNotNull(e.files.caches[e.cacheName()], "rig: the copy at rest")
        for (i in 1..n) cache.putHeld(kept("kept-vault-$i"))
        assertEquals(n, cache.heldVaults().size, "rig: $n vaults kept under Recently removed")
        return e
    }

    /** [n] kept vaults and nothing else: the check asks, the forgetting asked for at once deletes nothing, the yes does. */
    private suspend fun keptVaultsAreAskedAbout(n: Int) {
        val e = keeping(n)
        val name = e.cacheName()
        val instance = assertNotNull(e.app.snapshot.instance)
        val check = assertNotNull(e.app.instance.forgetServerCheck(instance))
        assertFalse(check.restoredStop, "rig: not stopped")
        assertEquals(0, check.unsentChanges, "rig: no change waits, and none is parked in the kept vaults")
        assertTrue(check.needsConfirmation, "$n kept vaults go with the forgetting: it asks first")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(instance), "not forgotten at once")
        assertFalse(name in e.files.deleted, "the copy with its kept vaults is not deleted")
        assertEquals(n, assertNotNull(e.files.caches[name]).heldVaults().size, "the kept vaults stay")
        // The yes to the check on show forgets the server, the kept vaults with it.
        val yes = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(yes))
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        assertTrue(name in e.files.deleted, "the yes deletes the copy with its kept vaults")
    }

    @Test fun oneVaultKeptUnderRecentlyRemovedWithNothingUnsentIsAskedAbout() = runBlocking<Unit> { keptVaultsAreAskedAbout(1) }

    @Test fun threeVaultsKeptUnderRecentlyRemovedWithNothingUnsentAreAskedAbout() = runBlocking<Unit> { keptVaultsAreAskedAbout(3) }

    /** A check handed out before a vault was kept there says nothing of it: it is no yes for the forgetting that deletes it. */
    @Test fun aYesGivenBeforeAVaultWasKeptIsStaleAndTheCopyStays() = runBlocking<Unit> {
        val e = keeping(0)
        val name = e.cacheName()
        val first = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertFalse(first.needsConfirmation, "rig: nothing to ask about yet")
        assertNotNull(e.files.caches[name]).putHeld(kept("kept-later"))
        val now = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertNotSame(first, now, "a vault kept since: a new check")
        assertEquals(PlainResult.STALE, e.app.instance.forgetServerConfirmed(first), "the yes was for what was held then")
        assertFalse(name in e.files.deleted, "the copy stays")
        assertEquals(1, assertNotNull(e.files.caches[name]).heldVaults().size, "and its kept vault")
    }

    /** Twin: with nothing kept and nothing waiting, nothing is asked and the forgetting goes ahead at once. */
    @Test fun twin_nothingKeptAndNothingWaitingIsNotAskedAbout() = runBlocking<Unit> {
        val e = keeping(0)
        val name = e.cacheName()
        assertEquals(PlainResult.DONE, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)))
        assertTrue(name in e.files.deleted)
    }

    /** The lines of the held count exist, final, and each names the place the vaults are kept; the count has its slot. */
    @Test fun theForgetHeldLinesExistAndNameThePlace() {
        for (key in listOf("FORGET_HELD_LOST_ONE", "FORGET_HELD_LOST", "FORGET_HELD_UNKNOWN")) {
            val copy = assertNotNull(CopyKey.entries.firstOrNull { it.name == key }, "$key: no such line")
            assertTrue("Recently removed" in copy.english, "$key: names the place the vaults are kept")
            assertFalse(copy.awaitingOwner, "$key")
        }
        val many = assertNotNull(CopyKey.entries.firstOrNull { it.name == "FORGET_HELD_LOST" }, "FORGET_HELD_LOST: no such line")
        assertTrue("{0}" in many.english, "the count's slot")
    }
}
