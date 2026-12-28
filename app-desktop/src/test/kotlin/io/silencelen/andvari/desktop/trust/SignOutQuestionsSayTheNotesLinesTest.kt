package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * This computer keeps notes of what was cut short in a vault until the open vault has shown them. A sign-out deletes what
 * they hold of an editor's work that wasn't saved, of a password andvari made, and of earlier messages. So every question
 * that signs out ends its own lines with what the notes still have to tell of these, in the shared code's lines: in
 * Settings, on the lock screen, for the account its server signed out, over a copy that can't be opened, and before the
 * switch to another server. Where a second question follows, it says them again. A yes covers only the lines its question
 * said: where they are others by then, nobody is signed out, and the question says the ones that hold now. Where the notes
 * have nothing to tell, the question says nothing of them.
 */
internal class SignOutQuestionsSayTheNotesLinesTest : RestoreTestKit() {
    /** The stand-in's computer. */
    private inner class At(val api: FakeDesktopAppApi) {
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, faultLog = keptFaultLog)
        val check: SignOutCheck get() = assertNotNull(api.signOutCheck(), "bed: a sign-out can be asked for")

        init {
            m.onSnapshot(api.snapshot)
        }

        fun lock() {
            api.lock()
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "bed: locked")
        }

        /** A login saved while the server does not answer: it waits on this computer. */
        fun changeNotSent() {
            val c = assertNotNull(api.fakeContent, "bed: the vault is open")
            c.setOffline(true)
            val saved = runBlocking { c.saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), null) }
            assertEquals(ActionResult.Ok, saved, "bed: the change is kept here")
        }
    }

    private val pages = ArrayList<Drawn>()

    private val title = ph(Placeholder.SIGN_OUT_CONFIRM)
    private val again = ph(Placeholder.SIGN_OUT_SECOND_CONFIRM)
    private val stay = ph(Placeholder.STAY_SIGNED_IN)
    private val signOut = ph(Placeholder.SIGN_OUT)
    private val anyway = ph(Placeholder.SIGN_OUT_ALL_THE_SAME)

    private val notSaved = UiText.of(CopyKey.UNTOLD_NOT_SAVED).shown()
    private val newPassword = UiText.of(CopyKey.UNTOLD_NEW_PASSWORD).shown()
    private val messages = UiText.of(CopyKey.UNTOLD_MESSAGES).shown()
    private val goes = UiText.of(CopyKey.UNTOLD_GOES).shown()

    /** The keys that the stand-in is told for [notSaved] alone, and for all that a sign-out deletes. */
    private val one = setOf(CopyKey.UNTOLD_NOT_SAVED)
    private val all = setOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_NEW_PASSWORD, CopyKey.UNTOLD_MESSAGES)
    private val allOfThem = listOf(notSaved, newPassword, messages, goes)

    @AfterTest
    fun leave() = pages.forEach { it.close() }

    private fun said(line: CopyLine?): String = UiText.of(assertNotNull(line, "bed: the shared code has this line")).shown()

    private fun at(scene: FakeScene = FakeScene.VAULTS): At = At(FakeScenes.desktopAt(scene))

    /** [draw] in a window that follows the shared code's snapshots. */
    private fun At.window(draw: @Composable (AppSnapshot) -> Unit): Drawn = Drawn {
        val s by api.snapshots.collectAsState()
        draw(s)
    }.also { pages += it }

    /** Settings' and the lock screen's question, and how often it closed. */
    private fun At.question(closed: () -> Unit = {}): Drawn = window { s -> SignOutQuestion(m, null, s, closed) }

    private fun Drawn.presses(button: String) = assertTrue(press(button), "bed: \"$button\" takes the press: ${lines()}")

    /** What the question says above its [buttons]. In a narrow window these stand one under the other, the last one first. */
    private fun Drawn.above(vararg buttons: String): List<String> {
        val lines = lines()
        assertEquals(buttons.toSet(), lines.takeLast(buttons.size).toSet(), "bed: its buttons are the last: $lines")
        return lines.dropLast(buttons.size)
    }

    // ---- Settings and the lock screen ----

    @Test
    fun whereNothingElseIsLostTheQuestionSaysThemAndItsYesSignsOut() {
        val a = at()
        a.api.script.untoldAtSignOut = all
        var closed = 0
        val d = a.question { closed++ }
        assertEquals(listOf(title) + allOfThem, d.above(stay, signOut), "the notes' lines, and nothing more")
        d.presses(signOut)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "its one yes signs out")
        assertEquals(1, closed, "and closes it")
    }

    /** Nobody can tell what is in a note that can't be read, and the question says so. */
    @Test
    fun aNoteThatCannotBeReadIsSaidToo() {
        val a = at()
        a.api.script.untoldAtSignOut = setOf(CopyKey.UNTOLD_UNKNOWN)
        val d = a.question()
        assertEquals(listOf(title, UiText.of(CopyKey.UNTOLD_UNKNOWN).shown(), goes), d.above(stay, signOut), "what andvari can't read, and nothing more")
        d.presses(signOut)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "its one yes signs out")
    }

    @Test
    fun overAChangeNotSentBothQuestionsSayThemLast() {
        val a = at()
        a.changeNotSent()
        a.api.script.heldCopiesAtSignOut(2)
        a.api.script.untoldAtSignOut = all
        val d = a.question()
        val lines = listOf(said(a.check.line), said(a.check.heldLine)) + allOfThem
        assertEquals(
            listOf(title) + lines, d.above(stay, said(a.check.sendFirstLabel), signOut),
            "the change not sent, the vaults kept under Recently removed, and last the notes' lines",
        )
        d.presses(signOut)
        assertEquals(listOf(again) + lines, d.above(stay, anyway), "the second question says each of them again")
        d.presses(anyway)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "its yes signs out")
    }

    @Test
    fun onTheLockScreenBothQuestionsSayThem() {
        val a = at()
        a.lock()
        a.api.script.untoldAtSignOut = one
        val d = a.question()
        val cannotTell = said(a.check.line)
        assertEquals(listOf(title, cannotTell, notSaved, goes), d.above(stay, signOut), "that this computer can't tell what waits, then the notes' lines")
        d.presses(signOut)
        assertEquals(listOf(again, cannotTell, notSaved, goes), d.above(stay, anyway), "the second question says them again")
        d.presses(anyway)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "its yes signs out")
    }

    /** Over the shared code's real engine: a lock comes while a new item's editor holds work, and the next question is the lock screen's. */
    @Test
    fun workThatALockCutInAnEditorIsSaidByTheLockScreensQuestion() {
        val w = atRest("notes-at-sign-out")
        val c = assertNotNull(w.m.content.value, "bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        lock(w)
        assertEquals(AppPhase.LOCKED, w.api.snapshot.phase, "bed: the lock screen")
        val d = Drawn { SignOutQuestion(w.m, null, w.api.snapshot) {} }.also { pages += it }
        assertEquals(listOf(notSaved, goes), d.above(stay, signOut).takeLast(2), "the question ends with the editor's work that wasn't saved: ${d.lines()}")
        d.presses(signOut)
        assertEquals(listOf(notSaved, goes), d.above(stay, anyway).takeLast(2), "and so does the second: ${d.lines()}")
        d.presses(anyway)
        assertTrue(until { w.api.snapshot.phase == AppPhase.ENTRY }, "its yes signs out")
    }

    // ---- the account its server signed out ----

    @Test
    fun theQuestionOfAnAccountItsServerSignedOutSaysThem() {
        val a = at()
        a.api.script.sessionEndedByServer()
        a.m.signInAgain()
        a.m.onSnapshot(a.api.snapshot)
        val kept = assertNotNull(a.api.snapshot.keptSignedOut, "bed: this computer keeps the account")
        a.api.script.untoldAtSignOut = one
        val lines = a.window { s -> SignOutQuestion(a.m, kept, s) {} }.above(stay, signOut)
        assertEquals(listOf(said(a.check.line), notSaved, goes), lines.takeLast(3), "that this computer can't tell what waits, and last the notes' lines: $lines")
    }

    // ---- a copy that can't be opened ----

    @Test
    fun overACopyThatCannotBeOpenedTheyComeRightAfterItsLine() {
        val a = at()
        a.lock()
        a.api.script.openingFails(true)
        a.api.script.untoldAtSignOut = all
        val d = a.question()
        val delete = said(a.check.deleteCopyLabel)
        assertEquals(
            listOf(title, said(a.check.unopenableLine)) + allOfThem, d.above(stay, said(a.check.tryAgainLabel), delete),
            "that the copy can't be opened, and then the notes' lines",
        )
        d.presses(delete)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "the second answer signs out")
    }

    // ---- the switch to another server ----

    private val cancel = UiText.of(CopyKey.CANCEL).shown()
    private val switchAnyway = ph(Placeholder.SWITCH_ALL_THE_SAME)

    private fun opened(a: At): OpenedInvite.OtherInstance =
        assertIs<OpenedInvite.OtherInstance>(assertNotNull(a.api.snapshot.account, "bed: signed in").opened, "bed: an invitation for another server is open")

    private fun At.invitation(): Drawn {
        val opened = opened(this)
        return window { s -> if (s.account?.opened != null) OtherInstanceWindow(m, s, opened) }
    }

    @Test
    fun whereNothingElseIsLostTheSwitchSaysThemAndSwitchesAtOnce() {
        val a = at(FakeScene.OPENED_OTHER_INSTANCE)
        a.api.script.untoldAtSignOut = all
        val switch = said(opened(a).switchLabel)
        val d = a.invitation()
        assertEquals(allOfThem, d.above(cancel, switch).takeLast(4), "the notes' lines are the last: ${d.lines()}")
        d.presses(switch)
        assertNull(a.api.snapshot.account, "one press switches")
    }

    @Test
    fun overAChangeNotSentTheSwitchsSecondQuestionSaysThemToo() {
        val a = at(FakeScene.OPENED_OTHER_INSTANCE)
        a.changeNotSent()
        a.api.script.untoldAtSignOut = one
        val lines = listOf(said(a.check.line), notSaved, goes)
        val switch = said(opened(a).switchLabel)
        val d = a.invitation()
        assertEquals(lines, d.above(cancel, said(a.check.sendFirstLabel), switch).takeLast(3), "the change not sent, and last the notes' lines: ${d.lines()}")
        d.presses(switch)
        assertEquals(listOf(ph(Placeholder.SWITCH_SECOND_CONFIRM)) + lines, d.above(cancel, switchAnyway), "the second question says them again")
        d.presses(switchAnyway)
        assertNull(a.api.snapshot.account, "its yes switches")
    }

    // ---- a yes covers what its question said ----

    @Test
    fun aYesCoversNoLineThatCameSince() {
        val refused = UiText.of(CopyKey.UNSENT_NOT_CONFIRMED).shown()
        for (first in listOf(one, emptySet())) {
            val a = at()
            a.api.script.untoldAtSignOut = first
            val d = a.question()
            a.api.script.untoldAtSignOut = all
            d.presses(signOut)
            assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "nobody is signed out (it said $first)")
            val now = d.lines()
            assertEquals(
                listOf(title) + allOfThem + refused to setOf(stay, signOut), now.dropLast(2) to now.takeLast(2).toSet(),
                "the question stays up and says each now, above its own two buttons (it said $first)",
            )
            d.presses(signOut)
            assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "and that yes signs out (it said $first)")
        }
    }

    @Test
    fun aQuestionSaysNothingOfNotesWithNothingToTell() {
        val a = at()
        val d = a.question()
        assertEquals(listOf(title), d.above(stay, signOut), "its title, and nothing more")
        d.presses(signOut)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase, "its one yes signs out")
    }
}
