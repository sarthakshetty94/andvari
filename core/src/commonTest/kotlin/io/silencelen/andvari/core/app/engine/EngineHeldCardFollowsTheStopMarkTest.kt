package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * A phone holds an account as its server's operator while a pull of that account is on its way, so the card is made then, over
 * the account's copy at rest. Where the pull meets a jump of the server's change counter, the engine marks the stop on that
 * copy after the card was made. The card on show then follows: it names the stop and no longer says that every change has
 * synced. Where the pull meets no jump, the card on show stays the one made at the hold. The cases use only calls that existed
 * before the card followed the mark.
 */
class EngineHeldCardFollowsTheStopMarkTest {
    private val crypto = createCryptoProvider()

    /** The card the first screen on show draws; null where it draws none. */
    private fun RestoredStopRig.Env.cardOnShow(): HeldOperatorAccount? =
        assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "rig: on ${app.snapshot.entry}").heldAsOperator

    /**
     * The hold: a pull is on its way over the account's copy at rest when this phone checks a newer card that names the
     * account as its server's operator. With [jump], the server's change counter has jumped since this copy last synced.
     * Answers the card on show at the hold, read before the pull got its answer.
     */
    private suspend fun RestoredStopRig.Env.heldWhileAPullIsOnItsWay(jump: Boolean): HeldOperatorAccount {
        copyAtRest()
        val (_, userId) = account()
        val signing = assertNotNull(app.keeper.established, "rig: the vault is open").account.signing.publicKey
        val content = assertNotNull(app.content, "rig: the vault is open")
        if (jump) {
            server.rev += RestoredStopRig.JUMP
            server.lastJumpRev = server.rev
        }
        var atHold: HeldOperatorAccount? = null
        server.during[WireRoute.SYNC] = {
            withTimeout(10_000) {
                val s = instance
                s.cards += InstanceCard.sign(
                    crypto, s.operatorSign,
                    CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                        userId, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
                )
                app.instancePart.refresh()
            }
            atHold = cardOnShow()
        }
        runCatching { content.syncQuietly() }
        server.during.remove(WireRoute.SYNC)
        assertEquals(AppPhase.ENTRY, app.snapshot.phase, "rig: the account is held")
        return assertNotNull(atHold, "rig: the card was on show while the pull was held")
    }

    @Test fun aStopTheEngineMarksAfterTheHoldIsOnTheCardOnShow() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val atHold = e.heldWhileAPullIsOnItsWay(jump = true)
        val (origin, userId) = e.account()
        assertFalse(atHold.stopped, "rig: the card at the hold was made before the pull met the jump")
        assertNotNull(e.files.caches[e.cacheName()]?.clientState(ItemStore.RESTORED_STOP), "rig: the pull met the jump and marked the copy at rest")
        assertEquals(true, e.app.copyStopRead(origin, userId), "rig: the copy at rest reads as stopped")
        val card = assertNotNull(e.cardOnShow(), "rig: the account is still held")
        assertNotEquals(
            CopyKey.OPERATOR_HELD_REMOVE_ALL_SENT_KEPT, card.removeLine.key,
            "the card on show never says that every change has synced over the stopped copy",
        )
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_STOPPED_COPY, card.stoppedLine?.key, "the card on show names the stop")
        assertSame(e.app.heldAsOperator(), card, "the card on show is the one the engine makes now, so a yes given to it is not refused as stale")
    }

    @Test fun withNoStopMarkedTheCardOnShowStaysTheOneMadeAtTheHold() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val atHold = e.heldWhileAPullIsOnItsWay(jump = false)
        assertNotNull(e.files.caches[e.cacheName()], "rig: the copy stays at rest")
        assertNull(e.files.caches[e.cacheName()]?.clientState(ItemStore.RESTORED_STOP), "rig: the pull met no jump, and nothing is marked")
        val card = assertNotNull(e.cardOnShow(), "rig: the account is still held")
        assertSame(atHold, card, "with no stop marked, the card on show stays the one made at the hold")
        assertNull(card.stoppedLine, "it names no stop")
        assertSame(card, e.app.heldAsOperator(), "and it is the one the engine makes now")
    }
}
