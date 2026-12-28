package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * This computer keeps notes of what was cut short in a vault until the open vault has shown them. Whatever forgets the
 * account here deletes its notes too. So each question that forgets a server or an account ends with what those notes still
 * have to tell, in the shared code's lines, and never says beside them that every change has synced. A yes covers only the
 * lines its question said: where they are others by then, nothing is forgotten. Where the notes have nothing to tell, the
 * question says nothing of them.
 */
class ForgetQuestionsSayTheNotesLinesTest {
    private class At(val api: FakeDesktopAppApi, val m: TrustModel) {
        val instance: InstanceSnapshot get() = assertNotNull(api.snapshot.instance, "bed: signed in at a server")
        val server: ForgetServerCheck get() = assertNotNull(m.forgetCheck(instance), "bed: the shared code's check")
        val unknown: ForgetUnknownDeletion get() = assertNotNull(m.forgetUnknownCheck(), "bed: the forgetting is offered")

        /** The question of Delete account, read anew. */
        val deletion: DeletionScreen
            get() {
                api.script.changed()
                m.onSnapshot(api.snapshot)
                return assertNotNull(api.snapshot.account?.deletion, "bed: Delete account is open")
            }
    }

    private val pages = ArrayList<RestoreTestKit.Drawn>()

    private val notSaved = UiText.of(CopyKey.UNTOLD_NOT_SAVED).shown()
    private val messages = UiText.of(CopyKey.UNTOLD_MESSAGES).shown()
    private val goes = UiText.of(CopyKey.UNTOLD_GOES).shown()

    /** The keys that the stand-in is told for [notSaved] alone, and for [notSaved] and [messages]. */
    private val one = setOf(CopyKey.UNTOLD_NOT_SAVED)
    private val both = setOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_MESSAGES)

    private val cancel = UiText.of(CopyKey.CANCEL).shown()
    private val forget = UiText.of(CopyKey.FORGET_THIS_SERVER).shown()
    private val deletes = UiText.ph(Placeholder.FORGET_DELETES_COPY).shown()

    @AfterTest
    fun leave() = pages.forEach { it.close() }

    private fun said(line: CopyLine?): String = UiText.of(assertNotNull(line, "bed: the shared code has this line")).shown()

    /** The lines of a question that stand between [address] and the two buttons. */
    private fun under(address: String, question: List<String>): List<String> {
        val at = question.indexOfFirst { withoutWrapMarks(it) == address }
        assertTrue(at >= 0, "bed: the question names the server's address: $question")
        return question.drop(at + 1).dropLast(2)
    }

    private fun at(scene: FakeScene): At {
        val api = FakeScenes.desktopAt(scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        return At(api, m)
    }

    private fun unlocked(): At = at(FakeScene.LOCKED).also { a ->
        a.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "bed: the vault is open")
    }

    /** A login saved while the server does not answer: it waits on this computer. */
    private fun At.changeNotSent() {
        val c = assertNotNull(api.fakeContent, "bed: the vault is open")
        c.setOffline(true)
        val saved = runBlocking { c.saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), null) }
        assertEquals(ActionResult.Ok, saved, "bed: the change is kept here")
    }

    /** [draw] in a window that follows the shared code's snapshots. */
    private fun At.page(draw: @Composable (AppSnapshot) -> Unit): RestoreTestKit.Drawn = RestoreTestKit.Drawn {
        val s by api.snapshots.collectAsState()
        draw(s)
    }.also { pages += it }

    // ---- "Forget this server" ----

    /** The question about the server, and whether it was closed. */
    private inner class Question(val d: RestoreTestKit.Drawn, private val a: At, private val closed: () -> Boolean) {
        /** What it says under the server's address. */
        fun lines(): List<String> = under(a.instance.label.origin, d.lines())

        /** Its yes. Answers whether that closed it. */
        fun yes(): Boolean {
            assertTrue(d.pressLast(forget), "bed: the question's yes takes the press")
            a.m.onSnapshot(a.api.snapshot)
            return closed()
        }
    }

    private fun At.question(): Question {
        var closed = false
        val asked = instance
        val d = RestoreTestKit.Drawn { ForgetServerQuestion(m, asked) { closed = true } }.also { pages += it }
        assertEquals(listOf(cancel, forget), d.lines().takeLast(2), "bed: the question ends with its two buttons")
        return Question(d, this) { closed }
    }

    @Test
    fun theServersQuestionEndsWithItsNotesLines() {
        val a = unlocked()
        a.changeNotSent()
        a.api.script.heldCopiesAtForget(2)
        a.api.script.untoldAtForgetServer = both
        val lines = a.question().lines()
        assertEquals(
            listOf(said(a.server.countLine), said(a.server.heldLine), notSaved, messages, goes), lines.takeLast(5),
            "the change not sent, the vaults kept under Recently removed, and last the notes' lines: $lines",
        )
    }

    @Test
    fun theServersQuestionSaysFirstWhatForgettingDeletesWhereOnlyTheNotesHaveSomethingToTell() {
        val a = unlocked()
        a.api.script.untoldAtForgetServer = one
        val q = a.question()
        assertEquals(listOf(deletes, notSaved, goes), q.lines(), "what forgetting deletes, then the notes' lines")
        assertTrue(q.yes(), "its yes is the answer")
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "the server is forgotten")
    }

    @Test
    fun aYesToTheServersQuestionCoversNoLineThatCameSince() {
        for (first in listOf(emptySet(), one)) {
            val a = unlocked()
            a.api.script.untoldAtForgetServer = first
            val q = a.question()
            a.api.script.untoldAtForgetServer = both
            assertFalse(q.yes(), "the question stays up (it said $first)")
            assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "nothing is forgotten (it said $first)")
            assertEquals(listOf(deletes, notSaved, messages, goes), q.lines(), "and it says both now (it said $first)")
            assertTrue(q.yes(), "that yes is the answer (it said $first)")
            assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "the server is forgotten (it said $first)")
        }
    }

    @Test
    fun theServersQuestionSaysNothingOfNotesWithNothingToTell() {
        val a = unlocked()
        assertEquals(listOf(deletes), a.question().lines(), "only what forgetting deletes")
        a.api.script.heldCopiesAtForget(2)
        assertEquals(listOf(deletes, said(a.server.heldLine)), a.question().lines(), "with the kept vaults last")
    }

    // ---- "Forget the server at the new address" ----

    @Test
    fun theOtherServersQuestionEndsWithItsNotesLinesAndItsYesCoversOnlyThose() {
        val a = at(FakeScene.CARD_MOVE_ALREADY_PINNED)
        fun card() = a.api.snapshot.instance?.card as? InstanceCardState.Moved
        assertTrue(assertNotNull(card(), "bed: the server moved").alreadyPinnedThere, "bed: a server is already known at the new address")
        val there = assertNotNull(card()).toOrigin
        a.api.script.untoldAtForgetServer = one
        val d = a.page { s -> s.instance?.let { InstanceCard(a.m, s, it) } }
        assertTrue(d.press(UiText.ph(Placeholder.FORGET_OTHER_SERVER).shown()), "bed: the card offers it")
        fun lines(): List<String> = under(there, d.topLayerLines())
        assertEquals(listOf(deletes, notSaved, goes), lines(), "what forgetting deletes, then the notes' lines")
        a.api.script.untoldAtForgetServer = both
        assertTrue(d.pressLast(forget), "bed: the question's yes takes the press")
        assertEquals(true, card()?.alreadyPinnedThere, "the question did not say the second line: nothing is forgotten")
        assertEquals(listOf(deletes, notSaved, messages, goes), lines(), "the question stays up and says both")
        assertTrue(d.pressLast(forget), "bed: the question's yes takes the press")
        assertFalse(card()?.alreadyPinnedThere == true, "and that yes forgets the server there")
    }

    // ---- after a deletion that got no answer ----

    private val forgetIt = UiText.ph(Placeholder.FORGET_UNKNOWN_CONFIRM).shown()

    private fun unanswered(): At = unlocked().also {
        it.api.script.deletionOutcomeUnknown = true
        it.m.onSnapshot(it.api.snapshot)
    }

    private fun At.offer(): RestoreTestKit.Drawn = page { s -> ForgetUnknownDeletionOffer(m, s) }

    /** The offer's tap: its second step comes on show. */
    private fun At.ask(d: RestoreTestKit.Drawn) = assertTrue(d.press(said(unknown.offerLine)), "bed: the offer takes the press: ${d.lines()}")

    @Test
    fun theStepAfterAnUnansweredDeletionEndsWithTheNotesLines() {
        val a = unanswered()
        a.changeNotSent()
        a.api.script.heldCopiesAtForget(2)
        a.api.script.untoldAtForgetAfterDeletion = both
        val d = a.offer()
        a.ask(d)
        assertEquals(
            listOf(said(a.unknown.confirmLine), said(a.unknown.unsentLine), said(a.unknown.heldLine), notSaved, messages, goes, cancel, forgetIt), d.lines(),
            "the confirmation, the change not sent, the kept vaults, and last the notes' lines",
        )
    }

    @Test
    fun theStepAfterAnUnansweredDeletionSaysNotThatAllIsSyncedBesideTheNotesLines() {
        val a = unanswered()
        a.api.script.untoldAtForgetAfterDeletion = one
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT, a.unknown.unsentLine.key, "bed: without the notes the step says that every change has synced")
        val d = a.offer()
        a.ask(d)
        assertEquals(listOf(said(a.unknown.confirmLine), notSaved, goes, cancel, forgetIt), d.lines(), "the confirmation, then the notes' lines")
        assertTrue(d.press(forgetIt), "bed: the step's yes takes the press")
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "its yes forgets the account")
    }

    /** On a computer such a yes takes the person back to the offer; its next step says what holds then. */
    @Test
    fun aYesAfterAnUnansweredDeletionCoversNoLineThatCameSince() {
        val a = unanswered()
        a.api.script.untoldAtForgetAfterDeletion = one
        val d = a.offer()
        a.ask(d)
        a.api.script.untoldAtForgetAfterDeletion = both
        assertTrue(d.press(forgetIt), "bed: the step's yes takes the press")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "the step did not say the second line: nothing is forgotten")
        a.ask(d)
        assertEquals(listOf(said(a.unknown.confirmLine), notSaved, messages, goes, cancel, forgetIt), d.lines(), "the step says both now")
        assertTrue(d.press(forgetIt), "bed: the step's yes takes the press")
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "and that yes forgets the account")
    }

    // ---- Settings' Delete account ----

    private val backUpFirst = UiText.ph(Placeholder.DELETION_BACK_UP_FIRST).shown()

    @Test
    fun deletingTheAccountEndsItsLinesWithWhatTheNotesHaveToTell() {
        val a = at(FakeScene.DELETION)
        a.api.script.untoldAtDeletion = both
        val screen = a.deletion
        assertEquals(CopyKey.UNTOLD_GOES, screen.countLinesAndCaught.last().key, "bed: the shared code's lines end with the notes'")
        val lines = a.page { s -> s.account?.let { DeleteAccountSection(a.m, s, it) } }.lines()
        assertEquals(listOf(notSaved, messages, goes), lines.takeWhile { it != backUpFirst }.takeLast(3), "last of what it says before the backup: $lines")
    }

    @Test
    fun deletingTheAccountSaysNothingOfNotesWithNothingToTell() {
        val a = at(FakeScene.DELETION)
        assertEquals(emptyList(), a.deletion.notedLines, "bed: the notes have nothing to tell")
        val lines = a.page { s -> s.account?.let { DeleteAccountSection(a.m, s, it) } }.lines()
        assertTrue(backUpFirst in lines, "bed: the page is drawn: $lines")
        assertEquals(emptyList(), lines.filter { it in setOf(notSaved, messages, goes) }, "nothing of notes")
    }

    // ---- the earlier account under an address ----

    @Test
    fun forgettingTheEarlierAccountEndsWithItsNotesLinesAndItsYesCoversOnlyThose() {
        val eve = "eve@example.com"
        val a = at(FakeScene.SIGN_IN)
        a.api.script.publicInstance.addAccount(eve, FakeScenes.PASSWORD)
        a.api.script.earlierAccountKnown = true
        a.api.script.earlierCopyKept = true
        a.api.script.earlierCopyUnsent = 0
        a.api.script.untoldOfEarlierAccount = one
        a.api.script.identityFault = true
        fun offer(): EarlierAccountKnown? = a.api.snapshot.earlierAccount
        val screen = assertIs<EntryScreen.SignIn>(a.api.snapshot.entry, "bed: the sign-in")
        a.m.run({ entry.submitSignIn(screen, eve, FakeScenes.PASSWORD) })
        val d = a.page { s -> EarlierAccountOffer(a.m, s) }
        assertTrue(d.press(UiText.of(assertNotNull(offer(), "bed: the forgetting is offered").forgetLabel).shown()), "bed: the offer takes the press")
        val always = UiText.of(CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS).shown()
        val confirm = UiText.of(assertNotNull(offer()?.confirmLabel, "bed: its second step is on show")).shown()
        assertEquals(listOf(always, notSaved, goes, cancel, confirm), d.lines().takeLast(5), "the notes' lines are the last: ${d.lines()}")
        assertFalse(UiText.of(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT).shown() in d.lines(), "and nothing says that every change has synced")
        a.api.script.untoldOfEarlierAccount = both
        assertTrue(d.press(confirm), "bed: the step's yes takes the press")
        assertNotNull(offer(), "the step did not say the second line: nothing is forgotten")
        assertEquals(listOf(always, notSaved, messages, goes, cancel, confirm), d.lines().takeLast(6), "the step is put again and says both")
        assertTrue(d.press(confirm), "bed: the step's yes takes the press")
        assertNull(offer(), "and that yes forgets the earlier account")
    }
}
