package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.CloseRoad
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.items.ItemCacheNames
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The question that removes an account a phone holds as its server's admin account says what the account's note still has
 * to tell, with no name and no number. No vault of that account opens on a phone, so the last line says that the phone
 * can't tell more, and sends the person to the vault in the andvari desktop app. A record of loss lines not yet seen is
 * said too, and the yes to the card that says it deletes it. With nothing noted, nothing more is said.
 */
class EngineHeldRemovalSaysTheNoteTest {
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

    @Test fun theQuestionSaysWhatTheNoteStillHasToTellThenSendsThePersonToTheDesktopApp() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.heldAfter(note = true)
        assertEquals(
            listOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_OPERATOR_HELD), e.plainCard().notedLines.map { it.key },
            "the question says what the note still has to tell, then that only the desktop app can say more",
        )
    }

    @Test fun theRecordOfMessagesNotYetSeenIsSaidAndTheYesToTheCardThatSaysItDeletesIt() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val (origin, userId) = e.heldAfter(note = false)
        val first = e.plainCard()
        val record = e.records.record(ItemCacheNames.keptPrefix(crypto, origin, userId) + ContentStores.UNSHOWN_LINES)
        assertTrue(record.write(byteArrayOf(1)), "rig: a record of loss lines not yet seen lies at rest")
        assertEquals(PlainResult.STALE, e.app.entry.removeHeldOperatorAccount(first), "a yes to the card shown before the record lay there removes nothing")
        val card = e.plainCard()
        assertEquals(
            listOf(CopyKey.UNTOLD_MESSAGES, CopyKey.UNTOLD_OPERATOR_HELD), card.notedLines.map { it.key },
            "the question says that earlier messages may not have been seen, then that only the desktop app can say more",
        )
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_DELETES_COPY, card.removeLine.key, "and never that every change has synced")
        assertEquals(PlainResult.DONE, e.app.entry.removeHeldOperatorAccount(card), "rig: the yes to the card that says it")
        assertNull(record.read(), "the yes deleted the record its question named")
    }

    @Test fun nothingNoted_nothingMoreIsSaid() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.heldAfter(note = false)
        assertEquals(emptyList(), e.plainCard().notedLines, "nothing noted: the question says nothing more")
    }
}
