package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A sign-out's logout is still out when what this device keeps of its account at that server goes. The start finishes a
 * sign-out that a stop cut, and its logout waits. Then the server is forgotten here, or the account is recovered here
 * by a commit that its server took after the person left the recovery. When the logout ends after that, it writes no
 * account and no device entry back at rest. After the forgetting, the entry stays owed and names nobody if the server
 * never confirmed the sign-out, and it goes if the server did. After the recovery, nothing is written.
 * The forgetting here is the removal of the server's records itself (EngineInstance.forgetOrigin), called as Forget this
 * server calls it, as the forgetting at a new address does, and as a deletion that forgets its server does.
 * The recovery is one whose answer this device never opens: a recovery whose answer it opens keeps that answer's session
 * only once the logout has ended, so the logout's end is written first. No deletion is bedded: a deletion needs a session
 * open here, and no account keeps one while that logout is out.
 * The beds are [SignOutMarkRoadsRig]'s.
 */
class ALateSignOutAnswerWritesNoNameBackTest {
    private val rig = SignOutMarkRoadsRig()

    @Test fun afterAForgetALogoutNeverConfirmedStaysOwedAndNamesNobody() = runBlocking<Unit> {
        val (r, s) = rig.cutPartWayWithTheLogoutHeld()
        r.e.app.instancePart.forgetOrigin(s.origin)
        r.logout.release()
        val kept = r.e.state.get(SignOutMarkRoadsRig.MARK)
        assertFalse(kept?.contains(s.userId) == true, "after the forgetting, the logout's late end writes no account back at rest: $kept")
        assertFalse(kept?.contains(s.deviceId) == true, "nor a device entry: $kept")
        assertEquals("unconfirmed|||", kept, "the sign-out that its server never confirmed stays owed, and its entry names nobody")
    }

    @Test fun afterAForgetALogoutConfirmedLateTakesItsEntryAway() = runBlocking<Unit> {
        val (r, s) = rig.cutPartWayWithTheLogoutHeld()
        r.e.app.instancePart.forgetOrigin(s.origin)
        r.logout.release(answered = true)
        assertNull(r.e.state.get(SignOutMarkRoadsRig.MARK), "after the forgetting, a sign-out that its server confirmed late leaves nothing at rest")
    }

    @Test fun afterARecoveryHereALogoutThatEndsLateWritesNothingBack() = runBlocking<Unit> {
        val server = FakeInstance(rig.crypto)
        val held = SignOutMarkRoadsRig.HeldRoute(server, WireRoute.RECOVERY_SELF_COMMIT)
        val d = rig.Device(server.origin, held) { server.now }
        d.start()
        val doc = rig.signedUpWithTheKit(d)
        val s = assertNotNull(d.app.keeper.session, "the bed: signed in")
        d.app.keeper.signOutUnderWay()
        d.logout.holdNext()
        d.start()
        assertNull(d.app.keeper.session, "the bed: the start finished the sign-out on this device")
        assertTrue(d.logout.held, "the bed: its logout is still out")
        val choose = rig.kitRecoveryToTheNewPassword(d.app, doc)
        // The commit waits at the server while the person leaves the recovery, and the server takes it after that.
        val job = launch { d.app.entry.chooseReplacementPassword(choose, SignOutMarkRoadsRig.REPLACEMENT) }
        held.reached.await()
        d.app.entry.startOver()
        held.gate.complete(Unit)
        job.join()
        assertNull(d.app.keeper.session, "the bed: nothing of the commit's session is kept")
        assertTrue(d.logout.held, "the bed: the sign-out's logout is still out after the recovery")
        d.logout.release()
        val kept = d.state.get(SignOutMarkRoadsRig.MARK)
        assertFalse(kept?.contains(s.userId) == true, "after the recovery here, the logout's late end writes no entry of that account back at rest: $kept")
    }
}
