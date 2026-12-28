package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.EditorLockRig.alicesPhone
import io.silencelen.andvari.core.app.engine.EditorLockRig.bounded
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * With the vault open, too, a sign-out asks before it deletes what the account's note still has to tell.
 * Here an open editor holds work that isn't saved. The note keeps a mark of that editor, and a sign-out deletes the
 * mark.
 * [TheSignOutSaysTheNotesLinesTest] has what the question says, and the lock screen's.
 */
class TheSignOutAsksOverTheOpenEditorTest {
    /** The plain sign-out asks first over an open editor holding work, and the yes to its check signs out. */
    @Test fun thePlainSignOutAsksFirstOverAnOpenEditorHoldingWork() = bounded {
        val a = alicesPhone().app
        assertFalse(assertNotNull(a.signOutCheck(), "the bed: a sign-out is offered").needsConfirmation, "the bed: nothing else asks")
        val c = assertNotNull(a.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, a.signOut(), "the plain sign-out asks first over the editor's work")
        val check = assertNotNull(a.signOutCheck(), "the question stands")
        assertTrue(check.needsConfirmation, "and asks")
        assertEquals(PlainResult.DONE, a.signOutConfirmed(check), "the yes to it signs out")
    }

    /** A line that comes after the question: the yes given before it is refused, and the new check asks. */
    @Test fun aLineThatComesAfterTheQuestionRefusesItsYes() = bounded {
        val a = alicesPhone().app
        val before = assertNotNull(a.signOutCheck(), "the bed: a sign-out is offered")
        assertFalse(before.needsConfirmation, "the bed: nothing asks yet")
        val c = assertNotNull(a.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, a.signOutConfirmed(before), "a yes given before the editor's work is refused")
        assertNotNull(a.keeper.session, "and the account is still signed in")
        val again = assertNotNull(a.signOutCheck(), "the question is put again")
        assertNotSame(before, again, "as a new check")
        assertTrue(again.needsConfirmation, "which asks")
        assertEquals(PlainResult.DONE, a.signOutConfirmed(again), "the yes to the new check signs out")
    }
}
