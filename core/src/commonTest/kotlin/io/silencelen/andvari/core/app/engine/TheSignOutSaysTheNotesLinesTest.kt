package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.app.engine.EditorLockRig.alicesPhone
import io.silencelen.andvari.core.app.engine.EditorLockRig.bounded
import io.silencelen.andvari.core.app.engine.EditorLockRig.process
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * Every question of a sign-out says what the account's note still has to tell and the sign-out deletes, by kind only, with
 * the vault open or locked: an editor's work that wasn't saved, how a save of the offer ended, and loss lines that aren't
 * reported shown yet. What stays for the account's next sign-in here isn't said.
 */
class TheSignOutSaysTheNotesLinesTest {
    private val notSaved = listOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_GOES)

    private fun check(untold: Set<UnsavedAtLock.UntoldKind>) = SignOutCheck(0, false, "https://andvari.example", "u", untold = untold)

    /** An editor with typing, a lock, then the lock screen's sign-out. */
    @Test fun theLockScreensSignOutAfterALockCutAnEditorSaysTheWorkNotSaved() = bounded {
        val a = alicesPhone().app
        val c = assertNotNull(a.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        a.lock()
        val check = assertNotNull(a.signOutCheck(), "the bed: the lock screen offers a sign-out")
        assertEquals(notSaved, check.notedLines.map { it.key }, "the lock screen's question says the work not saved, then its closing line")
        assertTrue(check.needsConfirmation, "and asks")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, a.signOut(), "the plain sign-out asks first")
        assertEquals(PlainResult.DONE, a.signOutConfirmed(check), "the yes to the check on show signs out")
    }

    /** The same after the app's process ended with the editor open: its mark is read from rest. */
    @Test fun afterARestartTheLockScreensSignOutStillSaysTheWorkNotSaved() = bounded {
        val w = alicesPhone()
        val c = assertNotNull(w.app.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        // The system ends the process with no lock first: the next start is on the lock screen.
        val again = process(w.server, w.device).app
        val check = assertNotNull(again.signOutCheck(), "the bed: the next start offers a sign-out")
        assertEquals(notSaved, check.notedLines.map { it.key }, "the next start's question says the work not saved, then its closing line")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, again.signOut(), "the plain sign-out asks first")
        assertEquals(PlainResult.DONE, again.signOutConfirmed(check), "the yes to the check on show signs out")
    }

    /** How a save of the offer ended, noted at a lock: the line about the new password, in one step. */
    @Test fun anEndOfTheOffersSaveCutByALockSaysTheNewPassword() {
        val note = UnsavedAtLock()
        note.editor(LockCutKind.OFFER_SAVED, "bank")
        assertEquals(setOf(UnsavedAtLock.UntoldKind.PASSWORD_MADE), note.untoldAtSignOut(), "the sign-out takes the offer's end, so it is counted")
        val asked = check(note.untoldAtSignOut())
        assertEquals(listOf(CopyKey.UNTOLD_NEW_PASSWORD, CopyKey.UNTOLD_GOES), asked.notedLines.map { it.key }, "the question says the new password's line, then its closing line")
        assertTrue(asked.needsConfirmation, "and asks")
        assertFalse(asked.losesMoreThanCaughtLogins, "in one step: its yes is enough")
    }

    /** The note's mark of a loss line that a lock gave back: the messages line. With no mark, the question says nothing. */
    @Test fun aLossLineThatALockGaveBackSaysTheMessagesLine() {
        val note = UnsavedAtLock()
        assertEquals(emptyList(), check(note.untoldAtSignOut()).notedLines, "the opposite: with no mark, nothing more is said")
        note.markUnshown(1)
        assertEquals(listOf(CopyKey.UNTOLD_MESSAGES, CopyKey.UNTOLD_GOES), check(note.untoldAtSignOut()).notedLines.map { it.key }, "the mark goes with the sign-out, so the question says the messages line")
    }

    /** With the vault open, loss lines count until they are reported shown. */
    @Test fun theOpenVaultsLossLinesCountUntilTheyAreReportedShown() {
        val note = UnsavedAtLock()
        note.markUnshown(2)
        assertEquals(setOf(UnsavedAtLock.UntoldKind.MESSAGES), note.untoldAtSignOut(), "lines not reported shown yet are counted")
        note.markUnshown(0)
        assertEquals(emptySet(), note.untoldAtSignOut(), "after their report, nothing more is said")
    }

    /** A note at a former address of the account, whose copy there the sign-out drops too. */
    @Test fun aNoteAtAFormerAddressIsSaid() = bounded {
        val a = alicesPhone().app
        val s = assertNotNull(a.keeper.session, "the bed: signed in")
        val c = assertNotNull(a.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        val moved = "https://moved.andvari.example"
        assertEquals(emptySet(), a.untoldAtSignOut(moved, s.userId, emptyList()), "the bed: nothing is noted at the new address")
        assertEquals(setOf(UnsavedAtLock.UntoldKind.NOT_SAVED), a.untoldAtSignOut(moved, s.userId, listOf(s.origin)), "the note at the former address is said")
    }

    /** The opposite: a save that a lock stopped stays in the note. The question says nothing, and the next opening tells it. */
    @Test fun aSaveThatALockStoppedStaysSoTheQuestionSaysNothingOfIt() {
        val note = UnsavedAtLock()
        note.editor(LockCutKind.SAVE, "bank")
        val asked = check(note.untoldAtSignOut())
        assertEquals(emptyList(), asked.notedLines, "the save stays in the note, so the question has no line for it")
        assertFalse(asked.needsConfirmation, "and asks nothing")
        note.dropEditors()
        note.dropNotices()
        assertTrue(UnsavedAtLock.UntoldKind.NOT_SAVED in note.untoldKinds(), "after what a sign-out drops, the next opening still has it to tell")
    }

    /** A line that comes after the question: the yes is refused, and the new check says it. */
    @Test fun aLineThatComesAfterTheQuestionIsSaidByTheNewCheck() = bounded {
        val a = alicesPhone().app
        val before = assertNotNull(a.signOutCheck(), "the bed: a sign-out is offered")
        assertEquals(emptyList(), before.notedLines, "the bed: nothing is noted yet")
        val c = assertNotNull(a.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, a.signOutConfirmed(before), "a yes given before the editor's work is refused")
        val again = assertNotNull(a.signOutCheck(), "the question is put again")
        assertNotSame(before, again, "as a new check")
        assertEquals(notSaved, again.notedLines.map { it.key }, "which says the work not saved, then its closing line")
        assertEquals(PlainResult.DONE, a.signOutConfirmed(again), "the yes to the new check signs out")
    }
}
