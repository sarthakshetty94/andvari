package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A kept session's own entry in the sign-out's mark is owed already when its next sign-out begins: an earlier sign-out of
 * it was not confirmed, and the removal of that entry as its vault opened again could not be written. Beside it stands
 * another owed entry that names nobody, as the forgetting of another server leaves one. A stop cuts the sign-out, the
 * next start finishes it while its logout is out, and then this server is forgotten here, so the two owed entries read
 * the same. When the logout ends and the server confirms it, the other sign-out's entry stays at rest, and the next start
 * says the notice for it.
 * The bed writes both entries at rest, as that refused removal and the earlier forgetting leave them. The rest is
 * [SignOutMarkRoadsRig]'s and [RestoredStopRig]'s.
 */
class AnOwedEntryOutlivesAFoldedSignOutsConfirmedEndTest {
    private val rig = SignOutMarkRoadsRig()

    @Test fun afterAForgetTheCutSessionsConfirmedEndLeavesTheOtherSignOutOwed() = runBlocking<Unit> {
        val e = RestoredStopRig.env(rig.crypto)
        e.copyAtRest()
        val s = assertNotNull(e.app.keeper.session, "the bed: signed in")
        val owed = "unconfirmed|${s.origin}|${s.userId}|${s.deviceId}" + Char(0x0A) + "unconfirmed|||"
        e.state.set(SignOutMarkRoadsRig.MARK, owed)
        e.app.keeper.signOutUnderWay()
        val r = rig.nextStartWithTheLogoutHeld(e)
        assertNull(r.e.app.keeper.session, "the bed: the start finished the cut sign-out on this device")
        assertTrue(r.logout.held, "the bed: its logout is still out")
        assertEquals(owed, r.e.state.get(SignOutMarkRoadsRig.MARK), "the bed: both owed entries are at rest as they were")
        r.e.app.instancePart.forgetOrigin(s.origin)
        r.logout.release(answered = true)
        assertFalse(r.logout.held, "the bed: the cut sign-out's logout is no longer out")
        assertNotNull(r.e.state.get(SignOutMarkRoadsRig.MARK), "after the forgetting, the cut session's confirmed end leaves the other sign-out's owed entry at rest")
        runCatching { r.e.app.close() }
        val next = RestoredStopRig.env(rig.crypto, from = r.e)
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, assertIs<EntryScreen.FirstRun>(next.app.snapshot.entry, "the bed: the next start's first screen").notice, "and the next start says that a sign-out was not confirmed")
    }
}
