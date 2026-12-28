package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Three lines of the first screen can be the only place that says what they say: that the work in an open editor wasn't kept
 * as its server was forgotten, that an account was deleted here, with what came in from autofill after the yes, and that a
 * server didn't confirm a sign-out. Each has a Dismiss of its own, which takes that line alone, and no other Dismiss takes it.
 * While an account is kept here, its lock screen says the last two, each with its own Dismiss.
 *
 * Drawn over the shared code's real engine. For the first two, the app was stopped before the notice of a deleted account was
 * closed. At its next start another account is kept here, and that account's server is then forgotten while an item's editor
 * holds work.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class EachOnlyTellingHasItsOwnDismissOnPhoneTest {
    private val rig = EngineOnPhoneRig()
    private val dismiss = UiText.ph(Placeholder.DISMISS).shown()
    private val editors = UiText.of(CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT).shown()
    private val pages = ArrayList<AccountEndRig.Drawn>()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() {
        pages.forEach { it.close() }
        rig.close()
    }

    /** The first screen with both lines: the editor's, and the notice of the deleted account. */
    private fun withBothLines(): EngineOnPhoneRig.Phone {
        val phone = rig.Phone()
        phone.signUp()
        // Opened once more after the sign-up, her vault's copy is kept on the phone.
        phone.api.lock()
        phone.open()
        phone.api.lock()
        phone.owesTheNotice()
        phone.api.close()
        phone.start()
        assertEquals(AppPhase.LOCKED, phone.api.snapshot.phase, "rig: Alice's lock screen")
        assertEquals(2, phone.notice(phone.api.snapshot.locked?.accountDeleted).size, "rig: it says the deletion, and the login that came late")
        phone.forgetTheServerOverAnEditor()
        assertNotNull(phone.first.editorNotKeptAtForget, "rig: the first screen says that the editor's work wasn't kept")
        assertEquals(2, phone.notice(phone.first.accountDeleted).size, "rig: and the whole notice of the deleted account")
        return phone
    }

    private fun page(phone: EngineOnPhoneRig.Phone): AccountEndRig.Drawn = AccountEndRig.Drawn(phone.m) { m, s ->
        (s.entry as? EntryScreen.FirstRun)?.let { FirstRunScreen(m, s, it) }
    }.also { pages += it }

    private fun lockPage(phone: EngineOnPhoneRig.Phone): AccountEndRig.Drawn = AccountEndRig.Drawn(phone.m) { m, s ->
        s.locked?.let { LockScreen(m, s, it) }
    }.also { pages += it }

    /** Of the page's lines those of [these], and every Dismiss, from the top. */
    private fun AccountEndRig.Drawn.read(these: List<String>): List<String> = pageLines().filter { it in these || it == dismiss }

    // ---- the cases ----

    @Test
    fun theEditorsDismissLeavesTheNoticeOfTheDeletedAccount() {
        val phone = withBothLines()
        val notice = phone.notice(phone.first.accountDeleted)
        val p = page(phone)
        assertEquals(listOf(editors, dismiss) + notice + dismiss, p.read(notice + editors), "rig: the editor's line, and under it the notice")
        p.pressUnder(editors, dismiss)
        assertEquals(notice + dismiss, p.read(notice + editors), "the whole notice still stands, with its own Dismiss, and the editor's line is gone")
        assertNull(phone.first.editorNotKeptAtForget, "gone in the shared code too")
        ComposeLiveness.assertLive("after the editor's Dismiss")
    }

    /** What the editor's line says is the shared code's to choose, since a server can go in more than one way. */
    @Test
    fun theEditorsLineSaysWhatTheSharedCodeHands() {
        val phone = withBothLines()
        val handed = "Another sentence of the shared code."
        val screen = StandIns.rebuilt(phone.first, "editorNotKeptAtForget" to handed)
        val p = AccountEndRig.Drawn(phone.m) { m, s -> FirstRunScreen(m, s, screen) }.also { pages += it }
        assertEquals(listOf(handed, dismiss), p.read(listOf(handed, editors)).take(2), "the line on top, as the shared code hands it")
    }

    @Test
    fun afterTheEditorsDismissTheNextStartStillSaysTheNotice() {
        val phone = withBothLines()
        val notice = phone.notice(phone.first.accountDeleted)
        page(phone).pressUnder(editors, dismiss)
        phone.api.close()
        phone.start()
        assertEquals(notice + dismiss, page(phone).read(notice + editors), "the next start says the whole notice, and the editor's line no more")
    }

    @Test
    fun theNoticesDismissLeavesTheEditorsLine() {
        val phone = withBothLines()
        val notice = phone.notice(phone.first.accountDeleted)
        val p = page(phone)
        p.pressUnder(notice.last(), dismiss)
        assertEquals(listOf(editors, dismiss), p.read(notice + editors), "the editor's line still stands, with its own Dismiss, and the notice is gone")
        assertNull(phone.first.accountDeleted, "gone in the shared code too")
        ComposeLiveness.assertLive("after the notice's Dismiss")
    }

    @Test
    fun theDismissOfAnotherLineLeavesBoth() {
        val phone = withBothLines()
        val notice = phone.notice(phone.first.accountDeleted)
        val other = phone.aRecoveryEndsLate()
        val p = page(phone)
        assertEquals(listOf(editors, other), p.read(notice + editors + other).filter { it == editors || it == other }, "rig: the editor's line, and under it what the recovery came to")
        p.pressUnder(other, dismiss)
        assertEquals(listOf(editors, dismiss) + notice + dismiss, p.read(notice + editors + other), "both still stand, each with its own Dismiss, and the other line is gone")
        ComposeLiveness.assertLive("after the other line's Dismiss")
    }

    @Test
    fun whereNobodyDismissedThemTheNextStartSaysBothAgain() {
        val phone = withBothLines()
        val notice = phone.notice(phone.first.accountDeleted)
        phone.api.close()
        phone.start()
        assertEquals(listOf(editors, dismiss) + notice + dismiss, page(phone).read(notice + editors), "the next start says both again, each with its own Dismiss")
    }

    /** What must stay as it is: the notice's own Dismiss closes it for good. */
    @Test
    fun afterTheNoticesOwnDismissTheNextStartSaysNothingOfIt() {
        val phone = withBothLines()
        val notice = phone.notice(phone.first.accountDeleted)
        page(phone).pressUnder(notice.last(), dismiss)
        phone.api.close()
        phone.start()
        assertNull(phone.first.accountDeleted, "nothing is owed anymore")
        val p = page(phone)
        assertEquals(emptyList(), p.pageLines().filter { it in notice }, "and nothing is said of it: ${p.pageLines()}")
        assertTrue(UiText.of(CopyKey.FIRST_SIGN_IN).shown() in p.pageLines(), "on the first screen: ${p.pageLines()}")
    }

    @Test
    fun theDismissOfAnotherLineLeavesTheNoticeOfTheSignOut() {
        val phone = rig.Phone()
        phone.signUp()
        val notice = phone.signOutUnconfirmed()
        val other = phone.aRecoveryEndsLate()
        val p = page(phone)
        assertEquals(listOf(notice, dismiss, other, dismiss), p.read(listOf(notice, other)), "rig: the sign-out's notice, and under it what the recovery came to")
        p.pressUnder(other, dismiss)
        assertEquals(listOf(notice, dismiss), p.read(listOf(notice, other)), "the sign-out's notice still stands, with its own Dismiss, and the other line is gone")
        ComposeLiveness.assertLive("after the other line's Dismiss")
    }

    @Test
    fun theSignOutsDismissTakesItsNoticeAlone() {
        val phone = rig.Phone()
        phone.signUp()
        val notice = phone.signOutUnconfirmed()
        val other = phone.aRecoveryEndsLate()
        val p = page(phone)
        p.pressUnder(notice, dismiss)
        assertEquals(listOf(other, dismiss), p.read(listOf(notice, other)), "the other line still stands, with its own Dismiss, and the sign-out's notice is gone")
        assertNull(phone.first.notice, "gone in the shared code too")
        ComposeLiveness.assertLive("after the sign-out's Dismiss")
        phone.api.close()
        phone.start()
        assertNull(phone.first.notice, "the next start doesn't say it again")
    }

    @Test
    fun whereNobodyDismissedItTheNextStartSaysTheNoticeOfTheSignOutAgain() {
        val phone = rig.Phone()
        phone.signUp()
        val notice = phone.signOutUnconfirmed()
        phone.api.close()
        phone.start()
        assertEquals(listOf(notice, dismiss), page(phone).read(listOf(notice)), "the next start says it again, with its own Dismiss")
    }

    // ---- the lock screen ----

    /** Alice's sign-out isn't confirmed. Then Bob's account is made on this phone, and locked. Also answers the notice. */
    private fun bobsVaultIsLocked(): Pair<EngineOnPhoneRig.Phone, String> {
        val phone = rig.Phone()
        phone.signUp()
        val notice = phone.signOutUnconfirmed()
        phone.network.noAnswerToASignOut = false
        phone.signUp("bob@example.com")
        // Opened once more after the sign-up, his vault's copy is kept on the phone.
        phone.lock()
        phone.open()
        phone.lock()
        assertEquals(AppPhase.LOCKED, phone.api.snapshot.phase, "rig: Bob's lock screen")
        return phone to notice
    }

    @Test
    fun aLockScreenSaysTheNoticeOfTheSignOutUntilItsOwnDismiss() {
        val (phone, notice) = bobsVaultIsLocked()
        assertEquals(listOf(notice, dismiss), lockPage(phone).pageLines().take(2), "above everything else on it")
        phone.open()
        phone.lock()
        val p = lockPage(phone)
        assertEquals(listOf(notice, dismiss), p.pageLines().take(2), "the next lock screen says it again")
        p.pressUnder(notice, dismiss)
        assertEquals(emptyList(), p.read(listOf(notice)), "its Dismiss takes it")
        ComposeLiveness.assertLive("after its Dismiss on the lock screen")
        phone.open()
        phone.lock()
        assertEquals(emptyList(), lockPage(phone).read(listOf(notice)), "the next lock screen doesn't say it again")
        phone.api.close()
        phone.start()
        assertEquals(AppPhase.LOCKED, phone.api.snapshot.phase, "rig: Bob's lock screen")
        assertEquals(emptyList(), lockPage(phone).read(listOf(notice)), "nor does the next start")
    }

    @Test
    fun whereNobodyDismissedItTheNextStartsLockScreenSaysTheNoticeOfTheSignOutAgain() {
        val (phone, notice) = bobsVaultIsLocked()
        phone.api.close()
        phone.start()
        assertEquals(AppPhase.LOCKED, phone.api.snapshot.phase, "rig: Bob's lock screen")
        assertEquals(listOf(notice, dismiss), lockPage(phone).pageLines().take(2), "the next start says it again, above everything else")
    }

    @Test
    fun aLockScreenSaysBothNoticesAndEachDismissTakesItsOwn() {
        for (signOutsFirst in listOf(true, false)) {
            val (phone, notice) = bobsVaultIsLocked()
            phone.owesTheNotice()
            phone.api.close()
            phone.start()
            val deletion = phone.notice(phone.api.snapshot.locked?.accountDeleted)
            assertEquals(2, deletion.size, "rig: it says the deletion, and the login that came late")
            val p = lockPage(phone)
            assertEquals(listOf(notice, dismiss) + deletion + dismiss, p.pageLines().take(deletion.size + 3), "the sign-out's first, then the deletion's, above everything else")
            p.pressUnder(if (signOutsFirst) notice else deletion.last(), dismiss)
            val left = if (signOutsFirst) deletion else listOf(notice)
            assertEquals(left + dismiss, p.read(deletion + notice), "the other notice still stands, whole and with its own Dismiss")
            phone.api.close()
            phone.start()
            assertEquals(left + dismiss, lockPage(phone).read(deletion + notice), "so does the next start say it, and nothing of the one that was closed")
        }
        ComposeLiveness.assertLive("after both")
    }
}
