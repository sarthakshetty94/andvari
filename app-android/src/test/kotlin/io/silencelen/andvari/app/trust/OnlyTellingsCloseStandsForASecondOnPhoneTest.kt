package io.silencelen.andvari.app.trust

import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Each Close of a notice that nothing says again counts only once it has stood in its place for a second, on the first screen
 * and on the lock screen. Where two such notices stand, the lower Close moves up as the upper notice goes, and its second
 * begins again there. A press that led a screen reader to the notice's line begins it again, too.
 * The whole app is drawn, by a clock that stands until the test moves it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w411dp-h3000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnlyTellingsCloseStandsForASecondOnPhoneTest {
    private val dismiss = UiText.ph(Placeholder.DISMISS).shown()
    private val signOut = UiText.ph(Placeholder.NOTICE_SIGN_OUT_NOT_CONFIRMED).shown()
    private val rowan = "rowan@example.com"

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun closeTheWindows() = WholeAppOnPhone.closeAll()

    /** On [phone], [upper] stands over [lower], each with its Close. The two are tapped one after the other, early and in time. */
    private fun eachCountsOnceItStoodThereForASecond(phone: WholeAppOnPhone, upper: String, lower: String) {
        assertTrue(phone.draws(upper) && phone.draws(lower), "both notices are on show: ${phone.texts()}")
        phone.later(200)
        phone.tap(phone.pressOf(upper, dismiss))
        assertTrue(phone.draws(upper), "a tap 200 ms after the app opened leaves the upper notice: ${phone.texts()}")
        phone.later(5_000)
        phone.tap(phone.pressOf(upper, dismiss))
        assertTrue(!phone.draws(upper) && phone.draws(lower), "in time it takes the upper notice alone: ${phone.texts()}")
        phone.later(200)
        phone.tap(phone.pressOf(lower, dismiss))
        assertTrue(phone.draws(lower), "a tap 200 ms after the lower notice moved up leaves it: ${phone.texts()}")
        phone.later(900)
        phone.tap(phone.pressOf(lower, dismiss))
        assertTrue(!phone.draws(lower), "at 1.1 s it takes that one, too: ${phone.texts()}")
    }

    @Test
    fun onTheLockScreen() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        api.script.accountDeletedAtStart(email = rowan, late = 0, latePasskeys = 0, passkeysMayBeLeft = false)
        api.script.signOutNotConfirmedOnLockScreen()
        val deletion = UiText.of(assertNotNull(api.snapshot.locked?.accountDeleted, "bed: the lock screen says that an account was deleted").line).shown()
        eachCountsOnceItStoodThereForASecond(WholeAppOnPhone(api), signOut, deletion)
        ComposeLiveness.assertLive("the lock screen")
    }

    private fun first(api: FakeAppApi): EntryScreen.FirstRun = assertIs<EntryScreen.FirstRun>(api.snapshot.entry, "bed: the first screen")

    @Test
    fun onTheFirstScreenTheEditorsLineAndTheNoticeOfTheSignOut() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.FIRST_RUN)
        api.script.signOutNotConfirmedOnFirstScreen()
        api.script.editorNotKeptAtForget()
        eachCountsOnceItStoodThereForASecond(WholeAppOnPhone(api), UiText.of(CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT).shown(), signOut)
        ComposeLiveness.assertLive("the first screen's first two")
    }

    @Test
    fun onTheFirstScreenTheNoticeOfTheSignOutAndThatOfADeletedAccount() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.FIRST_RUN)
        api.script.accountDeletedAtStart(email = rowan, late = 0, latePasskeys = 0, passkeysMayBeLeft = false)
        api.script.signOutNotConfirmedOnFirstScreen()
        val deletion = UiText.of(assertNotNull(first(api).accountDeleted, "bed: the first screen says that an account was deleted").line).shown()
        eachCountsOnceItStoodThereForASecond(WholeAppOnPhone(api), signOut, deletion)
        ComposeLiveness.assertLive("the first screen's last two")
    }

    // ---- with a screen reader on ----

    /** The words that the reader stands on; null where it stands on nothing that has words of its own. */
    private fun readerStandsOn(phone: WholeAppOnPhone): String? =
        phone.presses(dismiss).first().window.view.accessibilityNodeProvider?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)?.text?.toString()

    /** How much of [line] is in view, in pixels from top to bottom. */
    private fun inView(phone: WholeAppOnPhone, line: String): Float =
        phone.presses(dismiss).first().window.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .first { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == withoutBreakMarks(line) } }.boundsInRoot.height

    @Test
    fun aPressThatLedTheReaderToTheLineBeginsTheSecondAgain() {
        AccountEndRig.aScreenReaderIsOn()
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        api.script.signOutNotConfirmedOnLockScreen()
        val phone = WholeAppOnPhone(api)
        assertTrue(phone.draws(signOut), "the lock screen says the notice: ${phone.texts()}")
        phone.later(200)
        phone.act(phone.pressOf(signOut, dismiss))
        assertTrue(phone.draws(signOut), "a press 200 ms after the app opened leaves the notice: ${phone.texts()}")
        assertNull(readerStandsOn(phone), "and leads the reader nowhere yet")
        phone.later(5_000)
        phone.act(phone.pressOf(signOut, dismiss))
        assertTrue(phone.draws(signOut), "in time a press leads the reader to the line first: ${phone.texts()}")
        assertEquals(withoutBreakMarks(signOut), readerStandsOn(phone), "it stands on the line now")
        phone.later(200)
        phone.act(phone.pressOf(signOut, dismiss))
        assertTrue(phone.draws(signOut), "a press 200 ms after that one leaves the notice: ${phone.texts()}")
        phone.later(900)
        phone.act(phone.pressOf(signOut, dismiss))
        assertFalse(phone.draws(signOut), "at 1.1 s it takes the notice: ${phone.texts()}")
        ComposeLiveness.assertLive("a reader's presses")
    }

    /**
     * As [WholeAppOnPhone.act], for a press that scrolls the page. A phone lays the page out within each frame, and what
     * waits for the scroll goes on after that. Robolectric leaves this step out, since it draws nothing. So here the main
     * thread takes one step at a time, for a second at most, and the page is laid out after each of them.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun actAndScroll(phone: WholeAppOnPhone, press: WholeAppOnPhone.Press) {
        assertTrue(assertNotNull(press.action, "bed: a screen reader can act on it")(), "bed: it takes a screen reader's action")
        val main = shadowOf(Looper.getMainLooper())
        val end = SystemClock.uptimeMillis() + 1_000
        while (main.nextScheduledTaskTime.toMillis() in 1..end) {
            main.runOneTask()
            press.window.measureAndLayoutForTest()
        }
        phone.settle()
    }

    /** On a small phone the line can lie out of view above its Close. A reader can't be put on it there. */
    @Test
    @Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w320dp-h480dp")
    fun aLineOutOfViewIsInViewOnceTheReaderIsLedToIt() {
        AccountEndRig.aScreenReaderIsOn()
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        api.script.accountDeletedAtStart(email = rowan, late = 0, latePasskeys = 0, passkeysMayBeLeft = false)
        api.script.signOutNotConfirmedOnLockScreen()
        val phone = WholeAppOnPhone(api)
        assertTrue(phone.draws(signOut), "the lock screen says the notice: ${phone.texts()}")
        phone.scrolls(phone.pressOf(signOut, dismiss).bounds.top)
        assertEquals(0f, inView(phone, signOut), "bed: the line is out of view, above its Close")
        phone.later(5_000)
        actAndScroll(phone, phone.pressOf(signOut, dismiss))
        assertTrue(phone.draws(signOut), "the notice still stands: ${phone.texts()}")
        assertTrue(inView(phone, signOut) > 0f, "its line is in view")
        assertEquals(withoutBreakMarks(signOut), readerStandsOn(phone), "and the reader stands on it")
        ComposeLiveness.assertLive("a small phone")
    }
}
