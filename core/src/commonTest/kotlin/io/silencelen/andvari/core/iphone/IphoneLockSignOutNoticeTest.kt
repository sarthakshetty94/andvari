package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * A sign-out on this phone that its server didn't confirm is said on the lock screen of the account that stays here
 * ([io.silencelen.andvari.core.app.LockedScreen.signOutNotConfirmed]), above everything that account's own lock screen says,
 * until the person closes it.
 */
class IphoneLockSignOutNoticeTest {
    private val words = IphoneSentences.placeholder(IphonePlaceholder.NOTICE_SIGN_OUT_NOT_CONFIRMED).shown()

    /** The app in front over that lock screen. It asks for quick unlock by itself, as the app does. */
    private class LockBed(deleted: Boolean = false, endedByServer: Boolean = false) {
        private val b = RowsBed(FakeScene.LOCKED)

        init {
            val script = b.api.fake.script
            script.biometricAvailable = true
            script.quickUnlock = true
            if (endedByServer) script.sessionEndedByServer()
            b.api.fake.publish()
            if (deleted) script.accountDeletedAtStart("bo@example.com", 1, 0, false)
            script.signOutNotConfirmedOnLockScreen()
            b.m.asksQuickByItself = true
            seen()
        }

        private fun seen() = b.m.onSnapshot(b.api.snapshot)

        /** How often quick unlock was asked for. */
        val quickAsked: Int get() = b.api.asked.count { it == "quickUnlock" }

        /** The lock screen's own rows, under what stands above every screen. */
        fun top(): List<IphoneRow> = b.screens.rows.rows.filter { !it.id.startsWith("frame.") }

        /** A touch on the Close of the notice [id], [after] ms from now. */
        fun close(id: String, after: Long = 1_500) {
            val notice = assertNotNull(top().filterIsInstance<IphoneRow.Notice>().firstOrNull { it.id == id }, "the bed: $id")
            val close = assertNotNull(notice.dismiss, "the bed: its Close")
            b.now += after
            close.tap.press(emptyMap())
            seen()
            b.crashes.none()
        }

        /** To the background and back, still locked. */
        fun leaveAndReturn() {
            b.m.backgrounded()
            seen()
            b.m.returnedToForeground()
            seen()
        }
    }

    @Test
    fun theLockScreenSaysItAboveEverythingElse() {
        val phone = LockBed(deleted = true, endedByServer = true)
        assertEquals(listOf("lock.signOutNotConfirmed", "lock.accountDeleted", "lock.end"), phone.top().take(3).map { it.id })
        val notice = assertIs<IphoneRow.Notice>(phone.top().first())
        assertEquals(words, notice.text.shown())
        assertEquals(IphoneTone.PLAIN, notice.tone)
    }

    @Test
    fun itsCloseTakesItAlone() {
        val phone = LockBed(deleted = true)
        phone.close("lock.signOutNotConfirmed")
        assertEquals(listOf("lock.accountDeleted"), phone.top().filterIsInstance<IphoneRow.Notice>().map { it.id })
    }

    @Test
    fun theDeletionsCloseLeavesIt() {
        val phone = LockBed(deleted = true)
        assertEquals("lock.signOutNotConfirmed", phone.top().first().id, "the bed: the notice stands")
        phone.close("lock.accountDeleted")
        assertEquals(listOf("lock.signOutNotConfirmed"), phone.top().filterIsInstance<IphoneRow.Notice>().map { it.id })
    }

    /** Attack: a touch meant for what stood there before. */
    @Test
    fun inItsFirstSecondItsCloseDoesNothing() {
        val phone = LockBed()
        phone.close("lock.signOutNotConfirmed", after = 200)
        assertEquals("lock.signOutNotConfirmed", phone.top().first().id)
    }

    /** Attack: the second touch of a double tap on its Close, once the deletion's notice has moved up there. */
    @Test
    fun onceItIsClosedTheDeletionsCloseHasAFirstSecondOfItsOwn() {
        val phone = LockBed(deleted = true)
        phone.close("lock.signOutNotConfirmed")
        phone.close("lock.accountDeleted", after = 200)
        assertEquals("lock.accountDeleted", phone.top().first().id)
    }

    /** Attack: a return to the front, where the app asks for quick unlock by itself. */
    @Test
    fun quickUnlockIsNotAskedForByItselfWhileItStands() {
        val phone = LockBed()
        phone.leaveAndReturn()
        assertEquals(0, phone.quickAsked)
        phone.close("lock.signOutNotConfirmed")
        assertEquals(1, phone.quickAsked, "once it is closed, the app asks for quick unlock")
    }
}
