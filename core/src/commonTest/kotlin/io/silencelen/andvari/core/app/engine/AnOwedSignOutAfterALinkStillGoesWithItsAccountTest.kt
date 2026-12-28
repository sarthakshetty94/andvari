package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * When an account gets a new device entry here, after a device link for example, the owed entry of its earlier sign-out
 * keeps its server and account and loses only its device entry. So the account's confirmed deletion, or a recovery of it
 * that the server took, still takes that entry away. The case makes the engine's own two writes of the mark, as a device
 * link and the account's end make them.
 */
class AnOwedSignOutAfterALinkStillGoesWithItsAccountTest {
    private val rig = SignOutMarkRoadsRig()

    @Test fun theAccountsEndTakesAnOwedEntryThatNamesNoDeviceEntry() = runBlocking<Unit> {
        val e = RestoredStopRig.env(rig.crypto)
        e.copyAtRest()
        val s = assertNotNull(e.app.keeper.session, "the bed: signed in")
        e.state.set(EngineAppApi.SIGN_OUT_MARK_KEY, "${EngineAppApi.SIGN_OUT_UNCONFIRMED}|${s.origin}|${s.userId}|${SignOutMarkRoadsRig.EARLIER}")
        e.app.signOutMarksNameLess(s.origin, s.userId, keptDevice = s.deviceId)
        assertEquals("${EngineAppApi.SIGN_OUT_UNCONFIRMED}|${s.origin}|${s.userId}|", e.state.get(EngineAppApi.SIGN_OUT_MARK_KEY), "where the account is kept here on a new device entry, the owed entry keeps its server and account and names no device entry")
        e.app.signOutMarksAllEnded(s.origin, s.userId)
        assertNull(e.state.get(EngineAppApi.SIGN_OUT_MARK_KEY), "and the account's end there takes it")
    }
}
