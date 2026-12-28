package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.PlainResult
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Logins autofill caught wait in this phone's queue until the vault is open, and forgetting their account here deletes
 * them (after a deletion with no answer, over a stopped copy, they stay). So each question that forgets a server or an
 * account says how many go, or that this phone cannot tell, after all else that goes, and never beside a line that every
 * change has synced. A yes covers only the count its question said: a login caught since is deleted by no yes, and the
 * question says the new count. Where none waits, nothing is said of them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class ForgetQuestionsCountCaughtLoginsOnPhoneTest {
    private val pages = ArrayList<AccountEndRig.Page>()
    private val cancel = UiText.of(CopyKey.CANCEL).shown()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() {
        pages.forEach { it.close() }
        AccountEndRig.Caught.forgetTheQueue()
    }

    private fun said(line: CopyLine?): String = UiText.of(assertNotNull(line, "rig: the shared code has this line")).shown()

    /** How many logins the queue holds. */
    private fun waiting(api: FakeAppApi): Int = api.script.caughtQueue.entries().size

    // ---- "Forget this server" ----

    private val forget = UiText.of(CopyKey.FORGET_THIS_SERVER).shown()

    /** [draw] on a page of its own, each piece under the one before. */
    private fun page(api: FakeAppApi, draw: @Composable (TrustModel, AppSnapshot) -> Unit): AccountEndRig.Page =
        AccountEndRig.Page(api) { m, s -> Column { draw(m, s) } }.also { pages += it }

    private fun serverPage(api: FakeAppApi): AccountEndRig.Page = page(api) { m, s -> s.instance?.let { ForgetServerButton(m, s, it) } }

    private fun serverCheck(api: FakeAppApi): ForgetServerCheck =
        assertNotNull(api.instance.forgetServerCheck(assertNotNull(api.snapshot.instance, "rig: signed in at a server")), "rig: the shared code's check")

    /** The question about the server on show: it says [line] under the server's address, alone and in the error color; its yes forgets. */
    private fun theServersQuestionSaysOnly(line: String, api: FakeAppApi) {
        val p = serverPage(api)
        p.press(forget)
        assertEquals(listOf(line), p.questionLines().drop(2).dropLast(2), "what the question says under the server's address")
        assertEquals(p.errorColor, p.questionColor(line), "in the color of the other lines of what is lost")
        p.answer(forget)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its yes forgets the server")
        ComposeLiveness.assertLive("the forgetting")
    }

    @Test
    fun forgettingTheServerNamesOneLogin() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).one()
        theServersQuestionSaysOnly(UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_ONE).shown(), api)
    }

    /** The forgetting takes every account's logins at that server, so another account's counts beside this one's. */
    @Test
    fun forgettingTheServerCountsEveryAccountsLoginsThere() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        caught.one(account = "another-account")
        caught.one(account = "another-account", server = "https://elsewhere.example")
        theServersQuestionSaysOnly(UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_MANY, "2").shown(), api)
    }

    @Test
    fun forgettingTheServerSaysThatThisPhoneCannotTell() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).cannotBeListed()
        theServersQuestionSaysOnly(UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_UNKNOWN).shown(), api)
    }

    @Test
    fun forgettingTheServerSaysTheLoginsAfterTheChangesAndTheKeptVaults() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.changeNotSent(api)
        api.script.heldCopiesAtForget(2)
        AccountEndRig.Caught(api).one()
        val p = serverPage(api)
        p.press(forget)
        val check = serverCheck(api)
        assertEquals(
            listOf(said(check.countLine), said(check.heldLine), UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_ONE).shown()),
            p.questionLines().dropLast(2).takeLast(3),
            "the changes not sent, the vaults kept under Recently removed, and last the login: ${p.questionLines()}",
        )
    }

    @Test
    fun aYesToForgettingTheServerCoversNoLoginCaughtSince() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val p = serverPage(api)
        p.press(forget)
        caught.one()
        p.answer(forget)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the yes did not count the second login: nothing is forgotten")
        val both = UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_MANY, "2").shown()
        assertEquals(listOf(both), p.questionLines().drop(2).dropLast(2), "the question is put again and counts both")
        p.answer(forget)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and that yes forgets the server")
    }

    /** The question opened with nothing to say; its yes is for that, and a login caught under it is not nothing. */
    @Test
    fun aYesToAQuestionThatNamedNoLoginCoversNoneCaughtUnderIt() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val caught = AccountEndRig.Caught(api)
        val p = serverPage(api)
        p.press(forget)
        assertEquals(emptyList(), p.questionLines().drop(2).dropLast(2), "rig: nothing is lost as the question opens")
        caught.one()
        p.answer(forget)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "nothing is forgotten")
        assertEquals(listOf(UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_ONE).shown()), p.questionLines().drop(2).dropLast(2), "the question is put again and names it")
        p.answer(forget)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and that yes forgets the server")
    }

    @Test
    fun forgettingTheServerSaysNothingOfLoginsWhereNoneWaitsThere() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).one(account = "another-account", server = "https://elsewhere.example")
        val p = serverPage(api)
        p.press(forget)
        assertEquals(emptyList(), p.questionLines().drop(2).dropLast(2), "a login of another server's stays, and is not named")
        p.answer(forget)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its yes forgets the server")
    }

    // ---- "Forget the server at the new address" ----

    private val there = "https://vault.newhome.example"
    private val forgetThere = UiText.ph(Placeholder.FORGET_OTHER_SERVER).shown()

    private fun movedPage(api: FakeAppApi): AccountEndRig.Page = page(api) { m, s -> s.instance?.let { InstanceCard(m, s, it) } }

    /** The signed-in server moved to an address where this phone already knows a server, whose forgetting the card offers. */
    private fun moved(): FakeAppApi {
        val api = AccountEndRig.api(FakeScene.CARD_MOVE_ALREADY_PINNED)
        val card = assertIs<InstanceCardState.Moved>(api.snapshot.instance?.card, "rig: the card says that the server moved")
        assertTrue(card.alreadyPinnedThere, "rig: a server is already known at the new address")
        assertEquals(there, card.toOrigin, "rig: the new address")
        return api
    }

    /** The server at the new address is still known on this phone: its forgetting is still offered. */
    private fun stillKnownThere(api: FakeAppApi): Boolean = (api.snapshot.instance?.card as? InstanceCardState.Moved)?.alreadyPinnedThere == true

    @Test
    fun forgettingTheOtherServerNamesTheLoginsOfEveryAccountThere() {
        val api = moved()
        val caught = AccountEndRig.Caught(api)
        caught.one(account = "one-account", server = there)
        caught.one(account = "another-account", server = there)
        caught.one(account = "one-account", server = assertNotNull(api.snapshot.instance).label.origin)
        val p = movedPage(api)
        p.press(forgetThere)
        val both = UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_MANY, "2").shown()
        assertEquals(listOf(both), p.questionLines().drop(2).dropLast(2), "the two that wait for that server, and not the one for the server that moved")
        assertEquals(p.errorColor, p.questionColor(both), "in the color of the other lines of what is lost")
        p.answer(forgetThere)
        assertFalse(stillKnownThere(api), "its yes forgets the server there")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "and the session at the other server stays")
    }

    @Test
    fun forgettingTheOtherServerSaysThatThisPhoneCannotTell() {
        val api = moved()
        AccountEndRig.Caught(api).cannotBeListed()
        val p = movedPage(api)
        p.press(forgetThere)
        assertEquals(listOf(UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_UNKNOWN).shown()), p.questionLines().drop(2).dropLast(2))
    }

    @Test
    fun aYesToForgettingTheOtherServerCoversNoLoginCaughtSince() {
        val api = moved()
        val caught = AccountEndRig.Caught(api)
        caught.one(account = "one-account", server = there)
        val p = movedPage(api)
        p.press(forgetThere)
        caught.one(account = "one-account", server = there)
        p.answer(forgetThere)
        assertTrue(stillKnownThere(api), "the yes did not count the second login: nothing is forgotten")
        assertEquals(
            listOf(UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_MANY, "2").shown()), p.questionLines().drop(2).dropLast(2),
            "the question is put again and counts both",
        )
        p.answer(forgetThere)
        assertFalse(stillKnownThere(api), "and that yes forgets the server there")
    }

    // ---- the account a hand-over made its server's operator ----

    private val remove = UiText.ph(Placeholder.OPERATOR_HELD_REMOVE).shown()
    private val removeIt = UiText.ph(Placeholder.OPERATOR_HELD_REMOVE_CONFIRM).shown()

    private fun held(api: FakeAppApi): HeldOperatorAccount? = (api.snapshot.entry as? EntryScreen.FirstRun)?.heldAsOperator

    /** The first screen with the account a hand-over made its server's operator, held on this phone. */
    private fun operatorPage(api: FakeAppApi): AccountEndRig.Page {
        api.script.handoverMadeThisAccountTheOperator()
        assertNotNull(held(api), "rig: the first screen shows the account held here")
        return page(api) { m, s -> (s.entry as? EntryScreen.FirstRun)?.heldAsOperator?.let { HeldOperatorCard(m, s, it) } }
    }

    @Test
    fun removingTheOperatorsAccountNamesTheLogin() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).one()
        val p = operatorPage(api)
        p.press(remove)
        val one = UiText.of(CopyKey.CAUGHT_LOGINS_LOST_ONE).shown()
        assertEquals(listOf(said(held(api)?.removeLine), one), p.questionLines().dropLast(2), "what is lost with the copy, then the login")
        assertEquals(p.questionColor(said(held(api)?.removeLine)), p.questionColor(one), "in the ink of the line above it")
        p.answer(removeIt)
        assertNull(held(api), "its yes removes the account")
    }

    /** Where the question would say that every change has synced, it says only what is deleted and what stays. */
    @Test
    fun removingTheOperatorsAccountSaysNotThatAllIsSyncedWhereALoginGoes() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        api.script.heldCopiesAtForget(2)
        AccountEndRig.Caught(api).one()
        val p = operatorPage(api)
        val card = assertNotNull(held(api))
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_ALL_SENT_KEPT, card.removeLine.key, "rig: without the login the question says that every change has synced")
        p.press(remove)
        assertEquals(
            listOf(UiText.of(CopyKey.OPERATOR_HELD_REMOVE_DELETES_COPY, card.email).shown(), said(card.heldLine), UiText.of(CopyKey.CAUGHT_LOGINS_LOST_ONE).shown()),
            p.questionLines().dropLast(2),
            "what is deleted, the kept vaults, and last the login",
        )
    }

    @Test
    fun removingTheOperatorsAccountSaysThatThisPhoneCannotTell() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).cannotBeListed()
        val p = operatorPage(api)
        p.press(remove)
        assertEquals(UiText.of(CopyKey.CAUGHT_LOGINS_UNKNOWN).shown(), p.questionLines().dropLast(2).last(), "last of what is lost: ${p.questionLines()}")
    }

    @Test
    fun aYesToRemovingTheOperatorsAccountCoversNoLoginCaughtSince() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val p = operatorPage(api)
        p.press(remove)
        caught.one()
        p.answer(removeIt)
        assertNotNull(held(api), "the yes did not count the second login: nothing is removed")
        assertEquals(2, waiting(api), "and both logins wait on")
        p.press(remove)
        assertEquals(UiText.of(CopyKey.CAUGHT_LOGINS_LOST_MANY, "2").shown(), p.questionLines().dropLast(2).last(), "the question counts both: ${p.questionLines()}")
        p.answer(removeIt)
        assertNull(held(api), "and that yes removes the account")
    }

    @Test
    fun removingTheOperatorsAccountSaysNothingOfLoginsWhereNoneWaits() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).one(account = "another-account")
        val p = operatorPage(api)
        p.press(remove)
        assertEquals(listOf(said(held(api)?.removeLine)), p.questionLines().dropLast(2), "another account's login stays, and is not named")
    }

    /** The account held here, as the shared code makes its card where its copy is stopped, or may be; no change waits. */
    private fun stoppedCard(api: FakeAppApi, keptNoCopy: Boolean, keptVaults: Int): HeldOperatorAccount {
        api.script.handoverMadeThisAccountTheOperator()
        val shown = assertNotNull(held(api), "rig: the first screen shows the account held here")
        return StandIns.rebuilt(shown, "unsentChanges" to 0, "keptNoCopy" to keptNoCopy, "heldCopies" to keptVaults, "stopped" to true)
    }

    /**
     * A stopped copy may hold saves that the server no longer has, and this account cannot be opened here for a backup
     * file: the question says so right after what is deleted, before the kept vaults and the logins.
     */
    @Test
    fun removingTheOperatorsAccountOverAStoppedCopySaysThatItsSavesMayBeLost() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).one()
        val card = stoppedCard(api, keptNoCopy = false, keptVaults = 1)
        val p = page(api) { m, s -> HeldOperatorCard(m, s, card) }
        p.press(remove)
        val mayBeLost = UiText.of(CopyKey.OPERATOR_HELD_REMOVE_STOPPED_COPY).shown()
        assertEquals(
            listOf(said(card.removeLineWith(1)), mayBeLost, said(card.heldLine), UiText.of(CopyKey.CAUGHT_LOGINS_LOST_ONE).shown()),
            p.questionLines().dropLast(2),
            "what is deleted, the saves the copy may hold, the kept vault, and last the login",
        )
        assertEquals(p.questionColor(said(card.removeLineWith(1))), p.questionColor(mayBeLost), "in the ink of the line above it")
    }

    /** Where this phone kept no copy, nothing is said of saves in one. */
    @Test
    fun removingTheOperatorsAccountSaysNothingOfAStoppedCopyWhereThisPhoneKeptNone() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val card = stoppedCard(api, keptNoCopy = true, keptVaults = 0)
        val p = page(api) { m, s -> HeldOperatorCard(m, s, card) }
        p.press(remove)
        assertEquals(listOf(said(card.removeLine)), p.questionLines().dropLast(2), "that this phone kept no copy, and nothing else")
    }

    // ---- after a deletion that got no answer ----

    private val forgetIt = UiText.ph(Placeholder.FORGET_UNKNOWN_DELETION_CONFIRM).shown()
    private val stays = UiText.of(CopyKey.DELETION_UNKNOWN_FORGET_CAUGHT_LOGINS_KEPT_ONE).shown()

    /** The offer after a deletion that got no answer, in the form that the lock screen and the first screen draw. */
    private fun unansweredPage(api: FakeAppApi): AccountEndRig.Page = page(api) { m, s -> ForgetUnknownDeletionOffer(m, s) }

    private fun unanswered(api: FakeAppApi): ForgetUnknownDeletion = assertNotNull(api.forgetAfterUnknownDeletionCheck(), "rig: the forgetting is offered")

    @Test
    fun forgettingAfterAnUnansweredDeletionNamesTheLoginAndNotThatAllIsSynced() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        AccountEndRig.Caught(api).one()
        val p = unansweredPage(api)
        val check = unanswered(api)
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT, check.unsentLine.key, "rig: without the login the step says that every change has synced")
        p.press(said(check.offerLine))
        val one = UiText.of(CopyKey.CAUGHT_LOGINS_LOST_ONE).shown()
        assertEquals(listOf(said(check.confirmLine), one, forgetIt, cancel), p.pageLines(), "the confirmation, then the login")
        assertEquals(p.pageColor(said(check.confirmLine)), p.pageColor(one), "in the ink of the line above it")
        p.press(forgetIt)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its yes forgets the account")
    }

    @Test
    fun forgettingAfterAnUnansweredDeletionSaysTheLoginsLast() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        AccountEndRig.changeNotSent(api)
        api.script.heldCopiesAtForget(2)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        caught.one()
        val p = unansweredPage(api)
        val check = unanswered(api)
        p.press(said(check.offerLine))
        assertEquals(
            listOf(said(check.confirmLine), said(check.unsentLine), said(check.heldLine), UiText.of(CopyKey.CAUGHT_LOGINS_LOST_MANY, "2").shown(), forgetIt, cancel),
            p.pageLines(),
            "the confirmation, the changes not sent, the kept vaults, and last the logins",
        )
    }

    @Test
    fun forgettingAfterAnUnansweredDeletionSaysThatThisPhoneCannotTell() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        AccountEndRig.Caught(api).cannotBeListed()
        val p = unansweredPage(api)
        p.press(said(unanswered(api).offerLine))
        assertEquals(listOf(said(unanswered(api).confirmLine), UiText.of(CopyKey.CAUGHT_LOGINS_UNKNOWN).shown(), forgetIt, cancel), p.pageLines())
    }

    @Test
    fun aYesAfterAnUnansweredDeletionCoversNoLoginCaughtSince() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val p = unansweredPage(api)
        p.press(said(unanswered(api).offerLine))
        val first = assertNotNull(p.m.forgetUnknownAsked.value, "rig: the second step is on show")
        caught.one()
        p.press(forgetIt)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the yes did not count the second login: nothing is forgotten")
        assertEquals(
            listOf(said(first.confirmLine), UiText.of(CopyKey.CAUGHT_LOGINS_LOST_MANY, "2").shown(), forgetIt, cancel), p.pageLines(),
            "the step asks again and counts both",
        )
        assertNotSame(first, p.m.forgetUnknownAsked.value, "for the check that holds now")
        p.press(forgetIt)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and that yes forgets the account")
    }

    /** The model over [api], where [meanwhile] happens between the app's own look at the yes and the shared code's. */
    private fun modelWhere(api: FakeAppApi, meanwhile: () -> Unit): TrustModel {
        val late = object : AppApi by api {
            override suspend fun forgetAfterUnknownDeletion(check: ForgetUnknownDeletion): PlainResult {
                meanwhile()
                return api.forgetAfterUnknownDeletion(check)
            }
        }
        return TrustModel(late, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
    }

    @Test
    fun aYesTheSharedCodeRefusesForItsCountPutsTheStepAgain() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val m = modelWhere(api) { caught.one() }
        m.askToForgetUnknownDeletion()
        val first = assertNotNull(m.forgetUnknownAsked.value, "rig: the second step is on show")
        m.forgetUnknownDeletion()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the yes did not count the second login: nothing is forgotten")
        val again = assertNotNull(m.forgetUnknownAsked.value, "the step asks again")
        assertNotSame(first, again, "for the check that holds now")
        assertEquals(2, again.caughtLoginsWaiting(api.script.caughtQueue), "which counts both")
        assertNull(m.saidOn(api.snapshot), "and nothing else is said")
    }

    @Test
    fun aYesRefusedBecauseTheAppLockedMeanwhilePutsNoStepAgain() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        AccountEndRig.Caught(api).one()
        val m = modelWhere(api) { api.lock() }
        m.askToForgetUnknownDeletion()
        assertNotNull(m.forgetUnknownAsked.value, "rig: the second step is on show")
        m.forgetUnknownDeletion()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "locked, and nothing is forgotten")
        assertNull(m.forgetUnknownAsked.value, "the lock took the step back")
    }

    /** A lock takes the second step back whatever was caught meanwhile: it is asked anew, never put again by itself. */
    @Test
    fun aLockTakesTheStepBackAlsoWhereALoginWasCaughtMeanwhile() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val p = unansweredPage(api)
        p.press(said(unanswered(api).offerLine))
        assertNotNull(p.m.forgetUnknownAsked.value, "rig: the second step is on show")
        caught.one()
        p.act { api.lock() }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "rig: locked")
        assertNull(p.m.forgetUnknownAsked.value, "the lock took the step back")
        assertEquals(listOf(said(unanswered(api).offerLine)), p.pageLines(), "the offer alone stands")
    }

    /** Over a copy stopped at a jump of the server's counter the logins wait on for the account's next sign-in: the step says that they stay. */
    @Test
    fun overAStoppedCopyTheLoginsWaitOnAndTheStepSaysThatTheyStay() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        AccountEndRig.changeNotSent(api)
        api.script.jumpStopsTheCopy()
        AccountEndRig.Caught(api).one()
        val p = unansweredPage(api)
        val check = unanswered(api)
        assertTrue(check.restoredStop, "rig: the copy is stopped")
        p.press(said(check.offerLine))
        assertFalse(UiText.of(CopyKey.CAUGHT_LOGINS_LOST_ONE).shown() in p.pageLines(), "no login goes: ${p.pageLines()}")
        assertEquals(1, p.pageLines().count { it == stays }, "the step says once that the login stays: ${p.pageLines()}")
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ONE_UNSENT, check.unsentLine.key, "rig: one change waits")
        assertTrue(said(check.unsentLine) in p.pageLines(), "and the change not sent is said as it was: ${p.pageLines()}")
    }

    /**
     * A stopped copy may hold saves that the server no longer has, and its step asks about a backup file for them: where
     * no change waits, the step does not say that every change has synced.
     */
    @Test
    fun overAStoppedCopyNothingSaysThatEveryChangeHasSynced() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        api.script.jumpStopsTheCopy()
        AccountEndRig.Caught(api).one()
        val p = unansweredPage(api)
        val check = unanswered(api)
        assertTrue(check.restoredStop, "rig: the copy is stopped")
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT, check.unsentLine.key, "rig: no change waits")
        p.press(said(check.offerLine))
        val backup = UiText.ph(Placeholder.EXPORT_BACKUP).shown()
        assertEquals(
            listOf(said(check.restoredLine), backup, said(check.confirmLine), stays, forgetIt, cancel), p.pageLines(),
            "the question about a backup file with its button, then the confirmation and the login that stays",
        )
    }

    @Test
    fun forgettingAfterAnUnansweredDeletionSaysNothingOfLoginsWhereNoneWaits() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        AccountEndRig.Caught(api).one(account = "another-account")
        val p = unansweredPage(api)
        val check = unanswered(api)
        p.press(said(check.offerLine))
        assertEquals(listOf(said(check.confirmLine), said(check.unsentLine), forgetIt, cancel), p.pageLines(), "another account's login stays, and is not named")
        val asked = p.m.forgetUnknownAsked.value
        assertSame(check, asked, "the step is for the check on show")
    }

    // ---- the earlier account under an address ----

    private val eve = "eve@example.com"

    private fun offer(api: FakeAppApi): EarlierAccountKnown? = api.snapshot.earlierAccount

    /** A sign-in refused because this phone remembers an earlier account under the address, whose copy it keeps: its forgetting is offered. */
    private fun refusedOverAnEarlierAccount(): FakeAppApi {
        val api = AccountEndRig.api(FakeScene.SIGN_IN)
        api.script.publicInstance.addAccount(eve, FakeScenes.PASSWORD)
        api.script.earlierAccountKnown = true
        api.script.earlierCopyKept = true
        api.script.earlierCopyUnsent = 0
        api.script.identityFault = true
        return api
    }

    private fun earlierPage(api: FakeAppApi): AccountEndRig.Page {
        val p = page(api) { m, s -> s.earlierAccount?.let { EarlierAccountOffer(m, s, it) } }
        val screen = assertIs<EntryScreen.SignIn>(api.snapshot.entry, "rig: the sign-in")
        p.act { p.m.run({ entry.submitSignIn(screen, eve, FakeScenes.PASSWORD) }) }
        assertFalse(assertNotNull(offer(api), "rig: the forgetting is offered").confirming, "rig: at its first step")
        return p
    }

    /** One more login caught for the earlier account, as the stand-in names that account. */
    private fun AccountEndRig.Caught.forTheEarlierAccount() = one(account = "earlier:$eve")

    /** The confirmation as the shared code hands it for [caught] logins, with its heading and its two buttons. */
    private fun confirmation(offer: EarlierAccountKnown, caught: Int?): List<String> =
        listOf(UiText.of(assertNotNull(offer.confirmTitle, "rig: the confirmation is on show")).shown()) + offer.confirmLinesWith(caught).map { said(it) } +
            UiText.of(assertNotNull(offer.confirmLabel)).shown() + cancel

    private fun askFor(p: AccountEndRig.Page, api: FakeAppApi): EarlierAccountKnown {
        p.press(UiText.of(assertNotNull(offer(api)).forgetLabel).shown())
        return assertNotNull(offer(api)).also { assertTrue(it.confirming, "rig: its confirmation is on show") }
    }

    @Test
    fun forgettingTheEarlierAccountNamesItsLoginAndNotThatAllIsSynced() {
        val api = refusedOverAnEarlierAccount()
        val caught = AccountEndRig.Caught(api)
        caught.forTheEarlierAccount()
        val p = earlierPage(api)
        val one = UiText.of(CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_LOST_ONE).shown()
        assertFalse(one in p.pageLines(), "the offer itself says nothing of what goes: ${p.pageLines()}")
        val asked = askFor(p, api)
        assertTrue(asked.confirmLines.any { it.key == CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT }, "rig: without the login the confirmation says that every change has synced")
        assertEquals(confirmation(asked, 1), p.pageLines(), "the shared code's lines for one login")
        assertEquals(p.pageLines().indexOf(one) + 1, p.pageLines().indexOf(UiText.of(CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS).shown()), "last of what is lost: ${p.pageLines()}")
        assertFalse(UiText.of(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT, eve).shown() in p.pageLines(), "and nothing says that every change has synced")
        p.press(UiText.of(assertNotNull(asked.confirmLabel)).shown())
        assertNull(offer(api), "its yes forgets the earlier account")
    }

    @Test
    fun forgettingTheEarlierAccountSaysThatThisPhoneCannotTell() {
        val api = refusedOverAnEarlierAccount()
        AccountEndRig.Caught(api).cannotBeListed()
        val p = earlierPage(api)
        assertEquals(confirmation(askFor(p, api), null), p.pageLines(), "the shared code's lines where the count cannot be told")
    }

    @Test
    fun aYesToForgettingTheEarlierAccountCoversNoLoginCaughtSince() {
        val api = refusedOverAnEarlierAccount()
        val caught = AccountEndRig.Caught(api)
        caught.forTheEarlierAccount()
        val p = earlierPage(api)
        val asked = askFor(p, api)
        caught.forTheEarlierAccount()
        p.press(UiText.of(assertNotNull(asked.confirmLabel)).shown())
        val again = assertNotNull(offer(api), "the yes did not count the second login: nothing is forgotten")
        assertTrue(again.confirming, "the confirmation is put again")
        assertEquals(confirmation(again, 2), p.pageLines(), "and counts both")
        p.press(UiText.of(assertNotNull(again.confirmLabel)).shown())
        assertNull(offer(api), "and that yes forgets the earlier account")
    }

    @Test
    fun forgettingTheEarlierAccountSaysNothingOfLoginsWhereNoneWaits() {
        val api = refusedOverAnEarlierAccount()
        AccountEndRig.Caught(api).one(account = "another-account")
        val p = earlierPage(api)
        val asked = askFor(p, api)
        assertEquals(confirmation(asked, 0), p.pageLines(), "another account's login stays, and is not named")
    }
}
