package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The first screen's shared Dismiss ([io.silencelen.andvari.core.app.EntryApi.dismissNotice]) leaves the lines that can
 * be the only word on what they say: an editor's work that Forget this server didn't keep, the deletion's notice (here
 * with a login that came in late) and the notice of a sign-out its server did not confirm. The next start still says the
 * deletion's notice. The shared Dismiss takes the other lines. The bed is [EditorLineOverTheDeletionNoticeRig].
 */
class TheSharedDismissKeepsTheOnlyTellingsTest {
    private val rig = EditorLineOverTheDeletionNoticeRig()

    private fun EditorLineOverTheDeletionNoticeRig.Bed.after(): EntryScreen.FirstRun =
        assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "on ${e.app.snapshot.entry}")

    @Test fun theSharedDismissLeavesTheDeletionNoticeWithItsLateLogin() = runBlocking<Unit> {
        val b = rig.bed()
        b.e.app.entry.dismissNotice(b.first)
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, b.after().accountDeleted?.lateLine?.key, "the Dismiss of the other lines leaves the deletion's notice, with its late login")
    }

    @Test fun theSharedDismissLeavesTheEditorsLine() = runBlocking<Unit> {
        val b = rig.bed()
        b.e.app.entry.dismissNotice(b.first)
        assertEquals(EditorLineOverTheDeletionNoticeRig.EDITOR_LINE, b.after().editorNotKeptAtForget, "the Dismiss of the other lines leaves the editor's line")
    }

    @Test fun theNextStartStillSaysTheDeletionNoticeAfterTheSharedDismiss() = runBlocking<Unit> {
        val b = rig.bed()
        b.e.app.entry.dismissNotice(b.first)
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, rig.nextStartsFirstScreen(b.e).accountDeleted?.lateLine?.key, "the next start still says the deletion's notice, with its late login")
    }

    @Test fun withOnlyTheLinesThatHaveTheirOwnDismissTheSharedOneChangesNothing() = runBlocking<Unit> {
        val b = rig.bed()
        b.e.app.entry.dismissNotice(b.first)
        assertTrue(b.e.app.snapshot.entry === b.first, "with only the lines that have a Dismiss of their own, the shared Dismiss changes nothing")
    }

    @Test fun theSharedDismissLeavesTheSignOutsNotice() = runBlocking<Unit> {
        val b = rig.signOutNotConfirmedOverTheNotice()
        b.e.app.entry.dismissNotice(b.first)
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, b.after().notice, "the shared Dismiss leaves the sign-out's notice")
    }

    @Test fun withTheSignOutsNoticeBesideTheDeletionsTheSharedDismissChangesNothing() = runBlocking<Unit> {
        val b = rig.signOutNotConfirmedOverTheNotice()
        b.e.app.entry.dismissNotice(b.first)
        assertTrue(b.e.app.snapshot.entry === b.first, "with only the sign-out's notice and the deletion's notice, the shared Dismiss changes nothing")
    }
}
