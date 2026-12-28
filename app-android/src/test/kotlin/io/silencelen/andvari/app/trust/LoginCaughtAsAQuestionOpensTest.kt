package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Autofill can catch a login at any moment, also while a question opens: after the shared code has made the check that the
 * question is about, and before the question is drawn. The app counts only after it holds the check, so the question names
 * that login too. The check doesn't know of it, so the yes ends nothing, and the question comes again with a check that
 * counts what the question says. In each case below one login waits as the check is made, and a second one is caught right
 * after it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class LoginCaughtAsAQuestionOpensTest {
    private val pages = ArrayList<AccountEndRig.Page>()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() {
        pages.forEach { it.close() }
        AccountEndRig.Caught.forgetTheQueue()
    }

    /** The shared code's stand-in [api]. One more login is caught right after the check that [due] counts down to. */
    private class CaughtRightAfterTheCheck(private val api: FakeAppApi, private val caught: AccountEndRig.Caught) : AppApi by api {
        /** How many checks are still to be made until then; 0 where none is waited for. */
        var due = 0

        private fun <T : Any> made(check: T?): T? {
            if (due > 0 && --due == 0) caught.one()
            return check
        }

        override fun signOutCheck(): SignOutCheck? = made(api.signOutCheck())

        override fun forgetAfterUnknownDeletionCheck(): ForgetUnknownDeletion? = made(api.forgetAfterUnknownDeletionCheck())

        override val instance: InstanceApi = object : InstanceApi by api.instance {
            override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? = made(api.instance.forgetServerCheck(instance))
        }
    }

    private fun page(api: FakeAppApi, draw: @Composable (TrustModel, AppSnapshot) -> Unit): AccountEndRig.Page =
        AccountEndRig.Page(api) { m, s -> Column { draw(m, s) } }.also { pages += it }

    /** The page of [draw], where the press on [opens] opens the question; the second login is caught after check number [check] from there. */
    private fun opened(api: FakeAppApi, opens: String, check: Int = 1, draw: @Composable (TrustModel, AppSnapshot) -> Unit): AccountEndRig.Page {
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val late = CaughtRightAfterTheCheck(api, caught)
        val m = TrustModel(late, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        val p = page(api) { _, s -> draw(m, s) }
        late.due = check
        p.press(opens)
        assertEquals(0, late.due, "rig: the second login was caught right after the check")
        assertEquals(2, api.script.caughtQueue.entries().size, "rig: two logins wait")
        return p
    }

    private fun counts(lines: List<String>, line: String) = assertEquals(1, lines.count { it == line }, "the question counts both logins: $lines")

    @Test
    fun theSignOutsQuestionCountsBothAndItsYesSignsNobodyOut() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val signOut = UiText.ph(Placeholder.SIGN_OUT).shown()
        val both = UiText.ph(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_MANY, "2").shown()
        val p = opened(api, signOut) { m, s -> SignOutButton(m, s) }
        counts(p.questionLines(), both)
        p.answer(signOut)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the check counted one: nobody is signed out")
        assertEquals(2, api.signOutCheck()?.caughtLoginsWaiting(api.script.caughtQueue), "rig: both wait on")
        counts(p.questionLines(), both)
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the yes to the question put again signs out")
    }

    @Test
    fun theServersQuestionCountsBothAndItsYesForgetsNothing() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val forget = UiText.of(CopyKey.FORGET_THIS_SERVER).shown()
        val both = UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_MANY, "2").shown()
        val p = opened(api, forget) { m, s -> s.instance?.let { ForgetServerButton(m, s, it) } }
        counts(p.questionLines(), both)
        p.answer(forget)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the check counted one: nothing is forgotten")
        counts(p.questionLines(), both)
        p.answer(forget)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the yes to the question put again forgets the server")
    }

    @Test
    fun theStepAfterAnUnansweredDeletionCountsBothAndItsYesForgetsNothing() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        val forgetIt = UiText.ph(Placeholder.FORGET_UNKNOWN_DELETION_CONFIRM).shown()
        val both = UiText.of(CopyKey.CAUGHT_LOGINS_LOST_MANY, "2").shown()
        val offer = UiText.of(assertNotNull(api.forgetAfterUnknownDeletionCheck(), "rig: the forgetting is offered").offerLine).shown()
        // The press asks for the first check, and the step for the second one as it is drawn.
        val p = opened(api, offer, check = 2) { m, s -> ForgetUnknownDeletionOffer(m, s) }
        counts(p.pageLines(), both)
        p.press(forgetIt)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the check counted one: nothing is forgotten")
        counts(p.pageLines(), both)
        p.press(forgetIt)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the yes to the step put again forgets the account")
    }

    /** The first screen hands its card with the check in it: the second login is caught once that screen is on show. */
    @Test
    fun theOperatorsQuestionCountsBothAndItsYesRemovesNothing() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        api.script.handoverMadeThisAccountTheOperator()
        fun held() = (api.snapshot.entry as? EntryScreen.FirstRun)?.heldAsOperator
        assertNotNull(held(), "rig: the first screen shows the account held here")
        val p = page(api) { m, s -> (s.entry as? EntryScreen.FirstRun)?.heldAsOperator?.let { HeldOperatorCard(m, s, it) } }
        val remove = UiText.ph(Placeholder.OPERATOR_HELD_REMOVE).shown()
        val removeIt = UiText.ph(Placeholder.OPERATOR_HELD_REMOVE_CONFIRM).shown()
        val both = UiText.of(CopyKey.CAUGHT_LOGINS_LOST_MANY, "2").shown()
        caught.one()
        p.press(remove)
        counts(p.questionLines(), both)
        p.answer(removeIt)
        assertNotNull(held(), "the card counted one: nothing is removed")
        p.press(remove)
        counts(p.questionLines(), both)
        p.answer(removeIt)
        assertNull(held(), "the yes to the new card's question removes the account")
    }

    /** The confirmation comes with its check in it, as the operator's card does. */
    @Test
    fun theEarlierAccountsConfirmationCountsBothAndItsYesForgetsNothing() {
        val api = AccountEndRig.api(FakeScene.SIGN_IN)
        val eve = "eve@example.com"
        api.script.publicInstance.addAccount(eve, FakeScenes.PASSWORD)
        api.script.earlierAccountKnown = true
        api.script.earlierCopyKept = true
        api.script.earlierCopyUnsent = 0
        api.script.identityFault = true
        val caught = AccountEndRig.Caught(api)
        caught.one(account = "earlier:$eve")
        // The page is made once the confirmation is on show: the check in it counted one.
        val model = AccountEndRig.model(api)
        val screen = assertIs<EntryScreen.SignIn>(api.snapshot.entry, "rig: the sign-in")
        model.run({ entry.submitSignIn(screen, eve, FakeScenes.PASSWORD) })
        val offered = assertNotNull(api.snapshot.earlierAccount, "rig: the forgetting is offered")
        assertTrue(api.entry.askToForgetEarlierAccount(offered), "rig: its confirmation comes on show")
        val asked = assertNotNull(api.snapshot.earlierAccount)
        assertTrue(asked.confirming, "rig: its confirmation is on show")
        caught.one(account = "earlier:$eve")
        val p = page(api) { m, s -> s.earlierAccount?.let { EarlierAccountOffer(m, s, it) } }
        val both = UiText.of(CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_LOST_MANY, "2").shown()
        val confirm = UiText.of(assertNotNull(asked.confirmLabel)).shown()
        counts(p.pageLines(), both)
        p.press(confirm)
        assertNotNull(api.snapshot.earlierAccount, "the confirmation counted one: nothing is forgotten")
        counts(p.pageLines(), both)
        p.press(confirm)
        assertNull(api.snapshot.earlierAccount, "the yes to the new confirmation forgets the earlier account")
    }
}
