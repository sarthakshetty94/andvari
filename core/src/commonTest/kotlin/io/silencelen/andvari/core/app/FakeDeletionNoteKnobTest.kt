package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * The stand-in's Delete account reads what the notes the deletion takes still have to tell
 * ([io.silencelen.andvari.core.app.fake.FakeScript.untoldAtDeletion]) again at the yes, as the engine does: a yes given to
 * the question read before the note changed deletes nothing and is STALE, the question put again says the note's lines,
 * and a yes to that question deletes the account.
 */
class FakeDeletionNoteKnobTest {
    @Test fun aYesGivenBeforeTheNoteChangedDeletesNothingAndTheQuestionPutAgainSaysIt() {
        val app = FakeScenes.at(FakeScene.DELETION)
        val server = assertNotNull(app.session, "rig: signed in").server
        val screen = assertNotNull(app.account.deletion, "rig: Delete account is open")
        assertTrue(assertNotNull(screen.plan, "rig: the plan is there").canProceed, "rig: nothing blocks the deletion")
        assertEquals(emptyList(), screen.notedLines, "rig: nothing noted")
        // A note that a change was not saved, set after the question was read; nothing publishes it.
        app.script.untoldAtDeletion = setOf(CopyKey.UNTOLD_NOT_SAVED)
        assertEquals(DeletionResult.STALE, await { app.settings.deleteAccount(screen, ADA, PW, null) }, "a yes given before the note changed deletes nothing")
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the account is still signed in here")
        assertTrue(ADA in server.accounts, "and still at its server")
        val again = assertNotNull(app.account.deletion, "the question is put again")
        assertNotSame(screen, again, "a changed note is a new question")
        assertEquals(listOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_GOES), again.notedLines.map { it.key }, "it says the note's line, then the closing line")
        assertEquals(DeletionResult.DONE, await { app.settings.deleteAccount(again, ADA, PW, null) }, "the yes to that question is taken")
        assertEquals(AppPhase.ENTRY, app.snapshot.phase, "the first screen comes up")
        assertFalse(ADA in server.accounts, "the account is gone from its server")
    }
}
