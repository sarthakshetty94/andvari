package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The first screen's notice that a sign-out was not confirmed by its server ([FirstRunNotice.SIGN_OUT_NOT_CONFIRMED]) stays
 * through another account's sign-up, lock screen and confirmed sign-out, through a device link that makes a new device
 * entry, and through the first screen's shared Dismiss over another notice. It goes once the server is known to have ended
 * that sign-in: that account's own confirmed sign-out, a sign-in to it again on the same device entry, or a recovery on
 * this device that its server answered. A sign-out that a stop cut part-way is said when the late answer of its logout
 * comes, or by the next start where the app was closed first. A confirmed sign-out leaves nothing at rest. Every case
 * calls only what the tree had before the notice was kept at rest, so it runs there too. The beds are
 * [EditorLineOverTheDeletionNoticeRig]'s.
 */
class TheSignOutNoticeGoesOnlyWithItsOwnEndTest {
    private val rig = EditorLineOverTheDeletionNoticeRig()

    private fun EngineAppApi.first(): EntryScreen.FirstRun = assertIs<EntryScreen.FirstRun>(snapshot.entry, "on ${snapshot.entry}")

    @Test fun anotherAccountsConfirmedSignOutLeavesTheNotice() = runBlocking<Unit> {
        val r = rig.anotherSignedUpAfter()
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, rig.signedOutFrom(r.e.app).notice, "after another account's confirmed sign-out at the same server, the first screen still says the sign-out not confirmed")
    }

    @Test fun thatAccountsOwnConfirmedSignOutTakesTheNoticeAway() = runBlocking<Unit> {
        val r = rig.signedInAgainAfter()
        assertNull(rig.signedOutFrom(r.e.app).notice, "after that account's own confirmed sign-out, the first screen says nothing of a sign-out not confirmed")
        assertNull(rig.nextStartsFirstScreen(r.e).notice, "and neither does the next start")
    }

    @Test fun aSignInAgainThatKeepsTheDeviceIdTakesTheNoticeAway() = runBlocking<Unit> {
        val r = rig.signedInAgainAfter()
        assertNull(rig.forgetThisServer(r.e).notice, "after a sign-in again on the same device entry, the first screen that Forget this server shows says nothing of a sign-out not confirmed")
        assertNull(rig.nextStartsFirstScreen(r.e).notice, "nor does the next start")
    }

    @Test fun aRecoveryTheServerAnsweredTakesTheNoticeAway() = runBlocking<Unit> {
        val d = rig.recoveredAfterAnUnconfirmedSignOut()
        assertNull(d.state.get(EditorLineOverTheDeletionNoticeRig.SIGN_OUT_MARK_AT_REST), "after a recovery on this device that its server answered, nothing of the sign-out not confirmed is kept at rest")
        assertNull(rig.signedOutFrom(d.app).notice, "and after that account's confirmed sign-out, the first screen says nothing of it")
        d.start()
        assertNull(d.app.first().notice, "nor does the next start")
    }

    @Test fun aSignInByADeviceLinkLeavesTheNotice() = runBlocking<Unit> {
        val d = rig.linkedAgainAfterAnUnconfirmedSignOut()
        assertTrue(d.state.get(EditorLineOverTheDeletionNoticeRig.SIGN_OUT_MARK_AT_REST) != null, "after a sign-in by a device link, the sign-out not confirmed is still kept at rest")
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, rig.signedOutFrom(d.app).notice, "and after the linked session's confirmed sign-out, the first screen says it")
    }

    @Test fun afterTheLockedStartAnotherAccountsSignOutLeavesTheNotice() = runBlocking<Unit> {
        val e = rig.nextStartLocked(rig.anotherSignedUpAfter().e)
        e.unlock()
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, rig.signedOutFrom(e.app).notice, "after the start that kept the other account locked, and that account's own sign-out, the first screen says the earlier sign-out not confirmed")
    }

    @Test fun afterTheInvitationsSwitchTheOtherServersSignOutLeavesTheNotice() = runBlocking<Unit> {
        val w = rig.switchWorld()
        w.signedInAtHome()
        w.switchedUnconfirmed()
        w.start()
        w.unlocked()
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, rig.signedOutFrom(w.app).notice, "after the switch, the start that kept the other server's account locked, and that account's own sign-out, the first screen says the switch's sign-out not confirmed")
    }

    @Test fun theSharedDismissOverAnotherNoticePutsNothingInItsPlace() = runBlocking<Unit> {
        val r = rig.anotherSignedUpAfter()
        rig.signedOutByTheServer(r.e)
        val a = r.e.app
        a.entry.dismissNotice(a.first())
        assertNull(a.first().notice, "the shared Dismiss of the server's notice puts nothing in its place")
        a.entry.openOwnServer(a.first())
        a.entry.startOver()
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, a.first().notice, "Start over says the sign-out not confirmed that was owed")
    }

    @Test fun theLateAnswerOfACutSignOutIsSaidOnTheFirstScreenAtOnce() = runBlocking<Unit> {
        val r = rig.cutPartWayWithTheLogoutHeld()
        assertNull(r.e.app.first().notice, "the bed: nothing is said while the logout is out")
        r.logout.release()
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, r.e.app.first().notice, "the late answer of the cut sign-out's logout, no answer, is said at once on the first screen on show")
    }

    @Test fun aCloseWhileTheCutSignOutsLogoutIsOutLeavesItForTheNextStart() = runBlocking<Unit> {
        val r = rig.cutPartWayWithTheLogoutHeld()
        runCatching { r.e.app.close() }
        val kept = r.e.state.get(EditorLineOverTheDeletionNoticeRig.SIGN_OUT_MARK_AT_REST)
        assertTrue(kept?.startsWith(EditorLineOverTheDeletionNoticeRig.UNDER_WAY_AT_REST) == true, "a close while the cut sign-out's logout is out leaves it under way at rest: $kept")
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, rig.nextStartsFirstScreen(r.e).notice, "and the next start says it, since this device never learned what its server made of it")
    }

    @Test fun aConfirmedSignOutLeavesNoMarkAcrossARestart() = runBlocking<Unit> {
        val next = rig.nextStart(rig.signedOutConfirmed().e)
        assertNull(next.first.notice, "after a confirmed sign-out, the next start says nothing of a sign-out not confirmed")
        assertNull(next.e.state.get(EditorLineOverTheDeletionNoticeRig.SIGN_OUT_MARK_AT_REST), "and nothing of it is kept at rest")
    }
}
