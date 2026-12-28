package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The notice of a deletion with a login that came in late is kept at rest until its own Close: on the first screen
 * ([io.silencelen.andvari.core.app.EntryApi.dismissAccountDeletedNotice]) or with the lock screen
 * ([io.silencelen.andvari.core.app.AppApi.dismissAccountDeleted]). After that Close the next start doesn't say it. After
 * Start over, a sign-up from that screen, a sign-out or Forget this server in place of the Close, the next start still
 * says it. Where the record owes another deletion's notice too, the Close leaves that one for a later screen or start. The
 * beds are [EditorLineOverTheDeletionNoticeRig]'s.
 */
class TheDeletionNoticeGoesOnlyByItsOwnCloseTest {
    private val rig = EditorLineOverTheDeletionNoticeRig()

    private fun EditorLineOverTheDeletionNoticeRig.Bed.after(): EntryScreen.FirstRun =
        assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "on ${e.app.snapshot.entry}")

    @Test fun itsOwnCloseOnTheFirstScreenLetsItGoForGood() = runBlocking<Unit> {
        val b = rig.deletionNoticeAlone()
        b.e.app.entry.dismissAccountDeletedNotice(b.first)
        assertNull(rig.nextStartsFirstScreen(b.e).accountDeleted, "after its own Close on the first screen, the restart says nothing of the deletion")
    }

    @Test fun itsOwnCloseAtTheRestartsFirstScreenLetsItGoForGood() = runBlocking<Unit> {
        val next = rig.nextStart(rig.deletionNoticeAlone().e)
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, next.first.accountDeleted?.lateLine?.key, "the bed: the restart says the notice the record owes")
        next.e.app.entry.dismissAccountDeletedNotice(next.first)
        assertNull(rig.nextStartsFirstScreen(next.e).accountDeleted, "after its own Close at the restart, the start after it says nothing of the deletion")
    }

    @Test fun itsOwnCloseOnTheRestartsLockScreenLetsItGoForGood() = runBlocking<Unit> {
        val e = rig.signedUpInPlaceOfTheClose()
        val locked = assertNotNull(e.app.snapshot.locked, "the bed: at the lock screen")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, locked.accountDeleted?.lateLine?.key, "the bed: the lock screen says the notice the record owes")
        e.app.dismissAccountDeleted(locked)
        assertNull(rig.nextStartLocked(e).app.snapshot.locked?.accountDeleted, "after its own Close on the lock screen, the next start's lock screen says nothing of the deletion")
    }

    @Test fun startOverInPlaceOfTheCloseLeavesItForTheRestart() = runBlocking<Unit> {
        val b = rig.deletionNoticeAlone()
        b.e.app.entry.openOwnServer(b.first)
        b.e.app.entry.startOver()
        assertIs<EntryScreen.FirstRun>(b.e.app.snapshot.entry, "the bed: Start over goes back to the first screen")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, rig.nextStartsFirstScreen(b.e).accountDeleted?.lateLine?.key, "after Start over in place of its Close, the restart still says the notice")
    }

    @Test fun aSignUpInPlaceOfTheCloseLeavesItForTheRestartsLockScreen() = runBlocking<Unit> {
        val e = rig.signedUpInPlaceOfTheClose()
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, e.app.snapshot.locked?.accountDeleted?.lateLine?.key, "after a sign-up from the first screen in place of its Close, the restart's lock screen still says the notice")
    }

    @Test fun aSignOutInPlaceOfTheCloseLeavesItForTheRestart() = runBlocking<Unit> {
        val b = rig.signOutNotConfirmedOverTheNotice()
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, rig.nextStartsFirstScreen(b.e).accountDeleted?.lateLine?.key, "after a sign-out in place of its Close, the restart still says the notice")
    }

    @Test fun aForgetInPlaceOfTheCloseLeavesItForTheRestart() = runBlocking<Unit> {
        val b = rig.bed()
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, rig.nextStartsFirstScreen(b.e).accountDeleted?.lateLine?.key, "after Forget this server in place of its Close, the restart still says the notice")
    }

    @Test fun theCloseOfOneOfTwoNoticesOwedOnTheFirstScreenLeavesTheOtherForLater() = runBlocking<Unit> {
        val next = rig.nextStart(rig.twoNoticesOwed().e)
        assertEquals(EMAIL, next.first.accountDeleted?.email, "the bed: the restart says the older notice owed")
        next.e.app.entry.dismissAccountDeletedNotice(next.first)
        assertNull(next.after().accountDeleted, "right after its Close, the first screen says no other deletion's notice")
        assertEquals(EditorLineOverTheDeletionNoticeRig.OTHER, rig.nextStartsFirstScreen(next.e).accountDeleted?.email, "the next start says the other notice owed")
    }

    @Test fun theCloseOfOneOfTwoNoticesOwedOnTheLockScreenLeavesTheOtherForLater() = runBlocking<Unit> {
        val e = rig.twoNoticesOwedLocked()
        val locked = assertNotNull(e.app.snapshot.locked, "the bed: at the lock screen")
        assertEquals(EMAIL, locked.accountDeleted?.email, "the bed: the lock screen says the older notice owed")
        e.app.dismissAccountDeleted(locked)
        assertNull(e.app.snapshot.locked?.accountDeleted, "right after its Close, the lock screen says no other deletion's notice")
        assertEquals(EditorLineOverTheDeletionNoticeRig.OTHER, rig.nextStartLocked(e).app.snapshot.locked?.accountDeleted?.email, "the next start says the other notice owed")
    }
}
