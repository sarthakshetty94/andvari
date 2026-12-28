package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * Lines that can each be the only word on what they say outlive the process: a stop before the person read one leaves
 * it for the next start to say, until its own Dismiss. Here the line that Forget this server didn't keep an open editor's
 * work, and the notice of a sign-out its server did not confirm: the sign-out's own, and one that a stop cut part-way and
 * the next start finished. The beds are [EditorLineOverTheDeletionNoticeRig]'s.
 */
class TheOnlyTellingsOutliveAStopTest {
    private val rig = EditorLineOverTheDeletionNoticeRig()

    @Test fun theNextStartSaysTheEditorsLineAfterAStopRightAfterTheForget() = runBlocking<Unit> {
        val b = rig.editorLineAlone()
        assertEquals(EditorLineOverTheDeletionNoticeRig.EDITOR_LINE, rig.nextStartsFirstScreen(b.e).editorNotKeptAtForget, "the next start still says the editor's line")
    }

    @Test fun theEditorsLinesOwnDismissAtTheNextStartLetsItGoForGood() = runBlocking<Unit> {
        val b = rig.editorLineAlone()
        val next = rig.nextStart(b.e)
        assertEquals(EditorLineOverTheDeletionNoticeRig.EDITOR_LINE, next.first.editorNotKeptAtForget, "the next start says the editor's line, to be dismissed there")
        next.e.app.entry.dismissEditorNotKept(next.first)
        assertNull(assertIs<EntryScreen.FirstRun>(next.e.app.snapshot.entry, "on ${next.e.app.snapshot.entry}").editorNotKeptAtForget, "its own Dismiss takes it")
        assertNull(rig.nextStartsFirstScreen(next.e).editorNotKeptAtForget, "so the start after it says nothing of it")
    }

    @Test fun theNextStartSaysTheSignOutsNoticeAfterAStopRightAfterTheSignOut() = runBlocking<Unit> {
        val b = rig.signOutNotConfirmedOverTheNotice()
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, rig.nextStartsFirstScreen(b.e).notice, "the next start still says the sign-out's notice")
    }

    @Test fun aSignOutAStopCutPartWayIsSaidOnceTheStartFinishesItUnconfirmed() = runBlocking<Unit> {
        val b = rig.signOutCutPartWay()
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, b.first.notice, "the start that finished the sign-out a stop cut says its server did not confirm it")
    }

    @Test fun theSignOutsNoticeStaysThroughTheSharedDismissAndTheStartAfter() = runBlocking<Unit> {
        val b = rig.signOutNotConfirmedOverTheNotice()
        val next = rig.nextStart(b.e)
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, next.first.notice, "the next start says the sign-out's notice")
        next.e.app.entry.dismissNotice(next.first)
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, rig.nextStartsFirstScreen(next.e).notice, "the shared Dismiss there leaves it, so the start after still says it")
    }
}
