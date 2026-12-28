package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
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
 * "Forget this server" takes the device's records of its entries there, so the entry of a sign-out its server did not
 * confirm keeps no account and no device entry of that server at rest any more: the notice is still owed and said, its
 * entry names nobody, and only the notice's own Close clears it. The bed writes the entry at rest as an unconfirmed
 * sign-out of the account there, on a device entry before the one in use, leaves it (a device link here since).
 */
class AForgottenServersOwedSignOutNamesNobodyTest {
    private val crypto = ForgettingRoadsNoteRig.crypto

    /** The account's device entry there before the one in use. */
    private val earlier = "0f0f0f0f-0000-4000-8000-00000000000d"

    @Test fun aForgetKeepsTheNoticeOwedButItsEntryNamesNoAccountAndNoDeviceAndItsCloseClearsIt() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        e.state.set(EngineAppApi.SIGN_OUT_MARK_KEY, "${EngineAppApi.SIGN_OUT_UNCONFIRMED}|$o|$u|$earlier")
        assertTrue(e.app.signOutNotConfirmedOwed(), "the bed: the sign-out's notice is owed")
        val instance = assertNotNull(e.app.snapshot.instance, "the bed: the server's card is on show")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServer(instance), "the bed: Forget this server, with nothing to ask")
        val first = assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the first screen")
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, first.notice, "the notice is still said after the Forget")
        val stored = assertNotNull(e.state.get(EngineAppApi.SIGN_OUT_MARK_KEY), "the entry is still owed at rest")
        assertFalse(u in stored, "the stored entry names no account: $stored")
        assertFalse(earlier in stored, "and no device entry: $stored")
        assertEquals("${EngineAppApi.SIGN_OUT_UNCONFIRMED}|||", stored, "it is kept as an entry that names nobody")
        e.app.entry.dismissSignOutNotConfirmed(first)
        assertNull(e.state.get(EngineAppApi.SIGN_OUT_MARK_KEY), "its Close clears it at rest")
        assertNull(assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the first screen").notice, "and the first screen no longer says it")
    }
}
