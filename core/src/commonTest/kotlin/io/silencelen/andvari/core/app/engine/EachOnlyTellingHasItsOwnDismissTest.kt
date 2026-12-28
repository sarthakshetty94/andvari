package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * On the first screen, the deletion's notice, the editor's line and the notice of a sign-out its server did not confirm
 * each have a Dismiss of their own, which takes that line and nothing else. What keeps each of them at rest lets it go
 * too, so no later start says it again. The bed is [EditorLineOverTheDeletionNoticeRig].
 */
class EachOnlyTellingHasItsOwnDismissTest {
    private val rig = EditorLineOverTheDeletionNoticeRig()

    private fun EditorLineOverTheDeletionNoticeRig.Bed.after(): EntryScreen.FirstRun =
        assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "on ${e.app.snapshot.entry}")

    @Test fun theDeletionNoticesOwnDismissTakesItAndItsRecordOnly() = runBlocking<Unit> {
        val b = rig.bed()
        b.e.app.entry.dismissAccountDeletedNotice(b.first)
        assertNull(b.after().accountDeleted, "its own Dismiss takes the deletion's notice")
        assertEquals(EditorLineOverTheDeletionNoticeRig.EDITOR_LINE, b.after().editorNotKeptAtForget, "and leaves the editor's line")
        assertNull(b.e.state.get(EngineAccountSettings.DELETION_KEY), "and the record of deletions begun owes the notice no more")
        assertNull(rig.nextStartsFirstScreen(b.e).accountDeleted, "so the next start says nothing of the deletion")
    }

    @Test fun theEditorsOwnDismissTakesItsLineOnly() = runBlocking<Unit> {
        val b = rig.bed()
        b.e.app.entry.dismissEditorNotKept(b.first)
        assertNull(b.after().editorNotKeptAtForget, "its own Dismiss takes the editor's line")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, b.after().accountDeleted?.lateLine?.key, "and leaves the deletion's notice, with its late login")
        assertNotNull(b.e.state.get(EngineAccountSettings.DELETION_KEY), "and the record of deletions begun still owes it")
    }

    @Test fun theSignOutsOwnDismissTakesItsNoticeOnly() = runBlocking<Unit> {
        val b = rig.signOutNotConfirmedOverTheNotice()
        b.e.app.entry.dismissSignOutNotConfirmed(b.first)
        assertNull(b.after().notice, "its own Dismiss takes the sign-out's notice")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, b.after().accountDeleted?.lateLine?.key, "and leaves the deletion's notice, with its late login")
        assertNotNull(b.e.state.get(EngineAccountSettings.DELETION_KEY), "and the record of deletions begun still owes it")
    }

    @Test fun theSignOutsOwnDismissAtTheNextStartLetsItGoForGood() = runBlocking<Unit> {
        val next = rig.nextStart(rig.signOutNotConfirmedOverTheNotice().e)
        next.e.app.entry.dismissSignOutNotConfirmed(next.first)
        assertNull(next.after().notice, "its own Dismiss at the next start takes the sign-out's notice")
        assertNull(rig.nextStartsFirstScreen(next.e).notice, "so the start after it says nothing of the sign-out")
    }
}
