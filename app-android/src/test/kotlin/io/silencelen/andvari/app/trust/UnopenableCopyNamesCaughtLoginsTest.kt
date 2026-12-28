package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The sign-out's question over a copy that cannot be opened, drawn: the logins autofill caught for the account go with
 * the copy, so it names them, once, right under what it says of the copy and in the same color, above its two answers.
 * Where none waits it says nothing of them. Over a copy stopped at a jump of the server's counter the sign-out keeps
 * them, and the question says so, not in the color of what is lost.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class UnopenableCopyNamesCaughtLoginsTest {
    private val pages = ArrayList<AccountEndRig.Page>()

    private val one = UiText.ph(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_ONE).shown()
    private val two = UiText.ph(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_MANY, "2").shown()
    private val unknown = UiText.ph(Placeholder.SIGN_OUT_CAUGHT_LOGINS_UNKNOWN).shown()
    private val kept = UiText.of(CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_ONE).shown()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() {
        pages.forEach { it.close() }
        AccountEndRig.Caught.forgetTheQueue()
    }

    /** A locked phone whose copy of the vault cannot be opened; [stopped]: it had stopped at a counter's jump. */
    private fun unopenable(stopped: Boolean = false): FakeAppApi = AccountEndRig.api(FakeScene.VAULTS).also {
        if (stopped) it.script.jumpStopsTheCopy()
        it.lock()
        it.script.openingFails(true)
    }

    private fun check(api: FakeAppApi): SignOutCheck {
        val check = assertNotNull(api.signOutCheck(), "rig: an account is kept")
        assertTrue(check.unopenableCopy, "rig: its copy cannot be opened")
        return check
    }

    /** The question as "Sign out" on the lock screen opens it, and what it says of the copy. */
    private fun question(api: FakeAppApi): Pair<AccountEndRig.Page, String> {
        val ofTheCopy = UiText.of(assertNotNull(check(api).unopenableLine)).shown()
        val p = AccountEndRig.Page(api) { m, s -> SignOutButton(m, s) }.also { pages += it }
        p.press(UiText.ph(Placeholder.SIGN_OUT).shown())
        assertEquals(1, p.questionLines().count { it == ofTheCopy }, "rig: the question says the copy cannot be opened: ${p.questionLines()}")
        return p to ofTheCopy
    }

    private fun ofCaughtLogins(p: AccountEndRig.Page): List<String> = p.questionLines().filter { it in setOf(one, two, unknown, kept) }

    @Test
    fun theLoginIsNamedOnceUnderTheCopysLineInItsColorAndTheSecondAnswerSignsOut() {
        val api = unopenable()
        AccountEndRig.Caught(api).one()
        val (p, ofTheCopy) = question(api)
        assertEquals(listOf(one), ofCaughtLogins(p), "the question names the login, once: ${p.questionLines()}")
        val lines = p.questionLines()
        val tryAgain = UiText.of(assertNotNull(check(api).tryAgainLabel)).shown()
        assertEquals(lines.indexOf(ofTheCopy) + 1, lines.indexOf(one), "right under what it says of the copy: $lines")
        assertEquals(lines.indexOf(one) + 1, lines.indexOf(tryAgain), "and right above the two answers: $lines")
        assertEquals(p.errorColor, p.questionColor(one), "in the error color")
        assertEquals(p.questionColor(ofTheCopy), p.questionColor(one), "the color of the line above it")
        p.answer(UiText.of(assertNotNull(check(api).deleteCopyLabel)).shown())
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the answer that deletes the copy signs out over it")
    }

    @Test
    fun twoLoginsAreCounted() {
        val api = unopenable()
        val caught = AccountEndRig.Caught(api)
        caught.one()
        caught.one()
        val (p, _) = question(api)
        assertEquals(listOf(two), ofCaughtLogins(p), "the question counts both: ${p.questionLines()}")
    }

    @Test
    fun aQueueThatCannotBeReadIsSaidToBeSo() {
        val api = unopenable()
        AccountEndRig.Caught(api).cannotBeListed()
        val (p, _) = question(api)
        assertEquals(listOf(unknown), ofCaughtLogins(p), "the question says that this phone cannot tell: ${p.questionLines()}")
        assertEquals(p.errorColor, p.questionColor(unknown), "in the error color")
    }

    @Test
    fun aLoginCaughtAfterTheQuestionPutsItAgainWithTheNewCount() {
        val api = unopenable()
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val (p, _) = question(api)
        caught.one()
        p.answer(UiText.of(assertNotNull(check(api).deleteCopyLabel)).shown())
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the answer did not count the second login: nothing is deleted")
        assertEquals(listOf(two), ofCaughtLogins(p), "the question stands again and counts both: ${p.questionLines()}")
    }

    @Test
    fun anEmptyQueueIsNotSpokenOf() {
        val api = unopenable()
        AccountEndRig.Caught(api)
        val (p, _) = question(api)
        assertEquals(emptyList(), ofCaughtLogins(p), "nothing of caught logins: ${p.questionLines()}")
        ComposeLiveness.assertLive("an empty queue")
    }

    @Test
    fun overAStoppedCopyTheQuestionSaysThatTheLoginStaysAndNotInTheErrorColor() {
        val api = unopenable(stopped = true)
        AccountEndRig.Caught(api).one()
        val check = check(api)
        assertTrue(check.restoredStop, "rig: the copy stopped at a jump of the counter")
        val (p, ofTheCopy) = question(api)
        val lines = p.questionLines()
        assertEquals(listOf(kept), ofCaughtLogins(p), "the question says once that the login stays, and names none as lost: $lines")
        assertEquals(lines.indexOf(ofTheCopy) + 1, lines.indexOf(kept), "right under what it says of the copy: $lines")
        assertEquals(p.errorColor, p.questionColor(ofTheCopy), "rig: what it says of the copy is in the error color")
        assertNotEquals(p.errorColor, p.questionColor(kept), "a login that stays is not")
    }
}
