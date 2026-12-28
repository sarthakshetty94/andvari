package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.StrictRecordStore
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.MOVED
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.THERE
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.bed
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.deletionScreen
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.former
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.note
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.noteAt
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.noteName
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.onShow
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.pinnedThere
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.readyForDeletion
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.items.ItemCacheNames
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every road that forgets or deletes an account's notes of what a lock cut short, where a note of an account whose vault
 * is not open comes to lie at rest after the question was read: the yes given to that question deletes nothing, and the
 * question put again asks. "Forget this server" reads the kept account's notes at a former address of its server too,
 * which the session's end takes. Its question asks there before any note as well: the account is held at that address,
 * and this device can't count the vaults kept under Recently removed there without opening a copy at rest. A note that
 * is there and cannot be read makes the question ask too, shown where nothing else asks: the note of an account that
 * signed out of the server before. The deletion and the forgetting of the account after a deletion whose outcome is not
 * known read that former address; the forgetting at a moved server's new address reads the note of the account held
 * there. The lines: [ForgettingRoadsSayTheNoteLinesTest].
 */
class ForgettingRoadsAYesBeforeTheNoteChangedTest {
    private val crypto = ForgettingRoadsNoteRig.crypto

    /** An account that signed out of the session's server before, and whose note its sign-out kept. */
    private val signedOut = "0e0e0e0e-0000-4000-8000-000000000005"

    /**
     * The name of the note of [userId] at [origin] stands as a sign-out that kept the note leaves it, in a later process:
     * among the notes that outlast an end of their account ([EngineUnsavedKept.namesAt]), which "Forget this server" at
     * [origin] reads and takes, with no holder of the note in memory.
     */
    private fun RestoredStopRig.Env.signedOutNoteNamed(origin: String, userId: String) {
        val kept = EngineUnsavedKept(state, crypto)
        val name = ItemCacheNames.keptPrefix(crypto, origin, userId)
        // As the sign-out notes it. Whether a line still holds anything is asked of the other lines only, and none is there.
        kept.note(origin, name) { true }
        assertEquals(listOf(name), kept.namesAt(origin), "rig: the note is named at the server")
    }

    @Test fun forgetThisServerAsksOfANoteAtAFormerAddressThatItsEndTakes() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (_, u) = e.account()
        e.app.noteHeld(former, u)
        val before = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance, "rig: the server's card is on show")), "rig: the question stands")
        // The question asks before the note too, of this alone: the vaults kept under Recently removed at the former address,
        // which this device can't count while the account is held there (no copy at rest is opened to count them).
        assertFalse(before.restoredStop, "rig: no copy there is stopped")
        assertEquals(0, before.unsentChanges, "rig: no change waits")
        assertNull(before.heldCopies, "rig: the vaults kept under Recently removed at the former address can't be counted")
        assertEquals(0, before.caughtLogins, "rig: no caught login waits")
        assertEquals(0, before.queuedPasskeys, "rig: no passkey waits")
        // A note under the former address, at rest after the question was read and before the yes reached the engine.
        e.noteAt(former, u)
        assertEquals(PlainResult.STALE, e.app.instance.forgetServerConfirmed(before), "a yes given before the note was there deletes nothing")
        assertNotNull(e.note(former, u), "the note is still there")
        assertNotNull(e.app.keeper.session, "the server is not forgotten")
        val again = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertNotSame(before, again, "the question is put again")
        assertTrue(again.needsConfirmation, "and it asks")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)), "never without a yes to a question that said it")
        assertNotNull(e.note(former, u), "nothing deleted unsaid")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(again), "the yes to the question that said it forgets the server")
        assertNull(e.note(former, u), "and its end takes the note at the former address, as the question said")
    }

    @Test fun forgetThisServerAsksOfASignedOutAccountsNoteThatCannotBeRead() = runBlocking<Unit> {
        val storage = ForgettingRoadsNoteRig.Storage()
        val e = ForgettingRoadsNoteRig.envOver(storage)
        e.copyAtRest()
        val before = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance, "rig: the server's card is on show")), "rig: the question stands")
        assertFalse(before.needsConfirmation, "rig: nothing else to ask about")
        // The note of an account that signed out of this server before is there, but it can't be read: its sign-out kept the
        // note's name where "Forget this server" finds it, and nothing of the note is held in this process's memory.
        val at = assertNotNull(e.app.snapshot.instance).label.origin
        e.signedOutNoteNamed(at, signedOut)
        storage.broken = noteName(at, signedOut)
        val record = storage.record(noteName(at, signedOut))
        assertNull(record.read(), "rig: the plain read answers null")
        assertFailsWith<IllegalStateException>("rig: the strict read fails") { (record as StrictRecordStore).readOrThrow() }
        val again = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertTrue(again.needsConfirmation, "a note that is there and can't be read is never nothing: the question asks")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)), "never without a yes to a question that said it")
        assertNotNull(e.app.keeper.session, "the server is not forgotten")
    }

    @Test fun theDeletionsConfirmGivenBeforeTheNoteWasThereIsStale() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).readyForDeletion()
        val (_, u) = e.account()
        e.app.noteHeld(former, u)
        val screen = e.deletionScreen()
        // A note under the former address, at rest after the screen was shown and before its confirm reached the engine.
        e.noteAt(former, u)
        assertEquals(DeletionResult.STALE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "a confirm given before the note was there deletes nothing")
        assertNotNull(e.note(former, u), "the note is still there")
        assertNotNull(e.app.keeper.session, "the account is not deleted")
        val again = e.deletionScreen()
        assertNotSame(screen, again, "the screen is put again")
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(again, EMAIL, STRONG, null), "the confirm of the screen that said it deletes the account")
    }

    @Test fun theForgettingAfterAnUnknownDeletionGivenBeforeTheNoteWasThereIsStale() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        e.app.noteHeld(former, u)
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(o, u, true)
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        // A note under the former address, at rest after the question was read and before the yes reached the engine.
        e.noteAt(former, u)
        assertEquals(PlainResult.STALE, e.app.forgetAfterUnknownDeletion(check), "a yes given before the note was there deletes nothing")
        assertNotNull(e.note(former, u), "the note is still there")
        assertNotNull(e.app.keeper.session, "the account is not forgotten")
        val again = assertNotNull(e.app.forgetAfterUnknownDeletionCheck())
        assertNotSame(check, again, "the question is put again")
        assertEquals(PlainResult.DONE, e.app.forgetAfterUnknownDeletion(again), "the yes to the question that said it forgets the account")
    }

    @Test fun forgetAtTheNewAddressGivenBeforeTheNoteWasThereIsStaleAndTheQuestionAsks() = runBlocking<Unit> {
        val b = bed()
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.pinnedThere()), "rig: the question at the new address stands")
        // A note of the account held there, at rest after the question was read and before the yes reached the engine.
        b.e.noteAt(MOVED, THERE)
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerAtNewAddressConfirmed(check), "a yes given before the note was there deletes nothing")
        assertNotNull(b.e.note(MOVED, THERE), "the note is still there")
        assertNotNull(b.store.get(MOVED), "the server there is not forgotten")
        val again = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.onShow()))
        assertNotSame(check, again, "the question is put again")
        assertTrue(again.needsConfirmation, "and it asks")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, b.e.app.instance.forgetServerAtNewAddress(b.onShow()), "never without a yes to a question that said it")
        assertNotNull(b.e.note(MOVED, THERE), "nothing deleted unsaid")
        assertEquals(PlainResult.DONE, b.e.app.instance.forgetServerAtNewAddressConfirmed(again), "the yes to the question that said it forgets the server there")
        assertNull(b.e.note(MOVED, THERE), "and takes the note, as the question said")
    }
}
