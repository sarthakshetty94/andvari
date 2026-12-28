package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeScript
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
 * This phone keeps notes of what was cut short in a vault until the open vault has shown them. Whatever forgets the account
 * here deletes its notes too. So each question that forgets a server or an account ends with what those notes still have
 * to tell, in the shared code's lines, and never says beside them that every change has synced. A yes covers only the lines
 * its question said: where they are others by then, nothing is forgotten, and the question says the ones that hold now.
 * Where the notes have nothing to tell, the question says nothing of them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class ForgetQuestionsSayTheNotesLinesOnPhoneTest {
    private val pages = ArrayList<AccountEndRig.Page>()
    private val cancel = UiText.of(CopyKey.CANCEL).shown()

    private val notSaved = UiText.of(CopyKey.UNTOLD_NOT_SAVED).shown()
    private val messages = UiText.of(CopyKey.UNTOLD_MESSAGES).shown()
    private val goes = UiText.of(CopyKey.UNTOLD_GOES).shown()

    /** The keys that the stand-in is told for [notSaved] alone, and for [notSaved] and [messages]. */
    private val one = setOf(CopyKey.UNTOLD_NOT_SAVED)
    private val both = setOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_MESSAGES)

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() {
        pages.forEach { it.close() }
        AccountEndRig.Caught.forgetTheQueue()
    }

    private fun said(line: CopyLine?): String = UiText.of(assertNotNull(line, "rig: the shared code has this line")).shown()

    /** [draw] on a page of its own, each piece under the one before. */
    private fun page(api: FakeAppApi, draw: @Composable (TrustModel, AppSnapshot) -> Unit): AccountEndRig.Page =
        AccountEndRig.Page(api) { m, s -> Column { draw(m, s) } }.also { pages += it }

    // ---- "Forget this server" ----

    private val forget = UiText.of(CopyKey.FORGET_THIS_SERVER).shown()

    private fun serverPage(api: FakeAppApi): AccountEndRig.Page = page(api) { m, s -> s.instance?.let { ForgetServerButton(m, s, it) } }

    private fun serverCheck(api: FakeAppApi): ForgetServerCheck =
        assertNotNull(api.instance.forgetServerCheck(assertNotNull(api.snapshot.instance, "rig: signed in at a server")), "rig: the shared code's check")

    /** What the question about a server says under the server's name and address. */
    private fun underTheAddress(p: AccountEndRig.Page): List<String> = p.questionLines().drop(2).dropLast(2)

    @Test
    fun forgettingTheServerEndsWithItsNotesLines() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.changeNotSent(api)
        api.script.heldCopiesAtForget(2)
        AccountEndRig.Caught(api).one()
        api.script.untoldAtForgetServer = both
        val p = serverPage(api)
        p.press(forget)
        val check = serverCheck(api)
        assertEquals(
            listOf(said(check.countLine), said(check.heldLine), UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_ONE).shown(), notSaved, messages, goes),
            underTheAddress(p).takeLast(6),
            "the changes not sent, the vaults kept under Recently removed, the login, and last the notes' lines: ${p.questionLines()}",
        )
        for (line in listOf(notSaved, messages, goes)) assertEquals(p.errorColor, p.questionColor(line), "in the color of the lines above: $line")
    }

    @Test
    fun forgettingTheServerSaysItsNotesLinesWhereNothingElseIsToSay() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        api.script.untoldAtForgetServer = one
        val p = serverPage(api)
        p.press(forget)
        assertEquals(listOf(notSaved, goes), underTheAddress(p), "what the question says under the server's address")
        assertEquals(p.errorColor, p.questionColor(notSaved), "in the color of what is lost")
        p.answer(forget)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its yes forgets the server")
        ComposeLiveness.assertLive("the forgetting")
    }

    @Test
    fun aYesToForgettingTheServerCoversNoLineThatCameSince() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        api.script.untoldAtForgetServer = one
        val p = serverPage(api)
        p.press(forget)
        api.script.untoldAtForgetServer = both
        p.answer(forget)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the question did not say the second line: nothing is forgotten")
        assertEquals(listOf(notSaved, messages, goes), underTheAddress(p), "the question is put again and says both")
        p.answer(forget)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and that yes forgets the server")
    }

    /** The question opened with nothing to say; its yes is for that, and a note taken under it is not nothing. */
    @Test
    fun aYesToAQuestionThatSaidNothingCoversNoLineThatCameSince() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val p = serverPage(api)
        p.press(forget)
        assertEquals(emptyList(), underTheAddress(p), "rig: nothing is to say as the question opens")
        api.script.untoldAtForgetServer = one
        p.answer(forget)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "nothing is forgotten")
        assertEquals(listOf(notSaved, goes), underTheAddress(p), "the question is put again and says it")
        p.answer(forget)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and that yes forgets the server")
    }

    @Test
    fun forgettingTheServerSaysNothingOfNotesWithNothingToTell() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        api.script.heldCopiesAtForget(2)
        val p = serverPage(api)
        p.press(forget)
        assertEquals(said(serverCheck(api).heldLine), underTheAddress(p).last(), "the kept vaults' line is the last: ${p.questionLines()}")
    }

    // ---- "Forget the server at the new address" ----

    private val forgetThere = UiText.ph(Placeholder.FORGET_OTHER_SERVER).shown()

    /** The signed-in server moved to an address where this phone already knows a server, whose forgetting the card offers. */
    private fun moved(): FakeAppApi = AccountEndRig.api(FakeScene.CARD_MOVE_ALREADY_PINNED).also {
        assertTrue(stillKnownThere(it), "rig: a server is already known at the new address")
    }

    private fun stillKnownThere(api: FakeAppApi): Boolean = (api.snapshot.instance?.card as? InstanceCardState.Moved)?.alreadyPinnedThere == true

    private fun movedPage(api: FakeAppApi): AccountEndRig.Page = page(api) { m, s -> s.instance?.let { InstanceCard(m, s, it) } }

    @Test
    fun forgettingTheOtherServerEndsWithItsNotesLines() {
        val api = moved()
        AccountEndRig.Caught(api).one(account = "one-account", server = assertIs<InstanceCardState.Moved>(api.snapshot.instance?.card).toOrigin)
        api.script.untoldAtForgetServer = both
        val p = movedPage(api)
        p.press(forgetThere)
        assertEquals(
            listOf(UiText.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_ONE).shown(), notSaved, messages, goes), underTheAddress(p),
            "the login, and last the notes' lines",
        )
        assertEquals(p.errorColor, p.questionColor(notSaved), "in the color of the line above")
        p.answer(forgetThere)
        assertFalse(stillKnownThere(api), "its yes forgets the server there")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "and the session at the other server stays")
    }

    @Test
    fun aYesToForgettingTheOtherServerCoversNoLineThatCameSince() {
        val api = moved()
        api.script.untoldAtForgetServer = one
        val p = movedPage(api)
        p.press(forgetThere)
        api.script.untoldAtForgetServer = both
        p.answer(forgetThere)
        assertTrue(stillKnownThere(api), "the question did not say the second line: nothing is forgotten")
        assertEquals(listOf(notSaved, messages, goes), underTheAddress(p), "the question is put again and says both")
        p.answer(forgetThere)
        assertFalse(stillKnownThere(api), "and that yes forgets the server there")
    }

    // ---- the account a hand-over made its server's operator ----

    private val remove = UiText.ph(Placeholder.OPERATOR_HELD_REMOVE).shown()
    private val removeIt = UiText.ph(Placeholder.OPERATOR_HELD_REMOVE_CONFIRM).shown()
    private val notStored = UiText.of(CopyKey.OPERATOR_HELD_NOT_STORED_UNKNOWN).shown()

    /** How the notes' lines end there: nobody can open that account's vault on this phone. */
    private val onTheComputer = UiText.of(CopyKey.UNTOLD_OPERATOR_HELD).shown()

    private fun held(api: FakeAppApi): HeldOperatorAccount? = (api.snapshot.entry as? EntryScreen.FirstRun)?.heldAsOperator

    /** The account held here: from now on its notes have [untold] to tell, and [notStored] marks that some changes may not have been stored. */
    private fun heldWith(api: FakeAppApi, untold: Set<CopyKey> = emptySet(), notStored: Boolean = false) {
        val h = assertNotNull(api.script.heldAsOperator, "rig: an account is held")
        api.script.heldAsOperator = FakeScript.HeldOperator(h.email, h.serverName, h.origin, h.unsentChanges, h.keptNoCopy, h.userId, notStored, untold)
    }

    /** The first screen with the account a hand-over made its server's operator, held on this phone as [heldWith] says. */
    private fun operatorPage(api: FakeAppApi, untold: Set<CopyKey> = emptySet(), notStored: Boolean = false, keptVaults: Int = 0): AccountEndRig.Page {
        api.script.handoverMadeThisAccountTheOperator()
        heldWith(api, untold, notStored)
        api.script.heldCopiesAtForget(keptVaults)
        assertNotNull(held(api), "rig: the first screen shows the account held here")
        return page(api) { m, s -> (s.entry as? EntryScreen.FirstRun)?.heldAsOperator?.let { HeldOperatorCard(m, s, it) } }
    }

    @Test
    fun theOperatorsCardSaysThatChangesMayNotHaveBeenStored() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val p = operatorPage(api, notStored = true)
        val first = said(held(api)?.line)
        val lines = p.pageLines()
        assertTrue(first in lines, "rig: the card says what became of the account: $lines")
        assertEquals(lines.indexOf(first) + 1, lines.indexOf(notStored), "right under it, that changes may not have been stored: $lines")
        assertEquals(p.pageColor(first), p.pageColor(notStored), "in the ink of the line above it")
    }

    @Test
    fun theOperatorsCardSaysNothingOfItWhereEveryChangeWasStored() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val p = operatorPage(api)
        assertEquals(listOf(said(held(api)?.line), remove), p.pageLines(), "what became of the account, and the button")
    }

    @Test
    fun removingTheOperatorsAccountEndsWithItsNotesLines() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).one()
        val p = operatorPage(api, untold = both, keptVaults = 2)
        val card = assertNotNull(held(api))
        p.press(remove)
        assertEquals(
            listOf(
                UiText.of(CopyKey.OPERATOR_HELD_REMOVE_DELETES_COPY, card.email).shown(), said(card.heldLine), UiText.of(CopyKey.CAUGHT_LOGINS_LOST_ONE).shown(),
                notSaved, messages, onTheComputer,
            ),
            p.questionLines().dropLast(2),
            "what is deleted, the kept vaults, the login, and last the notes' lines",
        )
        assertEquals(p.questionColor(said(card.heldLine)), p.questionColor(notSaved), "in the ink of the lines above")
        p.answer(removeIt)
        assertNull(held(api), "its yes removes the account")
    }

    /** Where its card says that changes may not have been stored, the question says so too, and no line in it counts any. */
    @Test
    fun removingTheOperatorsAccountSaysTooThatChangesMayNotHaveBeenStored() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val p = operatorPage(api, untold = one, notStored = true, keptVaults = 2)
        val card = assertNotNull(held(api))
        p.press(remove)
        assertEquals(
            listOf(said(card.removeLineWith(0)), notStored, said(card.heldLine), notSaved, onTheComputer),
            p.questionLines().dropLast(2),
            "what is deleted, right after it that changes may not have been stored, then the kept vaults and the notes' lines",
        )
        assertEquals(p.questionColor(said(card.heldLine)), p.questionColor(notStored), "in the ink of the lines around it")
        p.answer(removeIt)
        assertNull(held(api), "its yes removes the account")
    }

    @Test
    fun aYesToRemovingTheOperatorsAccountCoversNoLineThatCameSince() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val p = operatorPage(api, untold = one)
        p.press(remove)
        heldWith(api, untold = both)
        p.answer(removeIt)
        assertNotNull(held(api), "the question did not say the second line: nothing is removed")
        p.press(remove)
        assertEquals(listOf(notSaved, messages, onTheComputer), p.questionLines().dropLast(2).takeLast(3), "the question says both now: ${p.questionLines()}")
        p.answer(removeIt)
        assertNull(held(api), "and that yes removes the account")
    }

    // ---- after a deletion that got no answer ----

    private val forgetIt = UiText.ph(Placeholder.FORGET_UNKNOWN_DELETION_CONFIRM).shown()

    /** The offer after a deletion that got no answer, in the form that the lock screen and the first screen draw. */
    private fun unansweredPage(api: FakeAppApi): AccountEndRig.Page = page(api) { m, s -> ForgetUnknownDeletionOffer(m, s) }

    private fun unanswered(api: FakeAppApi): ForgetUnknownDeletion = assertNotNull(api.forgetAfterUnknownDeletionCheck(), "rig: the forgetting is offered")

    @Test
    fun forgettingAfterAnUnansweredDeletionEndsWithTheNotesLines() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        AccountEndRig.changeNotSent(api)
        api.script.heldCopiesAtForget(2)
        AccountEndRig.Caught(api).one()
        api.script.untoldAtForgetAfterDeletion = both
        val p = unansweredPage(api)
        val check = unanswered(api)
        p.press(said(check.offerLine))
        assertEquals(
            listOf(
                said(check.confirmLine), said(check.unsentLineWith(1)), said(check.heldLine), UiText.of(CopyKey.CAUGHT_LOGINS_LOST_ONE).shown(),
                notSaved, messages, goes, forgetIt, cancel,
            ),
            p.pageLines(),
            "the confirmation, the change not sent, the kept vaults, the login, and last the notes' lines",
        )
        assertEquals(p.pageColor(said(check.confirmLine)), p.pageColor(notSaved), "in the ink of the lines above")
    }

    @Test
    fun forgettingAfterAnUnansweredDeletionSaysNotThatAllIsSyncedBesideTheNotesLines() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        api.script.untoldAtForgetAfterDeletion = one
        val p = unansweredPage(api)
        val check = unanswered(api)
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT, check.unsentLine.key, "rig: without the notes the step says that every change has synced")
        p.press(said(check.offerLine))
        assertEquals(listOf(said(check.confirmLine), notSaved, goes, forgetIt, cancel), p.pageLines(), "the confirmation, then the notes' lines")
        p.press(forgetIt)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its yes forgets the account")
    }

    @Test
    fun aYesAfterAnUnansweredDeletionCoversNoLineThatCameSince() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        api.script.untoldAtForgetAfterDeletion = one
        val p = unansweredPage(api)
        p.press(said(unanswered(api).offerLine))
        api.script.untoldAtForgetAfterDeletion = both
        p.press(forgetIt)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the step did not say the second line: nothing is forgotten")
        assertEquals(listOf(said(unanswered(api).confirmLine), notSaved, messages, goes, forgetIt, cancel), p.pageLines(), "the step asks again and says both")
        p.press(forgetIt)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and that yes forgets the account")
    }

    /** Over a copy stopped at a jump of the server's counter the logins stay, and the step says so before the notes' lines. */
    @Test
    fun overAStoppedCopyTheNotesLinesComeAfterTheLoginThatStays() {
        val api = AccountEndRig.api(FakeScene.DELETION_OUTCOME_UNKNOWN)
        api.script.jumpStopsTheCopy()
        AccountEndRig.Caught(api).one()
        api.script.untoldAtForgetAfterDeletion = one
        val p = unansweredPage(api)
        val check = unanswered(api)
        assertTrue(check.restoredStop, "rig: the copy is stopped")
        p.press(said(check.offerLine))
        assertEquals(
            listOf(
                said(check.restoredLine), UiText.ph(Placeholder.EXPORT_BACKUP).shown(), said(check.confirmLine),
                UiText.of(CopyKey.DELETION_UNKNOWN_FORGET_CAUGHT_LOGINS_KEPT_ONE).shown(), notSaved, goes, forgetIt, cancel,
            ),
            p.pageLines(),
            "the question about a backup file with its button, the confirmation, the login that stays, and last the notes' lines",
        )
    }

    // ---- Settings' Delete account ----

    private fun deletionPage(api: FakeAppApi): AccountEndRig.Page = page(api) { m, s -> s.account?.let { DeleteAccountSection(m, s, it) } }

    /** The question on show, read anew. */
    private fun deletion(api: FakeAppApi): DeletionScreen {
        api.script.changed()
        return assertNotNull(api.snapshot.account?.deletion, "rig: Delete account is open")
    }

    @Test
    fun deletingTheAccountEndsWithItsNotesLines() {
        val api = AccountEndRig.api(FakeScene.DELETION)
        AccountEndRig.Caught(api).one()
        api.script.untoldAtDeletion = both
        val screen = deletion(api)
        val p = deletionPage(api)
        val red = p.redOnPage()
        assertEquals(listOf(said(screen.caughtLine), notSaved, messages, goes), red.takeLast(4), "the login, and last of the red lines the notes': $red")
        assertEquals(screen.countLinesAndCaught.map { said(it) }, red.takeLast(screen.countLinesAndCaught.size), "the shared code's lines, whole and in its order")
    }

    // ---- the earlier account under an address ----

    private val eve = "eve@example.com"

    private fun offer(api: FakeAppApi): EarlierAccountKnown? = api.snapshot.earlierAccount

    /** The confirmation before forgetting the earlier account under an address, whose copy this phone keeps. */
    private fun earlierAccountAsked(api: FakeAppApi): AccountEndRig.Page {
        api.script.publicInstance.addAccount(eve, FakeScenes.PASSWORD)
        api.script.earlierAccountKnown = true
        api.script.earlierCopyKept = true
        api.script.earlierCopyUnsent = 0
        api.script.identityFault = true
        val p = page(api) { m, s -> s.earlierAccount?.let { EarlierAccountOffer(m, s, it) } }
        val screen = assertIs<EntryScreen.SignIn>(api.snapshot.entry, "rig: the sign-in")
        p.act { p.m.run({ entry.submitSignIn(screen, eve, FakeScenes.PASSWORD) }) }
        p.press(UiText.of(assertNotNull(offer(api), "rig: the forgetting is offered").forgetLabel).shown())
        assertTrue(assertNotNull(offer(api)).confirming, "rig: its confirmation is on show")
        return p
    }

    private fun confirmForgetting(api: FakeAppApi): String = UiText.of(assertNotNull(offer(api)?.confirmLabel, "rig: the confirmation is on show")).shown()

    @Test
    fun forgettingTheEarlierAccountEndsWithItsNotesLines() {
        val api = AccountEndRig.api(FakeScene.SIGN_IN)
        AccountEndRig.Caught(api).one(account = "earlier:$eve")
        api.script.untoldOfEarlierAccount = both
        val p = earlierAccountAsked(api)
        val always = UiText.of(CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS).shown()
        assertEquals(
            listOf(UiText.of(CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_LOST_ONE).shown(), always, notSaved, messages, goes, confirmForgetting(api), cancel),
            p.pageLines().takeLast(7),
            "the login, that it cannot be undone, and last the notes' lines: ${p.pageLines()}",
        )
        assertFalse(UiText.of(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT, eve).shown() in p.pageLines(), "and nothing says that every change has synced")
        p.press(confirmForgetting(api))
        assertNull(offer(api), "its yes forgets the earlier account")
    }

    @Test
    fun aYesToForgettingTheEarlierAccountCoversNoLineThatCameSince() {
        val api = AccountEndRig.api(FakeScene.SIGN_IN)
        api.script.untoldOfEarlierAccount = one
        val p = earlierAccountAsked(api)
        api.script.untoldOfEarlierAccount = both
        p.press(confirmForgetting(api))
        assertNotNull(offer(api), "the confirmation did not say the second line: nothing is forgotten")
        assertEquals(listOf(notSaved, messages, goes, confirmForgetting(api), cancel), p.pageLines().takeLast(5), "the confirmation is put again and says both")
        p.press(confirmForgetting(api))
        assertNull(offer(api), "and that yes forgets the earlier account")
    }
}
