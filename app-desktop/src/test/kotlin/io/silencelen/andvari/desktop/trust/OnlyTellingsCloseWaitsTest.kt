package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.LateRecoveryResult
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Close of a notice that nothing says again counts once it has stood in its place for a second, with the window in front.
 * A key, or a press by assistive technology, counts only once the notice's text has had the focus. Before that, it takes the
 * focus to the text. On the lock screen, the notice takes the focus once by itself, while someone is there and the password
 * field doesn't hold it.
 */
class OnlyTellingsCloseWaitsTest {
    /** The time by the clock of the app's model. */
    private var now = 0L
    private val windows = ArrayList<OnlyTellingWindow>()
    private val close = UiText.ph(Placeholder.DISMISS).shown()
    private val signOut = UiText.ph(Placeholder.NOTICE_SIGN_OUT_NOT_CONFIRMED).shown()

    @AfterTest
    fun leave() = windows.forEach { it.close() }

    private fun model(api: FakeDesktopAppApi): TrustModel = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { now }).also { it.onSnapshot(api.snapshot) }

    private fun window(api: FakeDesktopAppApi, inFront: Boolean = true, m: TrustModel = model(api)): OnlyTellingWindow =
        OnlyTellingWindow(inFront = inFront) { TrustApp(m, null, "log") }.also { windows += it }

    private fun first(api: FakeDesktopAppApi): EntryScreen.FirstRun = assertIs<EntryScreen.FirstRun>(api.snapshot.entry, "rig: the first screen")

    /** The first screen with the notice of a sign-out that its server didn't confirm, and above it that an editor's work wasn't kept. */
    private fun bothOnTheFirstScreen(): Pair<FakeDesktopAppApi, String> {
        val api = FakeScenes.desktopAt(FakeScene.FIRST_RUN)
        api.script.signOutNotConfirmedOnFirstScreen()
        api.script.editorNotKeptAtForget()
        val editors = assertNotNull(first(api).editorNotKeptAtForget, "rig: the first screen says that the editor's work wasn't kept")
        return api to editors
    }

    private fun OnlyTellingWindow.says(line: String): Boolean = line in lines()

    // ---- the first screen ----

    @Test
    fun aKeyOnACloseWhoseTextNobodyCameToTakesTheFocusThere() {
        val (api, editors) = bothOnTheFirstScreen()
        val w = window(api)
        now += 60_000
        w.tabBackTo(close)
        assertFalse(signOut in w.focus, "rig: the way up came to the Close first: ${w.focus}")
        w.enter()
        assertTrue(w.says(signOut), "the notice still stands: ${w.lines()}")
        assertTrue(w.holdsTheFocus(signOut), "and its text has the focus now: ${w.focus}")
        w.tab()
        assertEquals(close, w.focus.last(), "Tab goes on to its Close")
        now += 1_000
        w.enter()
        assertFalse(w.says(signOut), "which closes it now: ${w.lines()}")
        assertNull(first(api).notice, "in the shared code too")
        assertTrue(w.says(editors), "the other one still stands: ${w.lines()}")
    }

    @Test
    fun afterOneCloseByAKeyTheNextNoticeStaysUntilItsTextHadTheFocus() {
        val (api, editors) = bothOnTheFirstScreen()
        val w = window(api)
        now += 1_000
        w.tab()
        assertEquals(editors, w.focus.last(), "Tab comes to the first notice's text")
        w.tab()
        w.enter()
        assertFalse(w.says(editors), "then its Close takes it: ${w.lines()}")
        now += 60_000
        w.tabBackTo(close)
        w.enter()
        assertTrue(w.says(signOut), "the next notice still stands: ${w.lines()}")
        assertTrue(w.holdsTheFocus(signOut), "and its text has the focus now: ${w.focus}")
    }

    @Test
    fun aPressByAssistiveTechnologyBeforeTheTextHadTheFocusTakesItThere() {
        val (api, editors) = bothOnTheFirstScreen()
        val w = window(api)
        now += 60_000
        w.actUnder(editors, close)
        assertTrue(w.says(editors), "the notice still stands: ${w.lines()}")
        assertTrue(w.holdsTheFocus(editors), "and its text has the focus now: ${w.focus}")
        w.actUnder(editors, close)
        assertTrue(w.says(editors), "a second press right after it closes nothing: ${w.lines()}")
        now += 1_000
        w.actUnder(editors, close)
        assertFalse(w.says(editors), "a second later one closes it: ${w.lines()}")
        assertTrue(w.says(signOut), "and the other one still stands: ${w.lines()}")
    }

    @Test
    fun aClickCountsOnceTheCloseStoodInItsPlaceForASecond() {
        val (api, editors) = bothOnTheFirstScreen()
        val w = window(api)
        now += 200
        w.clickUnder(editors, close)
        assertTrue(w.says(editors), "a click 200 ms after the notices came up leaves the first one: ${w.lines()}")
        now += 1_000
        w.clickUnder(editors, close)
        assertFalse(w.says(editors), "a second later a click closes it: ${w.lines()}")
        assertTrue(w.says(signOut), "and only that one: ${w.lines()}")
        w.clickUnder(signOut, close)
        assertTrue(w.says(signOut), "the next one has only just moved up there: ${w.lines()}")
        now += 1_000
        w.clickUnder(signOut, close)
        assertFalse(w.says(signOut), "a second later a click closes it: ${w.lines()}")
    }

    /** A click counts from the moment the mouse's button goes down. */
    @Test
    fun aClickThatBeganTooEarlyLeavesTheNoticeHoweverLongItLasts() {
        val (api, editors) = bothOnTheFirstScreen()
        val w = window(api)
        now += 200
        w.slowClickUnder(editors, close) { now += 5_000 }
        assertTrue(w.says(editors), "the notice still stands: ${w.lines()}")
        now += 1_000
        w.clickUnder(editors, close)
        assertFalse(w.says(editors), "a second later a click closes it: ${w.lines()}")
    }

    /** The Close can lie under the pointer as a click brings the app's window to the front. */
    @Test
    fun theClickThatBringsTheWindowToTheFrontClosesNothing() {
        val (api, editors) = bothOnTheFirstScreen()
        val w = window(api)
        now += 60_000
        w.inFront(false)
        now += 60_000
        w.clickFromBehindUnder(editors, close)
        assertTrue(w.says(editors), "the notice still stands: ${w.lines()}")
        now += 1_000
        w.clickUnder(editors, close)
        assertFalse(w.says(editors), "a second later a click closes it: ${w.lines()}")
    }

    @Test
    fun itsWordsStartWhereThoseOfTheOtherNoticesDo() {
        val api = FakeScenes.desktopAt(FakeScene.FIRST_RUN)
        api.script.signOutNotConfirmedOnFirstScreen()
        assertTrue(api.script.leftRecoveryAnswered(LateRecoveryResult.REFUSED), "rig: a recovery comes to its end")
        val other = UiText.of(assertNotNull(first(api).lateRecovery, "rig: the first screen says so").line).shown()
        val w = window(api)
        assertEquals(w.place(other).left, w.place(signOut).left, "at the same edge")
    }

    // ---- the lock screen ----

    private fun lockedWithTheNotice(): FakeDesktopAppApi {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        api.script.signOutNotConfirmedOnLockScreen()
        assertTrue(assertNotNull(api.snapshot.locked, "rig: locked").signOutNotConfirmed, "rig: the lock screen says that a sign-out wasn't confirmed")
        return api
    }

    @Test
    fun theLockScreenSaysTheNoticeFirstAndItsCloseTakesIt() {
        val api = lockedWithTheNotice()
        val w = window(api)
        assertEquals(listOf(signOut, close), w.lines().take(2), "above everything of its own")
        now += 1_000
        w.clickUnder(signOut, close)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "still locked")
        assertFalse(assertNotNull(api.snapshot.locked).signOutNotConfirmed, "the shared code says it no more")
        assertFalse(w.says(signOut) || w.says(close), "nor does the lock screen: ${w.lines()}")
    }

    @Test
    fun onTheLockScreenTheNoticeTakesTheFocusOnceAsItComesUp() {
        val api = lockedWithTheNotice()
        val w = window(api)
        assertEquals(listOf(signOut), w.focus, "its text took the focus")
        w.lines()
        assertEquals(listOf(signOut), w.focus, "once")
        w.tab()
        assertEquals(listOf(signOut, close), w.focus, "Tab goes on to its Close")
        now += 1_000
        w.enter()
        assertFalse(w.says(signOut), "which closes it: ${w.lines()}")
    }

    /**
     * The vault locks by itself while nobody is at the computer. The notice doesn't take the focus then. The first Tab of
     * whoever comes back goes to it.
     */
    @Test
    fun afterALockThatComesWhileNobodyIsThereTheFirstTabGoesToTheNotice() {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        api.script.signOutNotConfirmedOnLockScreen()
        val m = model(api)
        val w = window(api, m = m)
        now += m.autoLockMs()
        m.tick()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "rig: the vault locked by itself")
        assertTrue(w.says(signOut), "the lock screen says the notice: ${w.lines()}")
        assertFalse(signOut in w.focus, "nobody is there, so it didn't take the focus: ${w.focus}")
        now += 60_000
        w.tab()
        assertEquals(signOut, w.focus.last(), "the first Tab goes to its text")
        w.tab()
        w.enter()
        assertFalse(w.says(signOut), "and its Close takes it: ${w.lines()}")
    }

    @Test
    fun aNoticeThatCameUpBehindAnotherWindowTakesTheFocusAsItsOwnComesToTheFront() {
        val api = lockedWithTheNotice()
        val w = window(api, inFront = false)
        assertEquals(emptyList(), w.focus, "nothing takes the focus while another window is in front")
        now += 600_000
        w.inFront(true)
        assertEquals(listOf(signOut), w.focus, "the notice takes it now")
        w.clickUnder(signOut, close)
        assertTrue(w.says(signOut), "and its Close's second begins now: ${w.lines()}")
        w.inFront(false)
        w.inFront(true)
        assertEquals(listOf(signOut), w.focus.filter { it == signOut }, "it takes the focus once")
    }

    @Test
    fun aClickOnTheLockScreenCountsOnceTheCloseStoodThereForASecond() {
        val api = lockedWithTheNotice()
        val w = window(api)
        assertTrue(w.says(signOut), "the lock screen says the notice: ${w.lines()}")
        now += 200
        w.clickUnder(signOut, close)
        assertTrue(w.says(signOut), "a click 200 ms after the lock screen came up leaves the notice: ${w.lines()}")
        now += 1_000
        w.clickUnder(signOut, close)
        assertFalse(w.says(signOut), "a second later a click closes it: ${w.lines()}")
    }

    // ---- a dialog or a menu goes ----

    private val stay = UiText.ph(Placeholder.STAY_SIGNED_IN).shown()

    /** The lock screen with the notice, and over it the question of its "Sign out". Both have stood there for a minute. */
    private fun theQuestionOverTheNotice(): OnlyTellingWindow {
        val w = window(lockedWithTheNotice())
        assertTrue(w.says(signOut), "the lock screen says the notice: ${w.lines()}")
        w.click(UiText.ph(Placeholder.SIGN_OUT).shown())
        assertTrue(w.says(stay), "rig: the question stands over it: ${w.lines()}")
        now += 60_000
        return w
    }

    /** A click right after a dialog is gone closes nothing. One a second later closes the notice. */
    @Test
    fun aDialogThatGoesStartsTheSecondAgain() {
        val w = theQuestionOverTheNotice()
        w.click(stay)
        assertFalse(w.says(stay), "rig: the question is gone: ${w.lines()}")
        w.clickUnder(signOut, close)
        assertTrue(w.says(signOut), "the notice still stands: ${w.lines()}")
        now += 1_000
        w.clickUnder(signOut, close)
        assertFalse(w.says(signOut), "a second later a click closes it: ${w.lines()}")
    }

    @Test
    fun aPressByAssistiveTechnologyRightAfterADialogClosesNothingEither() {
        val w = theQuestionOverTheNotice()
        assertTrue(signOut in w.focus, "rig: the notice's text has had the focus: ${w.focus}")
        w.click(stay)
        w.actUnder(signOut, close)
        assertTrue(w.says(signOut), "the notice still stands: ${w.lines()}")
        now += 1_000
        w.actUnder(signOut, close)
        assertFalse(w.says(signOut), "a second later such a press closes it: ${w.lines()}")
    }

    /** The same after a menu of the menu bar, which can lie over the top of the page. */
    @Test
    fun aMenuThatGoesStartsTheSecondAgain() {
        val w = window(lockedWithTheNotice())
        assertTrue(w.says(signOut), "the lock screen says the notice: ${w.lines()}")
        now += 60_000
        w.aMenuOpensAndGoes()
        w.clickUnder(signOut, close)
        assertTrue(w.says(signOut), "the notice still stands: ${w.lines()}")
        now += 1_000
        w.clickUnder(signOut, close)
        assertFalse(w.says(signOut), "a second later a click closes it: ${w.lines()}")
    }

    /** The dialog can have lain over any Close on the page, so each one waits its second again. */
    @Test
    fun onTheFirstScreenADialogThatGoesStartsTheSecondOfEachClose() {
        val (api, editors) = bothOnTheFirstScreen()
        val m = model(api)
        var about by mutableStateOf(false)
        val w = OnlyTellingWindow {
            TrustApp(m, null, "log")
            if (about) AboutDialog(null, null, "log") {}
        }.also { windows += it }
        val closes = listOf(editors, close, signOut, close)
        assertEquals(closes, w.lines().filter { it in closes }, "each notice stands with its own Close")
        about = true
        assertTrue(w.says("About andvari"), "rig: a dialog stands over them: ${w.lines()}")
        now += 60_000
        about = false
        assertEquals(closes, w.lines().filter { it in closes }, "rig: the dialog is gone")
        w.clickUnder(signOut, close)
        w.clickUnder(editors, close)
        assertTrue(w.says(signOut) && w.says(editors), "both still stand: ${w.lines()}")
        closesEachASecondLater(w, editors)
    }

    /** A second later a click closes the sign-out's notice. The editor's Close moves then, and waits a second there. */
    private fun closesEachASecondLater(w: OnlyTellingWindow, editors: String) {
        now += 1_000
        w.clickUnder(signOut, close)
        assertFalse(w.says(signOut), "a second later a click closes the sign-out's: ${w.lines()}")
        assertTrue(w.says(editors), "the editor's stands: ${w.lines()}")
        now += 1_000
        w.clickUnder(editors, close)
        assertFalse(w.says(editors), "and after another second the editor's: ${w.lines()}")
    }

    // ---- the pointer comes back into the window ----

    /** Something of another program can cover the Close and go again while the window stays in front. */
    @Test
    fun aPointerThatComesBackIntoTheWindowStartsTheSecondAgain() {
        val w = window(lockedWithTheNotice())
        assertTrue(w.says(signOut), "the lock screen says the notice: ${w.lines()}")
        now += 60_000
        w.thePointerLeavesAndComesBack()
        w.clickUnder(signOut, close)
        assertTrue(w.says(signOut), "the notice still stands: ${w.lines()}")
        now += 1_000
        w.clickUnder(signOut, close)
        assertFalse(w.says(signOut), "a second later a click closes it: ${w.lines()}")
    }

    @Test
    fun onTheFirstScreenAPointerThatComesBackStartsTheSecondOfEachClose() {
        val (api, editors) = bothOnTheFirstScreen()
        val w = window(api)
        val closes = listOf(editors, close, signOut, close)
        assertEquals(closes, w.lines().filter { it in closes }, "each notice stands with its own Close")
        now += 60_000
        w.thePointerLeavesAndComesBack()
        w.clickUnder(signOut, close)
        w.clickUnder(editors, close)
        assertTrue(w.says(signOut) && w.says(editors), "both still stand: ${w.lines()}")
        closesEachASecondLater(w, editors)
    }

    /** The field's own menu opens at the pointer, inside the field. With all four entries it's 136 dp high. */
    @Test
    fun theMenuOfThePasswordFieldCannotLieOverTheClose() {
        val w = window(lockedWithTheNotice())
        assertTrue(w.says(signOut), "the lock screen says the notice: ${w.lines()}")
        val between = w.placeOfThePasswordField().top - w.place(close).bottom
        assertTrue(between >= 136f + 12f, "the field begins far enough under the Close: $between")
    }

    // ---- the focus on the lock screen ----

    /** The line after five wrong answers takes the focus as it comes up, where nothing stands above it. */
    @Test
    fun theLineAfterFiveWrongAnswersLeavesTheFocusWithTheNotice() {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        api.script.signOutNotConfirmedOnLockScreen()
        val m = model(api)
        api.useSecret("item-1", SecretUse.SHOW) {}
        repeat(5) {
            m.answerAsk("pw-bad".toCharArray())
            m.onSnapshot(api.snapshot)
        }
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, api.snapshot.askNotice, "rig: five wrong answers locked the vault")
        val fiveWrong = assertNotNull(askNoticeLine(api.snapshot.askNotice)).shown()
        val w = OnlyTellingWindow { TrustApp(m, null, "log") }.also { windows += it }
        assertTrue(w.says(signOut) && w.says(fiveWrong), "the lock screen says both: ${w.lines()}")
        assertEquals(listOf(signOut), w.focus, "the notice took the focus, and the line below it didn't")
    }

    private fun leavesThePasswordFieldItsFocus(typed: String) {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val w = window(api)
        w.typesThePassword(typed)
        api.script.signOutNotConfirmedOnLockScreen()
        assertTrue(w.says(signOut), "the notice came up: ${w.lines()}")
        assertFalse(signOut in w.focus, "it didn't take the focus: ${w.focus}")
        assertTrue(w.thePasswordFieldHoldsTheFocus(), "the password field still has it")
    }

    @Test
    fun aNoticeThatComesUpWhileThePasswordIsTypedLeavesTheFocusThere() = leavesThePasswordFieldItsFocus("p")

    /** The person has gone to the field and is about to type: the first keys would go nowhere otherwise. */
    @Test
    fun aNoticeThatComesUpBeforeTheFirstKeyOfThePasswordLeavesTheFocusThere() = leavesThePasswordFieldItsFocus("")

    @Test
    fun onTheLockScreenItsWordsFillTheColumn() {
        val w = window(lockedWithTheNotice())
        assertTrue(w.says(signOut), "the lock screen says the notice: ${w.lines()}")
        assertEquals(TRUST_AUTH_MAX_WIDTH.value - 2 * 28f, w.place(signOut).width, "from one margin to the other")
    }

    @Test
    fun aLockScreenWithoutItSaysNothingOfIt() {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val w = window(api)
        assertNull(w.lines().firstOrNull { it == signOut || it == close }, "nothing to close: ${w.lines()}")
        assertEquals(emptyList(), w.focus, "and nothing takes the focus")
    }
}
