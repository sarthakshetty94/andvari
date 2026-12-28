package io.silencelen.andvari.desktop.trust

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The questions whose yes deletes this computer's copy stand in a window over the page. Their yes does nothing until it has
 * stood in its place for a second, with the window in front, and neither Enter nor Space gives it as the question comes up. A key
 * or assistive technology gives it only once the keyboard's focus was on each line of the question. The way out counts at once.
 */
class CopyQuestionsWaitForTheirYesTest {
    private val windows = ArrayList<AppInAWindow>()

    @AfterTest
    fun leave() = windows.forEach { it.window.close() }

    private fun words(p: Placeholder): String = UiText.ph(p).shown()
    private fun words(k: CopyKey): String = UiText.of(k).shown()

    private fun enters(question: QuestionInAWindow): AppInAWindow = question.app.also {
        windows += it
        question.leads(it)
    }

    /** The question comes up now. */
    private fun AppInAWindow.brings(question: QuestionInAWindow) {
        later(5_000)
        question.opens(this)
        button(question.yes, inTheDialog = true)
    }

    private fun assertItsYesWaits(question: QuestionInAWindow) {
        val app = enters(question)
        app.brings(question)
        app.later(200)
        app.clicksNow(question.yes, inTheDialog = true)
        assertEquals(0, question.done(app), "200 ms after the question came up, its yes does nothing")
        app.later(1_000)
        app.clicksNow(question.yes, inTheDialog = true)
        assertEquals(1, question.done(app), "at 1,200 ms it counts, once")
    }

    private fun assertNoKeyConfirms(question: QuestionInAWindow) {
        val app = enters(question)
        app.brings(question)
        for (at in listOf(0L, 2_000L)) {
            app.later(at)
            app.window.enter()
            app.window.space()
            assertEquals(0, question.done(app), "Enter and then Space, $at ms after the question came up, confirm nothing")
        }
    }

    private fun assertItsWayOutCountsAtOnce(question: QuestionInAWindow) {
        val app = enters(question)
        app.brings(question)
        val drawn = app.window.lines().count { it == question.yes }
        app.clicksNow(question.no, inTheDialog = true)
        assertTrue(app.window.lines().count { it == question.yes } < drawn, "the way out closes the question, as soon as it came up")
        assertEquals(0, question.done(app), "and nothing was done")
    }

    // ---- its yes does nothing until it has stood there for a second ----

    @Test
    fun forgettingTheServerWaits() = assertItsYesWaits(CopyQuestionsInAWindow.forgettingTheServer())

    @Test
    fun forgettingTheServerAndTheVaultsKeptHereWaits() = assertItsYesWaits(CopyQuestionsInAWindow.forgettingTheServerAndTheVaultsKeptHere())

    @Test
    fun forgettingTheOtherServerWaits() = assertItsYesWaits(CopyQuestionsInAWindow.forgettingTheOtherServer())

    @Test
    fun signingOutWaits() = assertItsYesWaits(CopyQuestionsInAWindow.signingOut())

    @Test
    fun signingOutOverChangesNotSentWaits() = assertItsYesWaits(CopyQuestionsInAWindow.signingOutOverChangesNotSent())

    @Test
    fun deletingACopyThatCantBeOpenedWaits() = assertItsYesWaits(CopyQuestionsInAWindow.deletingACopyThatCantBeOpened())

    @Test
    fun switchingServersWaits() = assertItsYesWaits(CopyQuestionsInAWindow.switchingServers())

    @Test
    fun switchingServersOverChangesNotSentWaits() = assertItsYesWaits(CopyQuestionsInAWindow.switchingServersOverChangesNotSent())

    @Test
    fun turningOffKeepingWaits() = assertItsYesWaits(CopyQuestionsInAWindow.turningOffKeeping())

    // ---- no key confirms it as it comes up ----

    @Test
    fun forgettingTheServerTakesNoKey() = assertNoKeyConfirms(CopyQuestionsInAWindow.forgettingTheServer())

    @Test
    fun forgettingTheServerAndTheVaultsKeptHereTakesNoKey() = assertNoKeyConfirms(CopyQuestionsInAWindow.forgettingTheServerAndTheVaultsKeptHere())

    @Test
    fun forgettingTheOtherServerTakesNoKey() = assertNoKeyConfirms(CopyQuestionsInAWindow.forgettingTheOtherServer())

    @Test
    fun signingOutTakesNoKey() = assertNoKeyConfirms(CopyQuestionsInAWindow.signingOut())

    @Test
    fun signingOutOverChangesNotSentTakesNoKey() = assertNoKeyConfirms(CopyQuestionsInAWindow.signingOutOverChangesNotSent())

    @Test
    fun deletingACopyThatCantBeOpenedTakesNoKey() = assertNoKeyConfirms(CopyQuestionsInAWindow.deletingACopyThatCantBeOpened())

    @Test
    fun switchingServersTakesNoKey() = assertNoKeyConfirms(CopyQuestionsInAWindow.switchingServers())

    @Test
    fun switchingServersOverChangesNotSentTakesNoKey() = assertNoKeyConfirms(CopyQuestionsInAWindow.switchingServersOverChangesNotSent())

    @Test
    fun turningOffKeepingTakesNoKey() = assertNoKeyConfirms(CopyQuestionsInAWindow.turningOffKeeping())

    // ---- for a key and for assistive technology, its lines come first ----

    /** The focus goes to the yes from the question's end, so it hasn't been on a line yet. */
    private fun assertItsLinesComeFirst(question: QuestionInAWindow) {
        val app = enters(question)
        app.brings(question)
        app.later(5_000)
        app.window.tabBackTo(question.yes)
        app.window.enter()
        assertEquals(0, question.done(app), "Enter on its yes confirms nothing before the focus was on its lines")
        val first = app.window.linesOfTheDialog().firstOrNull()
        assertEquals(first?.let(::withoutBreakMarks), app.window.focus.last().let(::withoutBreakMarks), "it brings the focus to the first of them")
        app.window.tabTo(question.yes)
        app.later(5_000)
        app.window.enter()
        assertEquals(1, question.done(app), "once the focus was on each of them, Enter counts, once")
    }

    @Test
    fun forgettingTheServerLeadsToItsLinesFirst() = assertItsLinesComeFirst(CopyQuestionsInAWindow.forgettingTheServer())

    @Test
    fun forgettingTheServerAndTheVaultsKeptHereLeadsToItsLinesFirst() = assertItsLinesComeFirst(CopyQuestionsInAWindow.forgettingTheServerAndTheVaultsKeptHere())

    @Test
    fun forgettingTheOtherServerLeadsToItsLinesFirst() = assertItsLinesComeFirst(CopyQuestionsInAWindow.forgettingTheOtherServer())

    @Test
    fun signingOutLeadsToItsLinesFirst() = assertItsLinesComeFirst(CopyQuestionsInAWindow.signingOut())

    @Test
    fun signingOutOverChangesNotSentLeadsToItsLinesFirst() = assertItsLinesComeFirst(CopyQuestionsInAWindow.signingOutOverChangesNotSent())

    @Test
    fun deletingACopyThatCantBeOpenedLeadsToItsLinesFirst() = assertItsLinesComeFirst(CopyQuestionsInAWindow.deletingACopyThatCantBeOpened())

    @Test
    fun switchingServersLeadsToItsLinesFirst() = assertItsLinesComeFirst(CopyQuestionsInAWindow.switchingServers())

    @Test
    fun switchingServersOverChangesNotSentLeadsToItsLinesFirst() = assertItsLinesComeFirst(CopyQuestionsInAWindow.switchingServersOverChangesNotSent())

    @Test
    fun turningOffKeepingLeadsToItsLinesFirst() = assertItsLinesComeFirst(CopyQuestionsInAWindow.turningOffKeeping())

    /** This question says one line, its title. */
    @Test
    fun twoQuickPressesByAssistiveTechnologyConfirmNothing() {
        val question = CopyQuestionsInAWindow.signingOut()
        val app = enters(question)
        app.brings(question)
        app.later(5_000)
        app.window.acts(question.yes, inTheDialog = true)
        assertEquals(0, question.done(app), "a press by assistive technology confirms nothing before the focus was on that line")
        app.window.acts(question.yes, inTheDialog = true)
        assertEquals(0, question.done(app), "and neither does another one right after it")
        app.later(1_000)
        app.window.acts(question.yes, inTheDialog = true)
        assertEquals(1, question.done(app), "a second later it counts, once")
    }

    // ---- the way out counts at once ----

    @Test
    fun forgettingTheServerIsLeftAtOnce() = assertItsWayOutCountsAtOnce(CopyQuestionsInAWindow.forgettingTheServer())

    @Test
    fun forgettingTheServerAndTheVaultsKeptHereIsLeftAtOnce() = assertItsWayOutCountsAtOnce(CopyQuestionsInAWindow.forgettingTheServerAndTheVaultsKeptHere())

    @Test
    fun forgettingTheOtherServerIsLeftAtOnce() = assertItsWayOutCountsAtOnce(CopyQuestionsInAWindow.forgettingTheOtherServer())

    @Test
    fun signingOutIsLeftAtOnce() = assertItsWayOutCountsAtOnce(CopyQuestionsInAWindow.signingOut())

    @Test
    fun signingOutOverChangesNotSentIsLeftAtOnce() = assertItsWayOutCountsAtOnce(CopyQuestionsInAWindow.signingOutOverChangesNotSent())

    @Test
    fun deletingACopyThatCantBeOpenedIsLeftAtOnce() = assertItsWayOutCountsAtOnce(CopyQuestionsInAWindow.deletingACopyThatCantBeOpened())

    @Test
    fun switchingServersIsLeftAtOnce() = assertItsWayOutCountsAtOnce(CopyQuestionsInAWindow.switchingServers())

    @Test
    fun switchingServersOverChangesNotSentIsLeftAtOnce() = assertItsWayOutCountsAtOnce(CopyQuestionsInAWindow.switchingServersOverChangesNotSent())

    @Test
    fun turningOffKeepingIsLeftAtOnce() = assertItsWayOutCountsAtOnce(CopyQuestionsInAWindow.turningOffKeeping())

    // ---- one question after another ----

    /** Over a change that was never sent, "Sign out" brings up a second question, whose yes stands in its place. */
    @Test
    fun twoQuickClicksOnSignOutAnswerOnlyTheFirstQuestion() {
        val firstYes = words(Placeholder.SIGN_OUT)
        val measured = CopyQuestionsInAWindow.signingOutOverChangesNotSent()
        val page = enters(measured)
        val before = page.button(firstYes, inTheDialog = true)
        page.later(5_000)
        page.window.clicksAt(before.center)
        val both = before.intersect(page.button(measured.yes, inTheDialog = true))
        assertTrue(both.width > 8f && both.height > 4f, "bed: the second question's yes stands where the first one's stood: $before, $both")

        val question = CopyQuestionsInAWindow.signingOutOverChangesNotSent()
        val app = enters(question)
        app.later(5_000)
        app.window.clicksAt(both.center)
        app.button(question.yes, inTheDialog = true)
        app.later(200)
        app.window.clicksAt(both.center)
        assertEquals(0, question.done(app), "the second click, 200 ms after the first, does nothing")
        app.later(1_000)
        app.window.clicksAt(both.center)
        assertEquals(1, question.done(app), "a click 1.2 s after the second question came up counts, once")
    }

    // ---- what makes the second begin again ----

    /** [press] finds a yes that waits, on show in [app]. [done] counts what it has done. */
    private class Stands(val app: AppInAWindow, val press: AppInAWindow.() -> Rect, val done: AppInAWindow.() -> Int)

    /** The question whether to sign out, with nothing else to say. */
    private fun signingOut(): Stands {
        val question = CopyQuestionsInAWindow.signingOut()
        val app = enters(question)
        app.brings(question)
        return Stands(app, { button(question.yes, inTheDialog = true) }, question.done)
    }

    private fun assertItWaitsAgain(stands: Stands, goes: AppInAWindow.() -> Unit) {
        val app = stands.app
        stands.press(app)
        app.later(5_000)
        app.goes()
        app.window.clicksAt(stands.press(app).center)
        assertEquals(0, stands.done(app), "a click right then does nothing")
        app.later(1_000)
        app.window.clicksAt(stands.press(app).center)
        assertEquals(1, stands.done(app), "a second later it counts, once")
    }

    @Test
    fun theMousesPointerComesIn() = assertItWaitsAgain(signingOut()) { window.thePointerComesFromOutside() }

    @Test
    fun theWindowComesToTheFront() = assertItWaitsAgain(signingOut()) {
        window.inFront(false)
        window.inFront(true)
    }

    @Test
    fun aMenuOfTheMenuBarGoes() = assertItWaitsAgain(signingOut()) { window.aMenuOpensAndGoes() }

    /** The window is made lower. The question stands in its middle, so its yes moves. */
    @Test
    fun theQuestionMoves() = assertItWaitsAgain(signingOut()) {
        val signOut = words(Placeholder.SIGN_OUT)
        val before = button(signOut, inTheDialog = true)
        window.becomesLower(400)
        assertTrue(button(signOut, inTheDialog = true).top < before.top, "bed: its yes stands elsewhere now")
    }

    /** While the question stands there, the account's notes come to hold something that the sign-out deletes. */
    @Test
    fun theQuestionSaysAnotherLine() {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val question = CopyQuestionsInAWindow.signingOut(api)
        val app = enters(question)
        app.brings(question)
        val line = words(CopyKey.UNTOLD_NOT_SAVED)
        assertTrue(line !in app.window.lines(), "bed: the question doesn't say it yet")
        assertItWaitsAgain(Stands(app, { button(question.yes, inTheDialog = true) }, question.done)) {
            api.script.untoldAtSignOut = setOf(CopyKey.UNTOLD_NOT_SAVED)
            api.script.changed()
            window.lines()
            assertTrue(line in window.lines(), "bed: now it does")
        }
    }

    private val forget = words(CopyKey.FORGET_THIS_SERVER)
    private val leaves = words(Placeholder.EDITOR_DISCARD_TITLE)

    /** An item editor holds work that isn't saved. The yes of "Forget this server" then brings up the editor's own question. */
    private fun forgettingOverAnEditor(): AppInAWindow {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        assertNotNull(api.fakeContent, "bed: the vault is open").seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "")
        val app = AppInAWindow(api).also { windows += it }
        app.clicks("Bank")
        app.clicks(words(Placeholder.ITEM_EDIT_BUTTON))
        app.window.typesThePassword("pw-2")
        api.script.cardForked()
        app.clicks(forget)
        app.later(5_000)
        app.clicksNow(forget, inTheDialog = true)
        assertTrue(leaves in app.window.lines(), "bed: the editor asks first: ${app.window.lines()}")
        return app
    }

    /** "Keep editing" takes the editor's question away again, by the keyboard, and the mouse's pointer stays where it is. */
    @Test
    fun theEditorsQuestionOverItGoes() {
        val app = forgettingOverAnEditor()
        val stands = Stands(app, { button(forget, inTheDialog = true) }) { if (leaves in window.lines()) 1 else 0 }
        app.later(5_000)
        app.window.tab()
        assertEquals(words(Placeholder.EDITOR_KEEP_EDITING), app.window.focus.lastOrNull(), "rig: Tab comes to the way out")
        app.window.enter()
        assertEquals(0, stands.done(app), "bed: the editor's question is gone")
        app.window.clicksAt(stands.press(app).center)
        assertEquals(0, stands.done(app), "a click right then does nothing")
        app.later(1_000)
        app.window.clicksAt(stands.press(app).center)
        assertEquals(1, stands.done(app), "a second later it counts: the editor asks again")
    }

    private fun AppInAWindow.forgets(): Int = count("forgetServer", "forgetServerConfirmed")

    /** The same question: its "Leave" throws what was typed away, and the server is forgotten then. */
    @Test
    fun aClickRightAfterTheYesDoesNotLeaveTheEditor() {
        val app = forgettingOverAnEditor()
        val leave = words(Placeholder.EDITOR_DISCARD)
        app.later(200)
        app.clicksNow(leave, inTheDialog = true)
        assertTrue(leaves in app.window.lines(), "a click on \"$leave\" 200 ms after the yes does nothing: ${app.window.lines()}")
        assertEquals(0, app.forgets(), "and nothing is forgotten")
        app.later(1_000)
        app.clicksNow(leave, inTheDialog = true)
        assertTrue(leaves !in app.window.lines(), "a second later it counts: ${app.window.lines()}")
        assertEquals(1, app.forgets(), "and the server is forgotten, once")
    }

    @Test
    fun keepEditingCountsAtOnceThere() {
        val app = forgettingOverAnEditor()
        app.clicksNow(words(Placeholder.EDITOR_KEEP_EDITING), inTheDialog = true)
        assertTrue(leaves !in app.window.lines(), "the editor's question is gone: ${app.window.lines()}")
        app.clicksNow(words(CopyKey.CANCEL), inTheDialog = true)
        assertEquals(1, app.window.buttons(words(Placeholder.ITEM_SAVE)).size, "the editor is still open")
        assertEquals(0, app.forgets(), "and nothing is forgotten")
    }

    /** With nothing over it, the yes counts at the first click. */
    @Test
    fun nothingWentFromOverIt() {
        val stands = signingOut()
        stands.app.later(5_000)
        stands.app.window.clicksAt(stands.press(stands.app).center)
        assertEquals(1, stands.done(stands.app), "a click after five seconds counts")
    }

    // ---- the window comes to the front ----

    /** Another window is in front. A click on the yes brings this one there, and nothing is drawn before the click is over. */
    private fun assertTheClickThatBringsItThereConfirmsNothing(heard: OnlyTellingWindow.InFront) {
        val stands = signingOut()
        val app = stands.app
        val yes = stands.press(app).center
        app.later(5_000)
        app.window.inFront(false)
        app.window.clicksItToTheFront(yes, heard)
        assertEquals(0, stands.done(app), "the click that brings the window to the front confirms nothing")
        app.later(1_000)
        app.window.clicksAt(yes)
        assertEquals(1, stands.done(app), "a second later a click counts, once")
    }

    @Test
    fun theWindowHearsOfItBeforeTheClick() = assertTheClickThatBringsItThereConfirmsNothing(OnlyTellingWindow.InFront.BEFORE_THE_CLICK)

    @Test
    fun theWindowHearsOfItWhileTheButtonIsDown() = assertTheClickThatBringsItThereConfirmsNothing(OnlyTellingWindow.InFront.WHILE_THE_BUTTON_IS_DOWN)

    @Test
    fun theWindowHearsOfItAfterTheClick() = assertTheClickThatBringsItThereConfirmsNothing(OnlyTellingWindow.InFront.AFTER_THE_CLICK)

    /** Assistive technology can act on a window that lies behind another one. */
    @Test
    fun behindAnotherWindowNothingConfirms() {
        val question = CopyQuestionsInAWindow.signingOut()
        val app = enters(question)
        app.brings(question)
        app.window.tabTo(question.yes)
        app.window.inFront(false)
        app.later(5_000)
        app.window.acts(question.yes, inTheDialog = true)
        assertEquals(0, question.done(app), "a press on it confirms nothing while another window is in front")
        app.window.inFront(true)
        app.later(1_000)
        app.window.acts(question.yes, inTheDialog = true)
        assertEquals(1, question.done(app), "a second after the window came to the front it counts, once")
    }

    // ---- presses that follow each other ----

    /** A person clicks on and on where the yes has just come up. */
    @Test
    fun clicksThatFollowEachOtherConfirmNothing() {
        val stands = signingOut()
        val app = stands.app
        val yes = stands.press(app).center
        for (ms in 0..1_500 step 300) {
            app.window.clicksAt(yes)
            assertEquals(0, stands.done(app), "a click every 300 ms confirms nothing, also $ms ms after the question came up")
            app.later(300)
        }
        app.later(700)
        app.window.clicksAt(yes)
        assertEquals(1, stands.done(app), "a second after the last of them one counts, once")
    }

    /** The same with Enter, once the focus was on the question's one line. */
    @Test
    fun keysThatFollowEachOtherConfirmNothing() {
        val question = CopyQuestionsInAWindow.signingOut()
        val app = enters(question)
        app.brings(question)
        app.window.tabTo(question.yes)
        for (ms in 0..1_500 step 300) {
            app.window.enter()
            assertEquals(0, question.done(app), "Enter every 300 ms confirms nothing, also $ms ms after the question came up")
            app.later(300)
        }
        app.later(700)
        app.window.enter()
        assertEquals(1, question.done(app), "a second after the last of them one counts, once")
    }

    /** The mouse's button goes down on the yes too early, and goes up beside it. So no click comes of it. */
    @Test
    fun aButtonThatGoesDownTooEarlyStartsTheSecondAgain() {
        val stands = signingOut()
        val app = stands.app
        val yes = stands.press(app)
        app.later(900)
        app.window.theButtonGoesDownAt(yes.center)
        app.window.theButtonGoesUpAt(Offset(yes.center.x, yes.top - 20f))
        app.later(900)
        app.window.clicksAt(yes.center)
        assertEquals(0, stands.done(app), "a click 900 ms after that does nothing")
        app.later(1_000)
        app.window.clicksAt(yes.center)
        assertEquals(1, stands.done(app), "a second later one counts, once")
    }

    // ---- when a press counts from ----

    /** The mouse's button is down on the yes, since before the second was over. */
    @Test
    fun aKeyCountsFromItsOwnMoment() {
        val question = CopyQuestionsInAWindow.signingOut()
        val app = enters(question)
        app.brings(question)
        app.window.tabTo(question.yes)
        app.later(500)
        app.window.theButtonGoesDownAt(app.button(question.yes, inTheDialog = true).center)
        app.later(400)
        app.window.enter()
        assertEquals(0, question.done(app), "Enter at 900 ms confirms nothing")
        app.later(1_000)
        app.window.enter()
        assertEquals(1, question.done(app), "a second later Enter counts, once")
    }

    /** The question whether to switch, which also says why the last try to switch did nothing. */
    private fun switchingAgain(): Stands {
        val question = CopyQuestionsInAWindow.switchingServers()
        val app = enters(question)
        app.brings(question)
        app.model.say(UiText.Plain(WHY))
        assertTrue(WHY in app.window.lines(), "bed: the question says why: ${app.window.lines()}")
        return Stands(app, { button(question.yes, inTheDialog = true) }, question.done)
    }

    private fun AppInAWindow.saysAnotherReason() {
        model.say(UiText.Plain(ANOTHER))
        window.lines()
        assertTrue(ANOTHER in window.lines(), "bed: another sentence stands in that one's place: ${window.lines()}")
    }

    @Test
    fun anotherSentenceStandsInTheLastOnesPlace() {
        val stands = switchingAgain()
        val before = stands.press(stands.app)
        assertItWaitsAgain(stands) {
            saysAnotherReason()
            assertEquals(before, stands.press(this), "bed: its yes stands where it did")
        }
    }

    /** The mouse's button goes down on the yes, and it goes up once the question says something else. */
    @Test
    fun aClickThatBeganBeforeTheSentenceCameConfirmsNothing() {
        val stands = switchingAgain()
        val app = stands.app
        val yes = stands.press(app).center
        app.later(5_000)
        app.window.theButtonGoesDownAt(yes)
        app.saysAnotherReason()
        app.later(2_000)
        app.window.theButtonGoesUpAt(yes)
        assertEquals(0, stands.done(app), "that click does nothing")
        app.later(1_000)
        app.window.clicksAt(yes)
        assertEquals(1, stands.done(app), "a second later one counts, once")
    }

    // ---- a switch that is on its way ----

    /** The way out of its question does nothing by then, and it is drawn as off. */
    @Test
    fun theWayOutIsOffWhileTheSwitchIsOnItsWay() {
        val api = FakeScenes.desktopAt(FakeScene.OPENED_OTHER_INSTANCE)
        val question = CopyQuestionsInAWindow.switchingServers(api)
        val app = enters(question)
        app.brings(question)
        assertTrue(!app.window.isOff(question.no, inTheDialog = true), "before the switch its way out is on")
        app.later(5_000)
        api.script.holdNext()
        app.clicksNow(question.yes, inTheDialog = true)
        assertTrue(api.snapshot.busy, "bed: the switch is on its way")
        assertTrue(app.window.isOff(question.no, inTheDialog = true), "its way out is off")
        api.script.releaseHold()
    }

    private companion object {
        const val WHY = "The other server didn't answer."
        const val ANOTHER = "The other server is too busy."
    }
}
