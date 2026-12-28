package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Two more questions delete a vault kept on this device under Recently removed, a vault the server no longer has: the
 * forgetting of an account whose deletion got no answer, and the removal of an account held as its server's operator.
 * Neither may then say that every change synced, or that everything stays on the server. Read only through calls that
 * exist before the questions count kept vaults; the line keys are named as text.
 */
class EngineKeptVaultRoadsWordsTest {
    private val crypto = createCryptoProvider()

    /** A vault kept under Recently removed, with no change parked in it, so the count of changes stays as it was. */
    private fun kept(id: String) =
        HeldVaultRecord(WireVault(id, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, emptyList(), Long.MAX_VALUE)

    /** A phone's copy at rest, open, not stopped, with nothing waiting; then one vault kept in it. */
    private suspend fun keepingOne(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val cache = assertNotNull(e.files.caches[e.cacheName()], "rig: the copy at rest")
        cache.putHeld(kept("kept-vault-1"))
        assertEquals(1, cache.heldVaults().size, "rig: one vault kept under Recently removed")
        return e
    }

    /** The newest card names the open account as the operator, and this phone checks it now: the hold, its vault open. */
    private suspend fun Env.holdNow() {
        val me = assertNotNull(app.keeper.session).userId
        val signing = assertNotNull(app.keeper.established).account.signing.publicKey
        val s = instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                me, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        app.instancePart.refresh()
    }

    @Test fun forgettingAfterAnUnansweredDeletionDoesNotSayAllSyncedOrStillOnTheServerOverAKeptVault() = runBlocking<Unit> {
        val e = keepingOne()
        val name = e.cacheName()
        val account = assertNotNull(e.app.keeper.session)
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(account.origin, account.userId, true)
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        assertEquals(0, check.unsentChanges, "rig: no change waits, and none is parked in the kept vault")
        assertFalse(check.restoredStop, "rig: not stopped")
        assertNotEquals(
            "DELETION_UNKNOWN_FORGET_ALL_SENT", check.unsentLine.key.name,
            "\"Every change on this device has synced.\" must not stand over a kept vault",
        )
        assertNotEquals(
            "DELETION_UNKNOWN_FORGET_CONFIRM", check.confirmLine.key.name,
            "\"it is still on the server\" must not stand over a vault the server no longer has",
        )
        assertEquals(PlainResult.DONE, e.app.forgetAfterUnknownDeletion(check))
        assertTrue(name in e.files.deleted, "the yes deletes the copy with its kept vault")
    }

    @Test fun removingTheHeldOperatorAccountDoesNotSayEverythingStaysOnTheServerOverAKeptVault() = runBlocking<Unit> {
        val e = keepingOne()
        val name = e.cacheName()
        e.holdNow()
        val held = assertNotNull(
            assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "on ${e.app.snapshot.entry}").heldAsOperator, "rig: the account is held",
        )
        assertEquals(0, held.unsentChanges, "rig: nothing waits")
        assertFalse(held.keptNoCopy, "rig: its copy stays here, locked")
        assertEquals(1, assertNotNull(e.files.caches[name], "rig: the copy stays at rest").heldVaults().size, "rig: the hold deletes nothing")
        assertNotEquals(
            "OPERATOR_HELD_REMOVE_LOSES", held.removeLine.key.name,
            "\"everything already on the server stay\" must not be said over a kept vault",
        )
        assertEquals(PlainResult.DONE, e.app.entry.removeHeldOperatorAccount(held))
        assertTrue(name in e.files.deleted, "the removal deletes the copy with its kept vault")
    }
}
