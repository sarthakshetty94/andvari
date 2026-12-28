package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Another window is in front of the app, whose lock screen says a notice that nothing says again ([OnlyTelling]). A click on the
 * notice's Close brings the app to the front. That click closes nothing, also where nothing is drawn before it is over.
 */
class ANoticesCloseWaitsForTheWindowTest {
    private val close = UiText.ph(Placeholder.DISMISS).shown()
    private val notice = UiText.ph(Placeholder.NOTICE_SIGN_OUT_NOT_CONFIRMED).shown()

    /** The time by the clock of the app's model. */
    private var now = 0L
    private var window: OnlyTellingWindow? = null

    @AfterTest
    fun leave() {
        window?.close()
    }

    /** The lock screen with its notice, which has had the focus. For five seconds now, another window has been in front. */
    private fun behind(): OnlyTellingWindow {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        api.script.signOutNotConfirmedOnLockScreen()
        val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { now }).also { it.onSnapshot(api.snapshot) }
        val w = OnlyTellingWindow { TrustApp(model, null, "log") }.also { window = it }
        assertTrue(w.says(notice), "bed: it says the notice: ${w.lines()}")
        if (notice !in w.focus) w.tabBackTo(notice)
        w.inFront(false)
        now += 5_000
        return w
    }

    private fun OnlyTellingWindow.says(text: String): Boolean = text in lines()

    private fun assertTheClickThatBringsItThereClosesNothing(heard: OnlyTellingWindow.InFront) {
        val w = behind()
        val at = w.place(close).center
        w.clicksItToTheFront(at, heard)
        assertTrue(w.says(notice), "the click that brings the window to the front closes nothing: ${w.lines()}")
        now += 1_000
        w.clicksAt(at)
        assertFalse(w.says(notice), "a second later a click closes it: ${w.lines()}")
    }

    @Test
    fun theWindowHearsOfItBeforeTheClick() = assertTheClickThatBringsItThereClosesNothing(OnlyTellingWindow.InFront.BEFORE_THE_CLICK)

    @Test
    fun theWindowHearsOfItWhileTheButtonIsDown() = assertTheClickThatBringsItThereClosesNothing(OnlyTellingWindow.InFront.WHILE_THE_BUTTON_IS_DOWN)

    @Test
    fun theWindowHearsOfItAfterTheClick() = assertTheClickThatBringsItThereClosesNothing(OnlyTellingWindow.InFront.AFTER_THE_CLICK)

    /** Assistive technology can act on a window that lies behind another one. */
    @Test
    fun behindAnotherWindowNothingClosesIt() {
        val w = behind()
        w.actUnder(notice, close)
        assertTrue(w.says(notice), "a press on its Close closes nothing while another window is in front: ${w.lines()}")
        w.inFront(true)
        now += 1_000
        w.actUnder(notice, close)
        assertFalse(w.says(notice), "a second after the window came to the front it does: ${w.lines()}")
    }
}
