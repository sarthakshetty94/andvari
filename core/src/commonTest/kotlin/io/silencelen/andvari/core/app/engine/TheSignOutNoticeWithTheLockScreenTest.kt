package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The notice that a sign-out was not confirmed by its server, said with the lock screen
 * ([io.silencelen.andvari.core.app.LockedScreen.signOutNotConfirmed]) and closed there
 * ([io.silencelen.andvari.core.app.AppApi.dismissSignOutNotConfirmedAtLock]), and the first screen's own Close
 * ([io.silencelen.andvari.core.app.EntryApi.dismissSignOutNotConfirmed]) of a notice that stands for more than one
 * account. A start that keeps another account says it with its lock screen; so does the lock screen after the late answer
 * of a cut sign-out's logout. A sign-in again on the same device entry, or a recovery that its server answered, takes it
 * off; a device link leaves it. A Close takes exactly what its notice was drawn for: a sign-out not confirmed after the
 * draw outlives it, and a deletion's notice beside it stays. These cases read what the tree before the notice was kept
 * at rest does not have. The beds are [EditorLineOverTheDeletionNoticeRig]'s, but for the sign-up that a late answer
 * comes under, split here at the screen that makes the account.
 */
class TheSignOutNoticeWithTheLockScreenTest {
    private val rig = EditorLineOverTheDeletionNoticeRig()

    private fun EngineAppApi.first(): EntryScreen.FirstRun = assertIs<EntryScreen.FirstRun>(snapshot.entry, "on ${snapshot.entry}")

    private fun EngineAppApi.locked(): LockedScreen = assertNotNull(snapshot.locked, "at ${snapshot.phase}")

    @Test fun theLockedStartAfterAnotherAccountsSignUpSaysTheNotice() = runBlocking<Unit> {
        val e = rig.nextStartLocked(rig.anotherSignedUpAfter().e)
        assertTrue(e.app.locked().signOutNotConfirmed, "the start that keeps the other account locked says the sign-out not confirmed before its sign-up, with the lock screen")
    }

    @Test fun theLockedStartAfterTheInvitationsSwitchSaysTheNotice() = runBlocking<Unit> {
        val w = rig.switchWorld()
        w.signedInAtHome()
        w.switchedUnconfirmed()
        w.start()
        assertTrue(w.app.locked().signOutNotConfirmed, "the start after the invitation's switch says the switch's sign-out not confirmed, with the lock screen")
    }

    @Test fun theLateAnswerUnderAJourneyThatOpensAVaultIsSaidByTheLockScreen() = runBlocking<Unit> {
        val r = rig.cutPartWayWithTheLogoutHeld()
        anotherSignUpBegun(r.e)
        assertTrue(r.logout.held, "the bed: the start's logout is still out while the sign-up is on show")
        r.logout.release()
        anotherSignUpFinished(r.e)
        r.e.app.lock()
        assertTrue(r.e.app.locked().signOutNotConfirmed, "the late answer that came under another account's sign-up, which then opened its vault, is said by the next lock screen")
        assertTrue(rig.nextStartLocked(r.e).app.locked().signOutNotConfirmed, "and by the next start's lock screen")
    }

    @Test fun theLockScreensCloseTakesTheNoticeAndLeavesTheDeletionsBesideIt() = runBlocking<Unit> {
        val e = rig.bothNoticesOwedLocked()
        val locked = e.app.locked()
        assertTrue(locked.signOutNotConfirmed, "the bed: the lock screen says the sign-out not confirmed")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, locked.accountDeleted?.lateLine?.key, "the bed: and beside it the deletion's notice, with its late login")
        e.app.dismissSignOutNotConfirmedAtLock(locked)
        assertFalse(e.app.locked().signOutNotConfirmed, "its Close takes the sign-out's notice off the lock screen")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, e.app.locked().accountDeleted?.lateLine?.key, "and leaves the deletion's notice beside it")
        e.unlock()
        e.app.lock()
        assertFalse(e.app.locked().signOutNotConfirmed, "after an unlock and a lock no lock screen says it again: the marks it stood for went with it")
        val next = rig.nextStartLocked(e).app.locked()
        assertFalse(next.signOutNotConfirmed, "nor does the next start's lock screen")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, next.accountDeleted?.lateLine?.key, "which still says the deletion's notice, never closed")
    }

    @Test fun aSignInAgainThatKeepsTheDeviceIdTakesTheNoticeOffTheLockScreen() = runBlocking<Unit> {
        val r = rig.signedInAgainAfter()
        r.e.app.lock()
        assertFalse(r.e.app.locked().signOutNotConfirmed, "after a sign-in again on the same device entry, its lock screen says nothing of the sign-out not confirmed")
        assertFalse(rig.nextStartLocked(r.e).app.locked().signOutNotConfirmed, "nor does the next start's lock screen")
    }

    @Test fun aRecoveryTheServerAnsweredTakesTheNoticeOffTheLockScreen() = runBlocking<Unit> {
        val d = rig.recoveredAfterAnUnconfirmedSignOut()
        d.app.lock()
        assertFalse(d.app.locked().signOutNotConfirmed, "after a recovery on this device that its server answered, the lock screen says nothing of the sign-out not confirmed")
        d.start()
        assertFalse(d.app.locked().signOutNotConfirmed, "nor does the next start's lock screen")
    }

    @Test fun aSignInByADeviceLinkLeavesTheNoticeOnTheLockScreen() = runBlocking<Unit> {
        val d = rig.linkedAgainAfterAnUnconfirmedSignOut()
        d.app.lock()
        assertTrue(d.app.locked().signOutNotConfirmed, "after a sign-in by a device link, a new device entry, the lock screen still says the sign-out not confirmed")
        d.start()
        assertTrue(d.app.locked().signOutNotConfirmed, "and so does the next start's lock screen")
    }

    @Test fun twoAccountsShareOneNoticeAndItsCloseTakesBothMarks() = runBlocking<Unit> {
        val r = rig.anotherSignedUpAfter()
        r.logout.unanswered = true
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, rig.signedOutFrom(r.e.app).notice, "two accounts' sign-outs not confirmed are said by one notice")
        r.e.app.entry.dismissSignOutNotConfirmed(r.e.app.first())
        assertNull(r.e.app.first().notice, "its own Close takes it")
        assertNull(rig.nextStartsFirstScreen(r.e).notice, "and the next start says nothing: the Close took both accounts' marks")
    }

    @Test fun aSignOutNotConfirmedAfterTheFirstScreensDrawOutlivesItsClose() = runBlocking<Unit> {
        val r = rig.anotherCutPartWayWithTheLogoutHeld()
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, r.e.app.first().notice, "the bed: the start's first screen says the first account's sign-out not confirmed")
        r.logout.release()
        r.e.app.entry.dismissSignOutNotConfirmed(r.e.app.first())
        assertNull(r.e.app.first().notice, "its own Close puts nothing in its place")
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, rig.nextStartsFirstScreen(r.e).notice, "the next start says the sign-out not confirmed after the notice was drawn")
    }

    @Test fun theMarkAtRestThatTheOtherClassReadsIsTheEngines() {
        assertEquals(EngineAppApi.SIGN_OUT_MARK_KEY, EditorLineOverTheDeletionNoticeRig.SIGN_OUT_MARK_AT_REST, "the key the other class reads at rest is the engine's own")
        assertEquals(EngineAppApi.SIGN_OUT_UNDER_WAY + "|", EditorLineOverTheDeletionNoticeRig.UNDER_WAY_AT_REST, "and an entry under way begins as the engine writes it")
    }

    /**
     * From the first screen of [e]: a sign-up of another account at the same server under
     * [EditorLineOverTheDeletionNoticeRig.OTHER], as [EditorLineOverTheDeletionNoticeRig.signUpAnother] makes it, up to the
     * screen that makes the account. Nothing of it is kept yet: no session, and no vault.
     */
    private suspend fun anotherSignUpBegun(e: Env) {
        val a = e.app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"), "the bed: the server's address")
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it), "the bed: the server is trusted again") }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()), "the bed: a sign-up begins there")
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), EditorLineOverTheDeletionNoticeRig.OTHER, true), "the bed: the other address")
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"), "the bed: the code")
    }

    /** The sign-up that [anotherSignUpBegun] began in [e], finished: the account made, its kit confirmed, its vault open, its copy kept at rest. */
    private suspend fun anotherSignUpFinished(e: Env) {
        val a = e.app
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Bo", STRONG, true)), "the bed: the other account is made")
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit), "the bed: the kit's document")
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }), "the bed: the kit is confirmed")
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the bed: the other account's vault is open")
        a.lock()
        e.unlock()
        assertTrue(assertNotNull(a.vault, "the bed: the vault").keptAtRest, "the bed: the other account's copy is kept at rest")
    }
}
