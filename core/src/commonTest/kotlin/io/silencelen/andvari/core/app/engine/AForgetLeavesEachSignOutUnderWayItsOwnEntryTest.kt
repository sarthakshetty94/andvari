package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.session.BearerTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Two sign-outs of one account at one server are under way at rest when that server is forgotten here: the one a stop
 * cut, which the start finishes while its logout is out, and an older one on an older device entry. The start could not
 * write that the older one's outcome was never learned, so its entry still says under way. After the forgetting, both
 * entries name nobody and read the same. When the cut sign-out's logout ends and its server confirms it, only that
 * sign-out's entry goes: the older one's entry stays, and the next start says the notice for it.
 * The bed writes both entries at rest, as the older sign-out and the cut one's first durable step leave them, and refuses
 * the start's one write that turns the older entry into one not confirmed: that write throws and is not made, and the
 * process goes on, as [TheOwedSignOutFollowsTheDevicesRecordTest] refuses a write. The rest is [SignOutMarkRoadsRig]'s.
 */
class AForgetLeavesEachSignOutUnderWayItsOwnEntryTest {
    private val rig = SignOutMarkRoadsRig()

    @Test fun afterAForgetTheCutSignOutsConfirmedEndLeavesTheOlderSignOutOwed() = runBlocking<Unit> {
        val e = RestoredStopRig.env(rig.crypto)
        e.copyAtRest()
        val s = assertNotNull(e.app.keeper.session, "the bed: signed in")
        val older = "underway|${s.origin}|${s.userId}|${SignOutMarkRoadsRig.EARLIER}"
        e.state.set(SignOutMarkRoadsRig.MARK, "underway|${s.origin}|${s.userId}|${s.deviceId}" + Char(0x0A) + older)
        e.app.keeper.signOutUnderWay()
        val r = nextStartRefusingOneWrite(e, "unconfirmed|${s.origin}|${s.userId}|${SignOutMarkRoadsRig.EARLIER}")
        assertNull(r.e.app.keeper.session, "the bed: the start finished the cut sign-out on this device")
        assertTrue(r.logout.held, "the bed: its logout is still out")
        assertTrue(r.e.state.get(SignOutMarkRoadsRig.MARK)?.contains(older) == true, "the bed: the older entry still says under way")
        r.e.app.instancePart.forgetOrigin(s.origin)
        r.logout.release(answered = true)
        assertFalse(r.logout.held, "the bed: the cut sign-out's logout is no longer out")
        assertNotNull(r.e.state.get(SignOutMarkRoadsRig.MARK), "after the forgetting, the cut sign-out's confirmed end leaves the older sign-out's entry at rest")
        runCatching { r.e.app.close() }
        val next = RestoredStopRig.env(rig.crypto, from = r.e)
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, assertIs<EntryScreen.FirstRun>(next.app.snapshot.entry, "the bed: the next start's first screen").notice, "and the next start says that a sign-out was not confirmed")
    }

    /**
     * The next start over [from]'s server and stores ([from] closed first), made as
     * [SignOutMarkRoadsRig.nextStartWithTheLogoutHeld] makes it, with its next logout held, but writing through a
     * [RestoredStopRig.Stop] that refuses once the write of the sign-out's mark whose value holds [refused]. That write
     * throws and is not made, and the process goes on: the throw comes from the stop's own check, so it never counts as
     * stopped.
     */
    private fun nextStartRefusingOneWrite(from: RestoredStopRig.Env, refused: String): SignOutMarkRoadsRig.Run {
        runCatching { from.app.close() }
        from.server.sent.clear()
        val logout = SignOutMarkRoadsRig.FirstLogoutHeld(BearerTransport(mapOf(from.instance.origin to from.server)))
        logout.holdNext()
        val stop = RestoredStopRig.Stop()
        var refusals = 0
        stop.at = { key, value -> if (key == SignOutMarkRoadsRig.MARK && value?.contains(refused) == true && refusals++ == 0) throw IllegalStateException("this write of $key is refused now") else false }
        val engine = AppEngine(AppPlatform.ANDROID, "Device", logout,
            RestoredStopRig.Stoppable(from.state, stop), RestoredStopRig.Stoppable(from.secure, stop), rig.crypto, { from.instance.now },
            baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = from.files, keepsAtRest = { from.consent.on }, contentStores = ContentStores(rig.crypto, from.records, from.queue))
        val app = EngineAppApi(engine).also { it.start() }
        return SignOutMarkRoadsRig.Run(RestoredStopRig.Env(from.instance, from.server, from.files, from.state, from.secure, from.records, from.queue, from.consent, app, stop), logout)
    }
}
