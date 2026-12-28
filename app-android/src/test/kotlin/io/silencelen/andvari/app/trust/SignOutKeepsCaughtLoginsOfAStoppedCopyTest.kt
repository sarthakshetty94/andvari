package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Over a copy stopped at a jump of the server's counter a sign-out keeps the logins autofill caught for the account. Its
 * question says how many of them stay, in the shared code's line and not in the color of what is lost, or that this phone
 * cannot tell. It counts this account's own only. The switch to another server's invitation says the same. Where another
 * one was caught since the question, its yes signs nobody out, and the question says the new count.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class SignOutKeepsCaughtLoginsOfAStoppedCopyTest {
    private val pages = ArrayList<AccountEndRig.Page>()

    private val signOut = UiText.ph(Placeholder.SIGN_OUT).shown()
    private val stay = UiText.ph(Placeholder.STAY_SIGNED_IN).shown()
    private val oneStays = UiText.of(CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_ONE).shown()
    private val bothStay = UiText.of(CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_MANY, "2").shown()
    private val cannotTell = UiText.of(CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_UNKNOWN).shown()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() {
        pages.forEach { it.close() }
        AccountEndRig.Caught.forgetTheQueue()
    }

    /** The vault is open, and this phone's copy of it stopped at a jump of the server's counter. */
    private fun stopped(scene: FakeScene): FakeAppApi = AccountEndRig.api(scene).also {
        it.script.jumpStopsTheCopy()
        assertTrue(check(it).restoredStop, "rig: the copy is stopped")
    }

    private fun check(api: FakeAppApi): SignOutCheck = assertNotNull(api.signOutCheck(), "rig: signed in")

    /** What the check on show asks first: the question about a backup file. */
    private fun aboutTheBackup(api: FakeAppApi): String = UiText.of(assertNotNull(check(api).restoredLine, "rig: the check asks about a backup file")).shown()

    /** The question as "Sign out" in Settings opens it. */
    private fun question(api: FakeAppApi): AccountEndRig.Page =
        AccountEndRig.Page(api) { m, s -> SignOutButton(m, s) }.also { pages += it }.also { it.press(signOut) }

    @Test
    fun theQuestionSaysUnderTheBackupButtonThatTheLoginStays() {
        val api = stopped(FakeScene.VAULTS)
        AccountEndRig.Caught(api).one()
        val p = question(api)
        val lines = p.questionLines()
        val backup = UiText.ph(Placeholder.EXPORT_BACKUP).shown()
        assertEquals(1, lines.count { it == oneStays }, "the question says that it stays, once: $lines")
        assertEquals(lines.indexOf(backup) + 1, lines.indexOf(oneStays), "right under the way to a backup file: $lines")
        assertEquals(p.errorColor, p.questionColor(aboutTheBackup(api)), "rig: the question about a backup file is in the error color")
        assertNotEquals(p.errorColor, p.questionColor(oneStays), "a login that stays is not")
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the yes signs out")
    }

    @Test
    fun anotherAccountsLoginIsNotNamed() {
        val api = stopped(FakeScene.VAULTS)
        val caught = AccountEndRig.Caught(api)
        val p = question(api)
        val before = p.questionLines()
        p.answer(stay)
        caught.one(account = "another-account")
        p.press(signOut)
        assertEquals(before, p.questionLines(), "the question says what it says where none waits")
        ComposeLiveness.assertLive("another account's login")
    }

    @Test
    fun theQuestionSaysThatThisPhoneCannotTell() {
        val api = stopped(FakeScene.VAULTS)
        AccountEndRig.Caught(api).cannotBeListed()
        val p = question(api)
        assertEquals(1, p.questionLines().count { it == cannotTell }, "the question says so, once: ${p.questionLines()}")
        assertNotEquals(p.errorColor, p.questionColor(cannotTell), "not in the error color")
    }

    @Test
    fun aLoginCaughtSinceTheQuestionPutsItAgainWithTheNewCount() {
        val api = stopped(FakeScene.VAULTS)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val p = question(api)
        caught.one()
        p.answer(signOut)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the yes did not count the second login: nobody is signed out")
        assertEquals(1, p.questionLines().count { it == bothStay }, "the question stands again and counts both: ${p.questionLines()}")
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and that yes signs out")
    }

    @Test
    fun theSwitchToAnotherServersInvitationSaysThatTheLoginStays() {
        val api = stopped(FakeScene.OPENED_OTHER_INSTANCE)
        AccountEndRig.Caught(api).one()
        val p = AccountEndRig.Page(api) { m, s -> s.account?.opened?.let { OpenedLinkPage(m, s, it) } }.also { pages += it }
        val lines = p.pageLines()
        assertEquals(1, lines.count { it == oneStays }, "the switch's page says that it stays, once: $lines")
        assertEquals(lines.indexOf(aboutTheBackup(api)) + 1, lines.indexOf(oneStays), "right under the question about a backup file: $lines")
        assertEquals(p.plainInk, p.pageColor(oneStays), "in plain ink")
        p.press(UiText.of(assertIs<OpenedInvite.OtherInstance>(api.snapshot.account?.opened, "rig: another server's invitation is open").switchLabel).shown())
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the press switches")
    }

    @Test
    fun whereNoneWaitsNothingIsSaidOfThem() {
        val api = stopped(FakeScene.VAULTS)
        AccountEndRig.Caught(api)
        val p = question(api)
        assertEquals(emptyList(), p.questionLines().filter { it in setOf(oneStays, bothStay, cannotTell) }, "nothing of caught logins")
        ComposeLiveness.assertLive("none waits")
    }
}
