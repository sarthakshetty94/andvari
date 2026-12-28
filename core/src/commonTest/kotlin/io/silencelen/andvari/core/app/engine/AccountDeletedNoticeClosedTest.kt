package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.await
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The Close of the lock screen's deletion notice ([io.silencelen.andvari.core.app.AppApi.dismissAccountDeleted]) acts
 * only on the lock screen on show, and the notice never comes back: not at the next lock, not after an unlock, not on
 * the first screen at the account's end. The stand-in's way to show the notice
 * ([io.silencelen.andvari.core.app.fake.FakeScript.accountDeletedAtStart]) works on both screens as the engine does.
 * Compiles only with the Close.
 */
class AccountDeletedNoticeClosedTest {
    private val crypto = createCryptoProvider()
    private val label = InstanceLabel("h.example", "https://h.example", ServerKind.PRIVATE_SERVER, selfNamed = true)

    @Test fun aClosedNoticeNeverComesBack() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.signUp()
        e.app.lock()
        val notice = AccountDeletedNotice("bo@example.com", label, serverForgotten = false, passkeysMayBeLeft = true)
        e.app.deletedAtStart = notice
        e.app.publish()
        val shown = assertNotNull(e.app.snapshot.locked, "rig: locked")
        assertSame(notice, shown.accountDeleted, "rig: the lock screen says the notice")
        e.unlock()
        e.app.dismissAccountDeleted(shown)
        e.app.lock()
        val again = assertNotNull(e.app.snapshot.locked, "locked again")
        assertSame(notice, again.accountDeleted, "a Close from a lock screen no longer on show does nothing")
        e.app.dismissAccountDeleted(again)
        assertNull(assertNotNull(e.app.snapshot.locked, "still locked").accountDeleted, "closed: the lock screen no longer says it")
        e.unlock()
        e.app.lock()
        assertNull(assertNotNull(e.app.snapshot.locked, "locked again").accountDeleted, "not at the next lock, after an unlock")
        val check = assertNotNull(e.app.signOutCheck(), "rig: signed in")
        assertEquals(PlainResult.DONE, if (check.needsConfirmation) e.app.signOutConfirmed(check) else e.app.signOut(), "rig: signed out")
        assertNull(assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "on ${e.app.snapshot.entry}").accountDeleted, "nor on the first screen at the account's end")
    }

    /** The person's own sign-out of the stand-in, confirmed where its check asks. */
    private fun FakeAppApi.signOutAsThePerson() {
        val check = assertNotNull(signOutCheck(), "rig: signed in")
        assertEquals(PlainResult.DONE, await { if (check.needsConfirmation) signOutConfirmed(check) else signOut() }, "rig: signed out")
    }

    @Test fun theStandInsLockScreenSaysItThroughAnUnlockUntilClosed() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        app.script.lock()
        app.script.accountDeletedAtStart("bo@example.com", late = 2, latePasskeys = 0, passkeysMayBeLeft = true)
        val shown = assertNotNull(app.snapshot.locked, "rig: locked")
        val notice = assertNotNull(shown.accountDeleted, "the lock screen says it")
        assertEquals("bo@example.com", notice.email)
        assertEquals(CopyKey.ACCOUNT_DELETED_SERVER_KEPT, notice.line.key, "an account is kept at its server")
        assertEquals("ACCOUNT_DELETED_LATE_CAUGHT_MANY", notice.lateLine?.key?.name)
        assertEquals(CopyKey.ACCOUNT_DELETED_PASSKEYS_MAYBE_LEFT, notice.passkeysLine?.key)
        app.script.unlock()
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "rig: unlocked")
        app.dismissAccountDeleted(shown)
        app.script.lock()
        val again = assertNotNull(app.snapshot.locked, "locked again")
        assertSame(notice, again.accountDeleted, "through an unlock, at the next lock; a Close off the lock screen did nothing")
        app.dismissAccountDeleted(again)
        assertNull(assertNotNull(app.snapshot.locked, "still locked").accountDeleted, "closed")
        app.script.unlock()
        app.script.lock()
        assertNull(assertNotNull(app.snapshot.locked, "locked again").accountDeleted, "never back")
    }

    @Test fun theStandInsKeptAccountsSignOutHandsItToTheFirstScreen() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        app.script.lock()
        app.script.accountDeletedAtStart("bo@example.com", late = 1, latePasskeys = 0, passkeysMayBeLeft = false)
        val notice = assertNotNull(app.snapshot.locked?.accountDeleted, "rig: the lock screen says it")
        app.signOutAsThePerson()
        assertSame(notice, assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "on ${app.snapshot.entry}").accountDeleted, "the first screen says it")
    }

    @Test fun withNobodySignedInTheStandInsFirstScreenSaysItUntilDismissed() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        app.signOutAsThePerson()
        app.script.accountDeletedAtStart("bo@example.com", late = null, latePasskeys = 0, passkeysMayBeLeft = false)
        val first = assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "on ${app.snapshot.entry}")
        val notice = assertNotNull(first.accountDeleted, "the first screen says it")
        assertEquals(CopyKey.ACCOUNT_DELETED_SERVER_FORGOTTEN, notice.line.key, "nobody kept: its server went with it")
        assertEquals("ACCOUNT_DELETED_LATE_CAUGHT_UNKNOWN", notice.lateLine?.key?.name)
        assertNull(notice.passkeysLine)
        app.entry.dismissAccountDeletedNotice(first)
        assertNull(assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "on ${app.snapshot.entry}").accountDeleted, "dismissed, it goes")
    }
}
