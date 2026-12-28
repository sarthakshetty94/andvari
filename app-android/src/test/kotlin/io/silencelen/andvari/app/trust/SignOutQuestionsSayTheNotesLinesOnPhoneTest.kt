package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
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

/**
 * This phone keeps notes of what was cut short in a vault until the open vault has shown them. A sign-out deletes what they
 * hold of an editor's work that wasn't saved, of a password andvari made, and of earlier messages. So every question that
 * signs out ends its own lines with what the notes still have to tell of these, in the shared code's lines: in Settings, on
 * the lock screen, for the account its server signed out, over a copy that can't be opened, and before the switch to another
 * server. Where a second question follows, it says them again. A yes covers only the lines its question said: where they are
 * others by then, nobody is signed out, and the question says the ones that hold now. Where the notes have nothing to tell,
 * the question says nothing of them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class SignOutQuestionsSayTheNotesLinesOnPhoneTest {
    private val pages = ArrayList<AccountEndRig.Drawn>()
    private val rig = EngineOnPhoneRig()

    private val signOut = UiText.ph(Placeholder.SIGN_OUT).shown()
    private val anyway = UiText.ph(Placeholder.SIGN_OUT_ALL_THE_SAME).shown()
    private val removes = UiText.ph(Placeholder.SIGN_OUT_BODY).shown()

    private val notSaved = UiText.of(CopyKey.UNTOLD_NOT_SAVED).shown()
    private val newPassword = UiText.of(CopyKey.UNTOLD_NEW_PASSWORD).shown()
    private val messages = UiText.of(CopyKey.UNTOLD_MESSAGES).shown()
    private val goes = UiText.of(CopyKey.UNTOLD_GOES).shown()

    /** The keys that the stand-in is told for [notSaved] alone, and for all that a sign-out deletes. */
    private val one = setOf(CopyKey.UNTOLD_NOT_SAVED)
    private val all = setOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_NEW_PASSWORD, CopyKey.UNTOLD_MESSAGES)
    private val allOfThem = listOf(notSaved, newPassword, messages, goes)

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() {
        pages.forEach { it.close() }
        rig.close()
        AccountEndRig.Caught.forgetTheQueue()
    }

    private fun said(line: CopyLine?): String = UiText.of(assertNotNull(line, "rig: the shared code has this line")).shown()

    private fun check(api: FakeAppApi): SignOutCheck = assertNotNull(api.signOutCheck(), "rig: a sign-out can be asked for")

    /** [draw] on a page of its own, each piece under the one before. */
    private fun page(m: TrustModel, draw: @Composable (TrustModel, AppSnapshot) -> Unit): AccountEndRig.Drawn =
        AccountEndRig.Drawn(m) { model, s -> Column { draw(model, s) } }.also { pages += it }

    /** The sign-out button of Settings and of the lock screen. */
    private fun page(api: FakeAppApi): AccountEndRig.Drawn = page(AccountEndRig.model(api)) { m, s -> SignOutButton(m, s) }

    /** What the question says between its title and its last [buttons] buttons. */
    private fun question(p: AccountEndRig.Drawn, buttons: Int = 2): List<String> = p.questionLines().drop(1).dropLast(buttons)

    // ---- Settings and the lock screen ----

    @Test
    fun whereNothingElseIsLostTheQuestionSaysThemAndItsYesSignsOut() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        api.script.untoldAtSignOut = all
        val p = page(api)
        p.press(signOut)
        assertEquals(listOf(removes) + allOfThem, question(p), "what signing out removes, then the notes' lines")
        for (line in allOfThem) assertEquals(p.errorColor, p.questionColor(line), "in the color of what is lost: $line")
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its one yes signs out")
        ComposeLiveness.assertLive("the sign-out")
    }

    /** Nobody can tell what is in a note that can't be read, and the question says so. */
    @Test
    fun aNoteThatCannotBeReadIsSaidToo() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        api.script.untoldAtSignOut = setOf(CopyKey.UNTOLD_UNKNOWN)
        val p = page(api)
        p.press(signOut)
        val unknown = UiText.of(CopyKey.UNTOLD_UNKNOWN).shown()
        assertEquals(listOf(removes, unknown, goes), question(p), "what signing out removes, then what andvari can't read")
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its one yes signs out")
    }

    @Test
    fun overAChangeNotSentBothQuestionsSayThemLast() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.changeNotSent(api)
        api.script.heldCopiesAtSignOut(2)
        api.script.untoldAtSignOut = all
        val p = page(api)
        p.press(signOut)
        val check = check(api)
        val lines = listOf(said(check.line), said(check.heldLine)) + allOfThem
        assertEquals(listOf(removes) + lines + said(check.sendFirstLabel), question(p), "the change not sent, the vaults kept under Recently removed, and last the notes' lines")
        p.answer(signOut)
        assertEquals(lines, question(p), "the second question says each of them again")
        for (line in lines) assertEquals(p.errorColor, p.questionColor(line), "in the same color: $line")
        p.answer(anyway)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its yes signs out")
    }

    @Test
    fun onTheLockScreenBothQuestionsSayThem() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        api.lock()
        api.script.untoldAtSignOut = one
        val p = page(api)
        p.press(signOut)
        val cannotTell = said(check(api).line)
        assertEquals(listOf(removes, cannotTell, notSaved, goes), question(p), "that the phone can't tell what waits, then the notes' lines")
        p.answer(signOut)
        assertEquals(listOf(cannotTell, notSaved, goes), question(p), "the second question says them again")
        p.answer(anyway)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its yes signs out")
    }

    /** Over the shared code's real engine: a lock comes while a new item's editor holds work, and the next question is the lock screen's. */
    @Test
    fun workThatALockCutInAnEditorIsSaidByTheLockScreensQuestion() {
        val phone = rig.Phone()
        phone.signUp()
        // Opened once more after the sign-up, the vault's copy is kept on the phone.
        phone.lock()
        phone.open()
        val c = assertNotNull(phone.m.content.value, "rig: the vault's content")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        phone.lock()
        assertEquals(AppPhase.LOCKED, phone.api.snapshot.phase, "rig: the lock screen")
        val p = page(phone.m) { m, s -> SignOutButton(m, s) }
        p.press(signOut)
        assertEquals(listOf(notSaved, goes), question(p).takeLast(2), "the question ends with the editor's work that wasn't saved: ${p.questionLines()}")
        p.answer(signOut)
        assertEquals(listOf(notSaved, goes), question(p).takeLast(2), "and so does the second: ${p.questionLines()}")
        p.answer(anyway)
        assertEquals(AppPhase.ENTRY, phone.api.snapshot.phase, "its yes signs out")
    }

    // ---- the account its server signed out ----

    @Test
    fun theQuestionOfAnAccountItsServerSignedOutSaysThem() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        api.script.sessionEndedByServer()
        api.signInAgain(assertNotNull(api.snapshot.locked, "rig: the server's end leads to the lock screen"))
        assertNotNull(api.snapshot.keptSignedOut, "rig: the phone keeps the account")
        api.script.untoldAtSignOut = one
        val p = page(AccountEndRig.model(api)) { m, s -> s.keptSignedOut?.let { KeptAccountSignOut(m, s, it) } }
        p.press(UiText.ph(Placeholder.KEPT_ACCOUNT_SIGN_OUT).shown())
        assertEquals(listOf(said(check(api).line), notSaved, goes), question(p).takeLast(3), "that the phone can't tell what waits, and last the notes' lines: ${p.questionLines()}")
    }

    // ---- a copy that can't be opened ----

    @Test
    fun overACopyThatCannotBeOpenedTheyComeAfterTheLogin() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        AccountEndRig.Caught(api).one()
        api.lock()
        api.script.openingFails(true)
        api.script.untoldAtSignOut = all
        val p = page(api)
        p.press(signOut)
        val check = check(api)
        val answers = listOf(said(check.tryAgainLabel), said(check.deleteCopyLabel))
        assertEquals(
            listOf(said(check.unopenableLine), UiText.ph(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_ONE).shown()) + allOfThem + answers, question(p, buttons = 1),
            "that the copy can't be opened, the login, the notes' lines, and then the two answers",
        )
        for (line in allOfThem) assertEquals(p.errorColor, p.questionColor(line), "in the color of what is lost: $line")
        p.answer(answers.last())
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the second answer signs out")
    }

    // ---- the switch to another server ----

    private val switchAnyway = UiText.ph(Placeholder.SWITCH_ALL_THE_SAME).shown()

    private fun opened(api: FakeAppApi): OpenedInvite.OtherInstance =
        assertIs<OpenedInvite.OtherInstance>(assertNotNull(api.snapshot.account, "rig: signed in").opened, "rig: an invitation for another server is open")

    private fun invitation(api: FakeAppApi): AccountEndRig.Drawn =
        page(AccountEndRig.model(api)) { m, s -> s.account?.opened?.let { OpenedInviteView(m, s, it) } }

    @Test
    fun whereNothingElseIsLostTheSwitchSaysThemAndSwitchesAtOnce() {
        val api = AccountEndRig.api(FakeScene.OPENED_OTHER_INSTANCE)
        api.script.untoldAtSignOut = all
        val switch = said(opened(api).switchLabel)
        val p = invitation(api)
        assertEquals(allOfThem, p.pageLines().takeWhile { it != switch }.takeLast(4), "the notes' lines stand right above the switch: ${p.pageLines()}")
        p.press(switch)
        assertNull(api.snapshot.account, "one press switches")
    }

    @Test
    fun overAChangeNotSentTheSwitchsSecondQuestionSaysThemToo() {
        val api = AccountEndRig.api(FakeScene.OPENED_OTHER_INSTANCE)
        AccountEndRig.changeNotSent(api)
        api.script.untoldAtSignOut = one
        val lines = listOf(said(check(api).line), notSaved, goes)
        val switch = said(opened(api).switchLabel)
        val p = invitation(api)
        val sendFirst = said(check(api).sendFirstLabel)
        assertEquals(lines + sendFirst, p.pageLines().takeWhile { it != switch }.takeLast(4), "the change not sent, the notes' lines, and the offer to send first: ${p.pageLines()}")
        p.press(switch)
        assertEquals(lines, question(p), "the second question says them again")
        p.answer(switchAnyway)
        assertNull(api.snapshot.account, "its yes switches")
    }

    // ---- a yes covers what its question said ----

    @Test
    fun aYesCoversNoLineThatCameSince() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        api.script.untoldAtSignOut = one
        val p = page(api)
        p.press(signOut)
        api.script.untoldAtSignOut = all
        p.answer(signOut)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the question did not say the other lines: nobody is signed out")
        assertEquals(listOf(removes) + allOfThem, question(p), "the question is put again and says each")
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and that yes signs out")
    }

    /** The question opened with nothing to tell, and its yes covers only that, not a note taken while the question stands. */
    @Test
    fun aYesToAQuestionThatSaidNothingCoversNoLineThatCameSince() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val p = page(api)
        p.press(signOut)
        assertEquals(listOf(removes), question(p), "rig: nothing is to say as the question opens")
        api.script.untoldAtSignOut = one
        p.answer(signOut)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "nobody is signed out")
        assertEquals(listOf(removes, notSaved, goes), question(p), "the question is put again and says it")
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and that yes signs out")
    }

    @Test
    fun aQuestionSaysNothingOfNotesWithNothingToTell() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val p = page(api)
        p.press(signOut)
        assertEquals(listOf(removes), question(p), "what signing out removes, and nothing more")
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its one yes signs out")
    }
}
