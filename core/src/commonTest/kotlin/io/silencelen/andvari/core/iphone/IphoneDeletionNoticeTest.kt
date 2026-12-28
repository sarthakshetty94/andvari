package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * After an account's deletion the iPhone says it once, in one notice with one close: that the account is deleted, and
 * what the question could no longer count: logins and passkeys from autofill that came in after the yes, and passkeys that
 * may still be on this phone. The first screen shows it. Where a start of the app finished the deletion while another account is kept
 * here, that account's lock screen shows it first, and it stands until the person closes it.
 */
class IphoneDeletionNoticeTest {
    /**
     * What the engine tells after the deletion: how many logins ([late], null: this phone can't tell) and passkeys
     * ([latePasskeys]) went with the account, and whether [passkeysMayBeLeft]. [lines]: what the notice says of it.
     */
    private class Found(val late: Int?, val latePasskeys: Int, val passkeysMayBeLeft: Boolean, vararg val lines: CopyLine) {
        fun toldBy(engine: FakeAppApi) = engine.script.accountDeletedAtStart("bo@example.com", late, latePasskeys, passkeysMayBeLeft)
    }

    private val one = CopyLine.of(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE)
    private val left = CopyLine.of(CopyKey.ACCOUNT_DELETED_PASSKEYS_MAYBE_LEFT)

    private val cases = listOf(
        Found(1, 0, false, one),
        Found(3, 0, false, CopyLine.of(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_MANY, "3")),
        Found(null, 0, false, CopyLine.of(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_UNKNOWN)),
        Found(0, 1, false, CopyLine.of(CopyKey.ACCOUNT_DELETED_LATE_PASSKEYS_ONE)),
        Found(0, 2, false, CopyLine.of(CopyKey.ACCOUNT_DELETED_LATE_PASSKEYS_MANY, "2")),
        Found(0, 0, true, left),
        Found(1, 0, true, one, left),
        Found(1, 1, true, one, CopyLine.of(CopyKey.ACCOUNT_DELETED_LATE_PASSKEYS_ONE), left),
        // The twin: nothing came in late and no passkey may be left, so the deletion's line stands alone.
        Found(0, 0, false),
    )

    /** [n] says [deleted] and then what was [found], a paragraph each, in the plain look, with a close. */
    private fun assertSays(n: IphoneRow.Notice, id: String, deleted: AccountDeletedNotice?, found: Found) {
        val lines = listOf(assertNotNull(deleted, "the bed: the engine's notice").line) + found.lines
        assertEquals(lines.joinToString("\n\n") { IphoneText.of(it).shown() }, n.text.shown())
        assertEquals(id, n.id)
        assertEquals(IphoneTone.PLAIN, n.tone)
        assertEquals("$id.dismiss", assertNotNull(n.dismiss, "a close").id)
    }

    @Test
    fun theFirstScreenSaysItAllInOneNotice() {
        for (found in cases) {
            val b = RowsBed(FakeScene.FIRST_RUN)
            found.toldBy(b.api.fake)
            b.m.onSnapshot(b.api.snapshot)
            fun notices() = b.screens.rows.rows.filterIsInstance<IphoneRow.Notice>()
            val n = notices().single()
            assertSays(n, "firstRun.accountDeleted", assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry).accountDeleted, found)
            b.now += 1_000
            assertNotNull(n.dismiss).tap.press(emptyMap())
            b.m.onSnapshot(b.api.snapshot)
            assertEquals(0, notices().size, "closed: all of it is gone")
            b.crashes.none()
        }
    }

    /** The made-up engine, with every quick unlock that it was asked for noted, and cancelled. */
    private class Asked(val fake: FakeAppApi) : AppApi by fake {
        val quick = ArrayList<LockedScreen>()

        override suspend fun quickUnlock(screen: LockedScreen): QuickUnlockResult {
            quick += screen
            return QuickUnlockResult.CANCELLED
        }
    }

    /** The app in front over the lock screen of an account that stays. It asks for quick unlock by itself, as the app does. */
    private class LockBed(found: Found?, signedOutByServer: Boolean = false) {
        val crashes = Crashes()
        val api = Asked(fake(FakeScene.LOCKED))
        val m: IphoneTrustModel
        val screens: IphoneScreens
        private var now = 0L

        init {
            api.fake.script.biometricAvailable = true
            api.fake.script.quickUnlock = true
            if (signedOutByServer) api.fake.script.sessionEndedByServer()
            api.fake.publish()
            found?.toldBy(api.fake)
            m = IphoneTrustModel(api, crashes.scope, JOIN_BASE, { now })
            screens = IphoneScreens(m, crashes.scope, {})
            seen()
        }

        val asked: Int get() = api.quick.size

        fun seen() = m.onSnapshot(api.snapshot)
        fun top(): List<IphoneRow> = screens.rows.rows.filter { !it.id.startsWith("frame.") }

        /** Takes the notice's close as it is drawn now, lets [after] ms pass, then presses it. */
        fun close(after: Long = 1_500) {
            val close = assertNotNull(assertIs<IphoneRow.Notice>(top().first()).dismiss, "a close")
            now += after
            close.tap.press(emptyMap())
            seen()
        }

        /** To the background and back, still locked. */
        fun leaveAndReturn() {
            m.backgrounded()
            seen()
            m.returnedToForeground()
            seen()
        }

        /** Opened with the master password, locked by the person, left and come back to. */
        fun openAndLock() {
            m.run({ unlock(assertNotNull(snapshot.locked, "the bed: the lock screen"), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
            screens.actions.lock()
            seen()
            leaveAndReturn()
        }
    }

    @Test
    fun anotherAccountsLockScreenSaysItFirstUntilThePersonClosesIt() {
        for (found in cases) {
            val b = LockBed(found, signedOutByServer = true)
            assertSays(
                assertIs(b.top().first(), "above everything this account's lock screen says"), "lock.accountDeleted", b.api.snapshot.locked?.accountDeleted, found,
            )
            assertEquals("lock.end", b.top()[1].id, "then that account's own lines")
            b.close()
            assertEquals("lock.end", b.top().first().id, "closed: all of it is gone, and that account's own lines stand")
            b.crashes.none()
        }
    }

    /**
     * Attack: a touch meant for what stood there before puts the lock screen's notice away unread, and quick unlock asks at
     * once.
     */
    @Test
    fun inItsFirstSecondTheLockScreensDismissDoesNothing() {
        val b = LockBed(cases.first())
        b.close(after = 200)
        assertEquals("lock.accountDeleted", b.top().first().id, "a touch 200 ms after it came up leaves it there")
        assertEquals(0, b.asked, "and quick unlock still waits")
        b.close(after = 800)
        assertEquals(1, b.asked, "a touch a second after it came up puts it away, and quick unlock is asked for")
        b.crashes.none()
    }

    /**
     * Quick unlock that the app asks for by itself could open the vault before the person has read the notice. So the app
     * doesn't ask until the notice is closed, not after a return from the background, nor after an unlock with the master
     * password and the next lock. From then on it asks as always. The person's own press works the whole time.
     */
    @Test
    fun quickUnlockIsNotAskedForByItselfWhileItStands() {
        val b = LockBed(cases.first())
        assertEquals(0, b.asked, "as the lock screen comes up")
        b.leaveAndReturn()
        assertEquals(0, b.asked, "at a return from the background")
        b.openAndLock()
        assertEquals(0, b.asked, "at the next lock, while the notice still stands")
        b.close()
        assertEquals(1, b.asked, "once the notice is closed")
        b.openAndLock()
        assertEquals(2, b.asked, "at the lock after that")
        b.crashes.none()

        val pressed = LockBed(cases.first())
        assertIs<IphoneRow.Press>(pressed.top().single { it.id == "lock.quick" }).tap.press(emptyMap())
        pressed.seen()
        assertEquals(1, pressed.asked, "the person's own press")
        pressed.crashes.none()

        val none = LockBed(null)
        assertEquals(1, none.asked, "with no such notice it asks as the lock screen comes up")
        none.crashes.none()
    }
}
