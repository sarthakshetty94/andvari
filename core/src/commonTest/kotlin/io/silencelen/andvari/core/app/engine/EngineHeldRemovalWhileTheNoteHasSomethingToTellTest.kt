package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.CloseRoad
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The removal of an account a phone holds as its server's admin account, while the account's note still has something
 * to tell: the removal is a sign-out's road, so its question never says that every change has synced, and a yes given to
 * the card shown before the note changed removes nothing. With nothing noted, the question says that the changes have
 * synced, and the yes removes the account. The note's own lines are [EngineHeldRemovalSaysTheNoteTest]'s.
 */
class EngineHeldRemovalWhileTheNoteHasSomethingToTellTest {
    private val crypto = createCryptoProvider()

    /** A newer card names the signed-in account as its server's operator, and this phone checks it. */
    private suspend fun RestoredStopRig.Env.cardNamesMe(userId: String, signing: ByteArray) {
        val s = instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                userId, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        app.instancePart.refresh()
    }

    private fun RestoredStopRig.Env.held(): HeldOperatorAccount =
        assertNotNull(assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "rig: on ${app.snapshot.entry}").heldAsOperator, "rig: the account is held")

    /**
     * The copy at rest, its vault open; where [note], an editor's end leaves work not saved in the account's note; then the
     * newest card makes the account the admin account. Gives the account's server and id.
     */
    private suspend fun RestoredStopRig.Env.heldAfter(note: Boolean): Pair<String, String> {
        copyAtRest()
        val (origin, userId) = account()
        val signing = assertNotNull(app.keeper.established).account.signing.publicKey
        if (note) app.stores.editorEndAt(origin, userId, CloseRoad.SERVER_END, null)
        assertEquals(note, app.stores.holdsUnsaved(origin, userId), "rig: the note holds the editor's end, or nothing")
        cardNamesMe(userId, signing)
        assertEquals(note, app.stores.holdsUnsaved(origin, userId), "rig: the note outlasts the hold")
        return origin to userId
    }

    /** The card on show, with nothing on it that keeps its question from saying that every change has synced. */
    private fun RestoredStopRig.Env.plainCard(): HeldOperatorAccount {
        val card = held()
        assertEquals(0, card.unsentChanges, "rig: no change waits")
        assertFalse(card.keptNoCopy, "rig: the server's rules allow a copy")
        assertFalse(card.stopped, "rig: the copy is not stopped")
        assertNotEquals(0, card.heldCopies, "rig: a copy at rest is not opened to count the vaults kept under Recently removed")
        return card
    }

    @Test fun whileTheNoteStillHasSomethingToTellTheQuestionNeverSaysThatEveryChangeHasSynced() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.heldAfter(note = true)
        assertEquals(
            CopyKey.OPERATOR_HELD_REMOVE_DELETES_COPY, e.plainCard().removeLine.key,
            "while the note still has something to tell, the question says only what is deleted and what stays",
        )
    }

    @Test fun aYesToTheCardShownBeforeTheNoteChangedRemovesNothing() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val (origin, userId) = e.heldAfter(note = false)
        val card = e.plainCard()
        e.app.stores.editorEndAt(origin, userId, CloseRoad.SERVER_END, null)
        assertTrue(e.app.stores.holdsUnsaved(origin, userId), "rig: the note holds the editor's end now")
        assertEquals(PlainResult.STALE, e.app.entry.removeHeldOperatorAccount(card), "a yes to the card shown before the note changed")
        assertTrue(assertNotNull(e.app.keeper.session, "nothing removed: the account is kept").heldAsOperator, "nothing removed: the account is still held")
    }

    @Test fun nothingNoted_theQuestionSaysWhatItSaidBeforeAndTheYesRemoves() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.heldAfter(note = false)
        val card = e.plainCard()
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_ALL_SENT_KEPT, card.removeLine.key, "with nothing noted, the question says what it said before")
        assertEquals(PlainResult.DONE, e.app.entry.removeHeldOperatorAccount(card), "and a yes to the card on show removes the account")
    }
}
