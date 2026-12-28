package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The owed entry of a sign-out follows what this device keeps of that account at that server. After a sign-in of the
 * account on another device entry, the entry no longer names the older one, and the notice is still said. A second device
 * link leaves the entry its server and its account, and no device entry. When the deletion's own taking of the entry
 * could not be written and a stop then cut the deletion, the start that finishes the deletion takes it.
 * The beds write the entry at rest, as a sign-out of that account on an older device entry leaves it. Only the link's bed
 * comes to it by a real sign-out: [EditorLineOverTheDeletionNoticeRig.linkedAgainAfterAnUnconfirmedSignOut].
 * The other beds are [SignOutMarkRoadsRig]'s.
 */
class TheOwedSignOutFollowsTheDevicesRecordTest {
    private val rig = SignOutMarkRoadsRig()

    @Test fun afterASignInOnAnotherDeviceEntryTheOwedEntryNoLongerNamesTheOlderOne() = runBlocking<Unit> {
        val e = RestoredStopRig.env(rig.crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        assertNull(rig.notices.signedOutFrom(e.app).notice, "the bed: that account's confirmed sign-out says nothing")
        e.state.set(SignOutMarkRoadsRig.MARK, "unconfirmed|$o|$u|${SignOutMarkRoadsRig.EARLIER}")
        assertEquals(SignInAnswer.DONE, e.signInAgain(), "the bed: the account signs in again")
        val kept = e.state.get(SignOutMarkRoadsRig.MARK)
        assertFalse(kept?.contains(SignOutMarkRoadsRig.EARLIER) == true, "after the sign-in, the owed entry no longer names the account's older device entry: $kept")
        assertTrue(kept?.startsWith(SignOutMarkRoadsRig.OWED) == true, "it is still owed: $kept")
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, rig.notices.signedOutFrom(e.app).notice, "and after that account's confirmed sign-out, the first screen still says the notice")
    }

    @Test fun afterASecondDeviceLinkTheOwedEntryNamesOnlyItsServerAndAccount() = runBlocking<Unit> {
        val d = rig.notices.linkedAgainAfterAnUnconfirmedSignOut()
        val s = assertNotNull(d.app.keeper.session, "the bed: the second link's session")
        assertEquals("unconfirmed|${s.origin}|${s.userId}|", d.state.get(SignOutMarkRoadsRig.MARK), "after a second device link, the owed entry keeps its server and account, and names no device entry")
    }

    @Test fun aDeletionThatAStartFinishesTakesThatAccountsOwedEntryAway() = runBlocking<Unit> {
        val e = RestoredStopRig.env(rig.crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        val owed = "unconfirmed|$o|$u|${SignOutMarkRoadsRig.EARLIER}"
        e.state.set(SignOutMarkRoadsRig.MARK, owed)
        // The deletion's first write of the sign-out's mark, its own taking of the entry, is refused once and the process
        // goes on; it stops once the deletion's own mark is kept at rest, so the next start has a deletion to finish.
        var refusals = 0
        e.stop.at = { key, _ -> if (key == SignOutMarkRoadsRig.MARK && refusals++ == 0) throw IllegalStateException("this write of $key is refused now") else false }
        e.stop.after = { key, value -> key == EngineAccountSettings.DELETION_KEY && value != null }
        rig.deleteTheAccount(e)
        assertTrue(e.stop.stopped, "the bed: the process stopped once the deletion's own mark was kept at rest")
        assertEquals(owed, e.state.get(SignOutMarkRoadsRig.MARK), "the bed: nothing of the deletion took the owed entry or wrote it again")
        runCatching { e.app.close() }
        val next = RestoredStopRig.env(rig.crypto, from = e)
        assertNull(next.state.get(SignOutMarkRoadsRig.MARK), "the start that finishes the confirmed deletion takes that account's owed entry away at rest")
    }
}
