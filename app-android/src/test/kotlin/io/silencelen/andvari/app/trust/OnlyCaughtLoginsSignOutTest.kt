package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A sign-out where the logins autofill caught are all that goes with this phone's copy: the first question says how
 * many, and its yes is the whole answer, also where this phone cannot tell how many wait. The switch to another
 * server's invitation asks through the same steps. Where a change not sent goes too, the second question stands, is
 * drawn and signs out. A login caught after the question was put is not covered by its yes: nothing is deleted, and the
 * question is put again with the new count.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class OnlyCaughtLoginsSignOutTest {
    private val pages = ArrayList<AccountEndRig.Page>()

    private val signOut = UiText.ph(Placeholder.SIGN_OUT).shown()
    private val one = UiText.ph(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_ONE).shown()
    private val two = UiText.ph(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_MANY, "2").shown()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() {
        pages.forEach { it.close() }
        AccountEndRig.Caught.forgetTheQueue()
    }

    // ---- the steps ----

    private fun asked(api: FakeAppApi): SignOutAsk = AccountEndRig.model(api).signOutAsk().also { it.open() }

    private fun invitation(s: AppSnapshot): OpenedInvite.OtherInstance =
        assertIs<OpenedInvite.OtherInstance>(s.account?.opened, "rig: another server's invitation is open")

    private fun switching(api: FakeAppApi): SignOutAsk = AccountEndRig.model(api).switchAsk(invitation(api.snapshot)).also { it.open() }

    /** The yes to the first question of [ask] ends it, and the session with it. */
    private fun oneYesEnds(ask: SignOutAsk, api: FakeAppApi) {
        val check = assertNotNull(ask.check, "rig: signed in")
        assertTrue(check.needsConfirmation, "rig: the shared code wants a yes")
        assertNull(check.line, "rig: no line for a second question to say")
        ask.confirm()
        assertEquals(SignOutAsk.Step.CLOSED, ask.step, "the first yes is the whole answer")
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and the session is over")
    }

    @Test
    fun oneYesSignsOutWhereOnlyACaughtLoginGoes() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).one()
        val ask = asked(api)
        assertEquals(1, ask.check?.caughtLoginsWaiting(api.script.caughtQueue), "rig: one login waits for this account")
        oneYesEnds(ask, api)
    }

    @Test
    fun oneYesSignsOutWhereThisPhoneCannotTellHowManyWait() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).cannotBeListed()
        val ask = asked(api)
        assertNull(assertNotNull(ask.check).caughtLoginsWaiting(api.script.caughtQueue), "rig: the count cannot be told")
        oneYesEnds(ask, api)
    }

    @Test
    fun oneYesSwitchesToAnotherServersInvitationWhereOnlyACaughtLoginGoes() {
        val api = AccountEndRig.api(FakeScene.OPENED_OTHER_INSTANCE)
        AccountEndRig.Caught(api).one()
        oneYesEnds(switching(api), api)
    }

    @Test
    fun aChangeNotSentBesideThemStillTakesTheSecondQuestion() {
        for ((what, scene, question) in listOf(
            Triple("the sign-out", FakeScene.VAULTS, ::asked),
            Triple("the switch", FakeScene.OPENED_OTHER_INSTANCE, ::switching),
        )) {
            val api = AccountEndRig.api(scene)
            AccountEndRig.changeNotSent(api)
            AccountEndRig.Caught(api).one()
            val ask = question(api)
            ask.confirm()
            assertEquals(SignOutAsk.Step.SECOND, ask.step, "$what: the second question stands")
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "$what: nothing is deleted yet")
            ask.confirm()
            assertEquals(AppPhase.ENTRY, api.snapshot.phase, "$what: the second yes ends the session")
            // The stand-in's sign-out leaves what waits in the queue, which the next round would find.
            api.script.caughtQueue.clear()
        }
    }

    @Test
    fun vaultsKeptUnderRecentlyRemovedBesideThemStillTakeOneYes() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        api.script.heldCopiesAtSignOut(1)
        AccountEndRig.Caught(api).one()
        val ask = asked(api)
        assertNotNull(ask.check?.heldLine, "rig: the line that counts those vaults stands")
        oneYesEnds(ask, api)
    }

    @Test
    fun onlyMoreThanCaughtLoginsAsksTwice() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).one()
        val ask = asked(api)
        assertFalse(ask.asksTwice, "a caught login alone asks once")
        AccountEndRig.changeNotSent(api)
        ask.refresh()
        assertTrue(ask.asksTwice, "with a change not sent it asks twice")
    }

    @Test
    fun aLoginCaughtAfterTheQuestionPutsItAgainAndThatYesSignsOut() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val ask = asked(api)
        caught.one()
        ask.confirm()
        assertEquals(SignOutAsk.Step.FIRST, ask.step, "the yes did not count the second login: the question is put again")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "and nothing is deleted")
        assertEquals(2, ask.check?.caughtLoginsWaiting(api.script.caughtQueue), "rig: both wait")
        oneYesEnds(ask, api)
    }

    @Test
    fun aLoginCaughtUnderAQuestionThatCountedNonePutsItAgainAndThatYesSignsOut() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val caught = AccountEndRig.Caught(api)
        val ask = asked(api)
        assertFalse(assertNotNull(ask.check).needsConfirmation, "rig: nothing waits as the question opens")
        caught.one()
        ask.confirm()
        assertEquals(SignOutAsk.Step.FIRST, ask.step, "the yes counted no login: the question is put again")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "and nothing is deleted")
        oneYesEnds(ask, api)
    }

    // ---- drawn ----

    private fun signOutPage(api: FakeAppApi): AccountEndRig.Page = AccountEndRig.Page(api) { m, s -> SignOutButton(m, s) }.also { pages += it }

    private fun switchPage(api: FakeAppApi): AccountEndRig.Page = AccountEndRig.Page(api) { m, s ->
        s.account?.opened?.let { OpenedLinkPage(m, s, it) }
    }.also { pages += it }

    /** The line that counts the changes not sent, as the check on show hands it. */
    private fun changesLine(api: FakeAppApi): String = UiText.of(assertNotNull(api.signOutCheck()?.line, "rig: a change waits")).shown()

    @Test
    fun drawnTheQuestionNamesTheLoginAndItsYesSignsOut() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).one()
        val p = signOutPage(api)
        p.press(signOut)
        assertEquals(1, p.questionLines().count { it == one }, "the question names the login, once: ${p.questionLines()}")
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its yes signed out")
        assertEquals(emptyList(), p.questionLines(), "no question is left")
        ComposeLiveness.assertLive("the question's yes")
    }

    @Test
    fun drawnTheSecondQuestionStandsWhereAChangeNotSentGoesToo() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.changeNotSent(api)
        AccountEndRig.Caught(api).one()
        val p = signOutPage(api)
        val changes = changesLine(api)
        p.press(signOut)
        assertEquals(1, p.questionLines().count { it == one }, "the first question names the login: ${p.questionLines()}")
        assertEquals(1, p.questionLines().count { it == changes }, "and the change: ${p.questionLines()}")
        p.answer(signOut)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the first yes signs nobody out")
        val second = UiText.ph(Placeholder.SIGN_OUT_SECOND_CONFIRM).shown()
        assertTrue(second in p.questionLines() && changes in p.questionLines(), "the second question is drawn: ${p.questionLines()}")
        p.answer(UiText.ph(Placeholder.SIGN_OUT_ALL_THE_SAME).shown())
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the second yes signed out")
    }

    @Test
    fun drawnTheSwitchNamesTheLoginAndItsOnePressSwitches() {
        val api = AccountEndRig.api(FakeScene.OPENED_OTHER_INSTANCE)
        AccountEndRig.Caught(api).one()
        val p = switchPage(api)
        val switch = UiText.of(invitation(api.snapshot).switchLabel).shown()
        assertEquals(1, p.pageLines().count { it == one }, "the switch's screen names the login, once: ${p.pageLines()}")
        p.press(switch)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the one press switched")
        assertEquals(emptyList(), p.questionLines(), "no question is left")
        ComposeLiveness.assertLive("the switch")
    }

    @Test
    fun drawnTheSwitchAsksTwiceWhereAChangeNotSentGoesToo() {
        val api = AccountEndRig.api(FakeScene.OPENED_OTHER_INSTANCE)
        AccountEndRig.changeNotSent(api)
        AccountEndRig.Caught(api).one()
        val p = switchPage(api)
        val changes = changesLine(api)
        p.press(UiText.of(invitation(api.snapshot).switchLabel).shown())
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the first press switches nothing")
        val second = UiText.ph(Placeholder.SWITCH_SECOND_CONFIRM).shown()
        assertTrue(second in p.questionLines() && changes in p.questionLines(), "the second question is drawn: ${p.questionLines()}")
        p.answer(UiText.ph(Placeholder.SWITCH_ALL_THE_SAME).shown())
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its yes switched")
    }

    @Test
    fun drawnTheQuestionPutAgainNamesBothLogins() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val p = signOutPage(api)
        p.press(signOut)
        caught.one()
        p.answer(signOut)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the yes did not count the second login: nothing is deleted")
        assertEquals(1, p.questionLines().count { it == two }, "the question stands again and names both: ${p.questionLines()}")
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and its yes signs out")
    }
}
