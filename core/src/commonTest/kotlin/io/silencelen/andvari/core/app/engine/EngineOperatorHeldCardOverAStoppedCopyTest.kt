package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A phone holds an account as its server's operator, and its copy at rest says that it stopped at a jump of the server's
 * change counter: that copy may hold saves the server no longer has, and the removal deletes it. With nothing unsent, the
 * question before the removal then says only what is deleted and what stays, never that every change on this phone has synced.
 */
class EngineOperatorHeldCardOverAStoppedCopyTest {
    private val crypto = createCryptoProvider()

    /** The hold, while the vault is open: a newer card names the account as its server's operator, and this phone checks it. */
    private suspend fun Env.hold() {
        val me = assertNotNull(app.keeper.session, "rig: signed in").userId
        val signing = assertNotNull(app.keeper.established, "rig: the vault is open").account.signing.publicKey
        val s = instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                me, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        app.instancePart.refresh()
    }

    /**
     * The hold comes first, over an open copy at rest with nothing waiting. Then the closed copy gets the mark of a stop, as
     * the item engine writes it: the copy's cursor and a number served far above it. The first screen keeps the card it was
     * given at the hold, so the card is read again as the engine makes it now: the one the yes is checked against.
     */
    @Test fun overAStoppedCopyWithNothingUnsentTheRemovalSaysOnlyWhatIsDeleted() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, userId) = e.account()
        val name = e.cacheName()
        e.hold()
        assertNotNull(
            assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "rig: on ${e.app.snapshot.entry}").heldAsOperator,
            "rig: the account is held",
        )
        val copy = assertNotNull(e.files.caches[name], "rig: the hold deletes nothing: the copy stays at rest")
        val cursor = copy.cursor()
        ItemStore(copy).setRestoredStop(cursor, cursor + RestoredStopRig.JUMP)
        assertEquals(true, e.app.copyStopRead(origin, userId), "rig: the copy at rest reads as stopped")
        val held = assertNotNull(e.app.heldAsOperator(), "rig: the account is still held")
        assertEquals(0, held.unsentChanges, "rig: no change waits to be sent")
        assertFalse(held.keptNoCopy, "rig: the copy stays here, locked")
        assertNull(held.heldCopies, "rig: this phone can't tell how many kept vaults go with a copy at rest")
        assertEquals(0, held.caughtLoginsWaiting(e.queue), "rig: no caught login waits")
        assertEquals(0, held.queuedPasskeys, "rig: no passkey waits")
        assertEquals(
            CopyKey.OPERATOR_HELD_REMOVE_DELETES_COPY, held.removeLineWith(0).key,
            "a stopped copy may hold saves the server doesn't have: say only what is deleted and what stays",
        )
    }
}
