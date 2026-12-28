package io.silencelen.andvari.app.trust

import android.content.Context
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.ExternalExcursion
import io.silencelen.andvari.app.passkey.ProviderWatch
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkLateCancel
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LateRecoveryResult
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.WaitingKind
import io.silencelen.andvari.core.app.WaitingKnown
import io.silencelen.andvari.core.app.WaitingUndo
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeMember
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.autofill.AppFillGate
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Some lines are told once: the press beside them puts them away for good. Such a press counts only once it has stood
 * in its place for a second, with nothing taken from over it meanwhile. Until then it takes a tap or a screen reader's
 * action and does nothing. So the second tap of a double tap, or a tap meant for what stood there before, ends nothing
 * that nobody has read. The presses in the rows of the logins that autofill caught or saved, and those for their whole
 * list, wait the same way. So do the undo of a change to a shared vault, the button of its question, the two presses of
 * the passkeys notice, and both ways out of the page of an approved device link. What goes from over them takes a moment
 * to leave the screen, so they wait half a second longer then, and also as the app opens, as one of its windows comes up
 * or moves, and as the phone is turned.
 *
 * The whole app is drawn, over the shared code's stand-in. Each press that comes too early is followed by one that
 * counts, in the same drawing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w411dp-h3000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LinesToldOnceTest {
    private val close = UiText.ph(Placeholder.CLOSE).shown()
    private val dismiss = UiText.ph(Placeholder.DISMISS).shown()
    private val save = UiText.ph(Placeholder.PENDING_SAVE_SAVE).shown()
    private val dontSave = UiText.ph(Placeholder.PENDING_SAVE_DISCARD).shown()
    private val undo = UiText.ph(Placeholder.APPLIED_SAVE_UNDO).shown()
    private val undoAll = UiText.ph(Placeholder.APPLIED_SAVES_UNDO_ALL).shown()
    private val done = UiText.ph(Placeholder.APPLIED_SAVES_DISMISS).shown()
    private val remove = UiText.ph(Placeholder.VAULT_REMOVE_MEMBER).shown()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    /** Each window is closed before the test ends, so nothing its drawing started outlives the test. */
    @After
    fun closeTheWindows() = WholeAppOnPhone.closeAll()

    // ---- the vault's notice ----

    @Test
    fun aTapOnItsCloseCountsOnlyOnceTheNoticeStoodForASecond() = notice().assertItsSecondBeginsOnceThatIsGone("the app opened")

    @Test
    fun aScreenReadersActionOnItsCloseCountsOnlyOnceTheNoticeStoodForASecond() =
        notice().assertItsSecondBeginsOnceThatIsGone("the app opened", WholeAppOnPhone::act)

    @Test
    fun aTapCountsFromTheMomentTheFingerLands() {
        val t = notice()
        t.phone.later(200)
        t.phone.lands(t.itsClose())
        t.phone.later(1_400)
        t.phone.lifts()
        t.assertStands("a finger that landed at 0.2 s and lifted at 1.6 s leaves the line")
        t.phone.tap(t.itsClose())
        t.assertGone("a finger that landed at 1.6 s puts it away")
    }

    /** A notice can wait behind an older one, and comes up in its place once that one has stood for ten seconds. */
    @Test
    fun aFingerOnTheOlderNoticesCloseLeavesTheNextOneThatComesUpUnderIt() {
        val older = noticeBefore(LockCutKind.SAVE)
        val phone = older.phone
        phone.seconds(9)
        val finger = older.itsClose()
        phone.lands(finger)
        older.assertStands("bed: the older notice still stands")
        phone.seconds(1)
        phone.settle()
        val next = older.next()
        next.assertStands("bed: the next notice is drawn")
        assertTrue(next.itsClose().bounds.contains(finger.middle), "bed: its Close stands under the finger: ${next.itsClose().bounds}, ${finger.middle}")
        phone.lifts()
        next.assertStands("a finger that landed on the older notice's Close leaves the next one")
        phone.later(1_100)
        phone.tap(next.itsClose())
        next.assertGone("its own Close puts it away")
    }

    @Test
    fun aPressOnACloseThatIsStillDrawnLeavesTheCutSaveThatCameUp() = assertThePressOnTheOlderCloseLeavesA(LockCutKind.SAVE)

    /** This line is said once and never again, so it must not go unread. */
    @Test
    fun aPressOnACloseThatIsStillDrawnLeavesTheWaitingOfferThatCameUp() = assertThePressOnTheOlderCloseLeavesA(LockCutKind.OFFER_WAITING)

    private fun assertThePressOnTheOlderCloseLeavesA(kind: LockCutKind) {
        val older = noticeBefore(kind)
        val press = older.itsClose()
        older.phone.seconds(10)
        val next = older.next()
        assertTrue(older.phone.draws(older.line), "bed: the next notice came up, and the older one is still drawn: ${older.phone.texts()}")
        older.phone.act(press)
        next.assertStands("the next notice stands after a press on the older one's Close")
    }

    @Test
    fun theNextNoticeGoesWithItsOwnCloseOnceItStoodForASecond() {
        val older = noticeBefore(LockCutKind.SAVE)
        older.phone.seconds(10)
        older.phone.settle()
        val next = older.next()
        next.assertStands("bed: the next notice is drawn")
        next.assertItsSecondBeginsNow("the new line was drawn")
    }

    @Test
    fun withNothingWaitingANoticeThatCountsAsShownGoesWithItsClose() {
        val t = noticeBefore(null)
        t.phone.seconds(10)
        t.phone.settle()
        t.assertStands("bed: it still stands")
        t.phone.tap(t.itsClose())
        t.assertGone("its Close puts it away")
    }

    // ---- what begins the second anew ----

    @Test
    fun onceADialogWentFromOverTheNoticeItsCloseWaitsAgain() {
        val t = notice()
        t.phone.later(5_000)
        val file = "name,url,username,password\nShop,https://shop.example,ada,pw-1\n".encodeToByteArray()
        assertEquals(ActionResult.Ok, runBlocking { t.content.importCsv(file) }, "bed: a file is read for the import")
        t.phone.settle()
        assertEquals(2, t.phone.windows, "bed: the import's dialog stands over the page")
        t.phone.later(5_000)
        t.phone.tap(t.phone.press(UiText.of(CopyKey.CANCEL).shown()))
        assertEquals(1, t.phone.windows, "bed: the dialog went")
        t.assertStands("bed: the notice is still there")
        t.assertItsSecondBeginsOnceThatIsGone("the dialog went")
    }

    @Test
    fun onceAMenuWentFromOverTheNoticeItsCloseWaitsAgain() {
        val t = notice(logins = 2)
        t.phone.later(5_000)
        t.phone.tap(t.phone.press(sortWords(recent = false).shown()))
        assertEquals(2, t.phone.windows, "bed: the list's sort menu stands over the page")
        t.phone.later(5_000)
        t.phone.touchOutsideTheMenu()
        assertEquals(1, t.phone.windows, "bed: the menu went")
        t.assertItsSecondBeginsOnceThatIsGone("the menu went")
    }

    @Test
    fun onceTheAppCameBackToTheFrontTheNoticesCloseWaitsAgain() {
        val t = notice()
        t.phone.later(5_000)
        t.phone.leavesAndComesBack()
        t.assertItsSecondBeginsOnceThatIsGone("the app came back to the front")
    }

    /** The phone can end the activity of an app that stands behind another one, and makes it anew as the app comes back. */
    @Test
    fun onceTheAppCameBackMadeAnewTheNoticesCloseWaitsAgain() {
        val t = notice()
        t.phone.later(5_000)
        t.phone.comesBackMadeAnew()
        t.assertItsSecondBeginsOnceThatIsGone("the app came back made anew")
    }

    /**
     * The phone can end the whole app while another one stands in front, and start it anew as the person comes back. What it
     * draws first can then be such a line.
     */
    @Test
    fun onceThePhoneStartedTheAppAnewTheDismissOfALineThatItOpensWithWaits() {
        val api = vaults()
        api.script.policyCopyRemoved(notSent = 2, unsure = 1, serverName = "Home")
        val notice = assertNotNull(api.snapshot.policyWipe, "bed: the removal is told")
        val phone = WholeAppOnPhone(api)
        phone.later(5_000)
        assertTheirDismissWaits(phone.startedAnew(), policyWipeLines(notice)) { api.snapshot.policyWipe != null }
    }

    /** The phone gives a window the focus as it opens, while it can still be coming up. */
    @Test
    fun onceTheAppsWindowGotTheFocusAsItOpenedTheNoticesCloseWaits() {
        val t = notice()
        t.phone.later(400)
        t.phone.topmostWindowGetsTheFocus()
        t.assertItsSecondBeginsOnceThatIsGone("the window got the focus")
    }

    /** The app lays its page out anew at once, and the phone still moves it into place after that. */
    @Test
    fun onceThePhoneWasTurnedTheNoticesCloseWaitsAgain() {
        val t = notice()
        t.phone.later(5_000)
        val before = t.itsClose().bounds
        t.phone.turns()
        assertEquals(before, t.itsClose().bounds, "bed: the Close stands where it stood")
        t.assertItsSecondBeginsOnceThatIsGone("the phone was turned")
    }

    /** What the phone shows while the app starts goes only once the app has drawn its page, and that can take a while. */
    @Test
    fun onceTheAppDrewItsFirstFrameTheNoticesCloseWaits() =
        notice(firstFrameTakes = 500).assertItsSecondBeginsOnceThatIsGone("the app drew its first frame")

    /** The phone turns what it shows only once the app has drawn the page for that. */
    @Test
    fun onceTheAppDrewThePageForTheTurnedPhoneTheNoticesCloseWaitsAgain() {
        val t = notice()
        t.phone.later(5_000)
        t.phone.turns(frameTakes = 500)
        t.assertItsSecondBeginsOnceThatIsGone("the app drew the page for the turned phone")
    }

    /** The phone has a frame a little after the app started to draw it. The very first one can take the longest. */
    @Test
    fun onceThePhoneHasTheAppsFirstFrameTheNoticesCloseWaits() =
        notice(thePhoneHasItAfter = 500).assertItsSecondBeginsOnceThatIsGone("the phone had the app's first frame")

    /** The app can hear of the turn, and draw a frame for it, before its window has its new size. */
    @Test
    fun onceTheAppDrewThePageInItsNewSizeTheNoticesCloseWaitsAgain() {
        val t = notice()
        t.phone.later(5_000)
        t.phone.turns()
        t.phone.later(100)
        t.phone.getsAnotherWidth(frameTakes = 400, thePhoneHasItAfter = 300)
        t.assertItsSecondBeginsOnceThatIsGone("the phone had the page in its new size")
    }

    /** Another app stood in front so long that the phone stopped this one. */
    @Test
    fun onceTheAppDrewThePageAsItCameBackTheNoticesCloseWaitsAgain() {
        val t = notice()
        t.phone.later(5_000)
        t.phone.isStoppedAndComesBack(frameTakes = 500, thePhoneHasItAfter = 300)
        t.assertItsSecondBeginsOnceThatIsGone("the phone had the page as the app came back")
    }

    /** Its fingerprint prompt, for example. */
    @Test
    fun onceAWindowOfThePhonesOwnWentFromOverTheNoticeItsCloseWaitsAgain() {
        val t = notice()
        t.phone.later(5_000)
        t.phone.aWindowOfThePhonesComesAndGoes()
        t.assertItsSecondBeginsOnceThatIsGone("the phone's window went")
    }

    /** The search field stands right under the notice, so the phone's small window with Paste can lie over the Close. */
    @Test
    fun onceThePhonesPasteWentFromOverTheNoticeItsCloseWaitsAgain() {
        val t = notice()
        t.phone.longPressesItsField()
        t.phone.later(5_000)
        t.phone.pressesByTheField("Paste")
        assertEquals("river", t.content.state.query, "bed: the field has what was pasted")
        t.assertItsSecondBeginsOnceThatIsGone("Paste was pressed")
    }

    /** With Select all, the phone's small window goes, too, and comes up anew with other presses. */
    @Test
    fun onceThePhonesSelectAllWentFromOverTheNoticeItsCloseWaitsAgain() {
        val t = notice()
        t.phone.longPressesItsField()
        t.phone.pressesByTheField("Paste")
        t.phone.longPressesItsField()
        t.phone.later(5_000)
        t.phone.pressesByTheField("Select all")
        t.assertItsSecondBeginsOnceThatIsGone("Select all was pressed")
    }

    /** The page moves only a little, so that the press is still on the screen. */
    @Test
    @Config(qualifiers = "w411dp-h900dp")
    fun onceThePageWasScrolledTheNoticesCloseWaitsAgain() {
        val t = notice(logins = 30)
        t.phone.later(5_000)
        val before = t.itsClose().middle
        t.phone.scrolls(24f)
        val after = t.itsClose().middle
        assertTrue(after.y < before.y, "bed: the Close moved with the page: $before, $after")
        t.assertItsSecondBeginsNow("the page was scrolled")
    }

    /** There, a finger's place on the screen and its place in the window don't match. */
    @Test
    fun inAWindowThatThePhoneDrawsSmallerATapCountsOnlyOnceTheNoticeStoodForASecond() {
        val t = notice()
        t.phone.drawnAt = 0.6f
        t.assertItsSecondBeginsOnceThatIsGone("the app opened")
    }

    // ---- rows that come up under the finger ----

    @Test
    fun aDoubleTapOnTheUpperOfTwoRefusedChangesTakesThatOneOnly() {
        val api = vaults()
        val c = contentOf(api)
        // The two names have the same letters, so that both rows are drawn at one size.
        c.raiseNotice("vault-one", "Vault one", ItemNotice.WRITE_DENIED, 2)
        c.raiseNotice("vault-two", "Vault neo", ItemNotice.WRITE_DENIED, 2)
        assertADoubleTapTakesOneRow(WholeAppOnPhone(api), close) { c.state.vaultNotices.map { it.id } }
    }

    @Test
    fun aDoubleTapOnDontSaveItTakesOneCaughtLoginOnly() {
        val caught = twoWaiting()
        assertADoubleTapTakesOneRow(caught.drawn(), dontSave, caught::waiting)
    }

    /**
     * The row was laid out under the keyboard all along, and stays where it is as the keyboard goes. So a tap meant for a key
     * of the keyboard can land on it. Here only the page is told of the keyboard, and it gets its room back.
     */
    @Test
    fun onceTheKeyboardWentFromOverACaughtLoginItsDontSaveItWaitsAgain() {
        val caught = twoWaiting()
        val both = caught.waiting()
        val phone = caught.drawn()
        val lower = phone.presses(dontSave).last()
        phone.keyboardCovers(lower.bounds.top)
        assertEquals(1, phone.presses(dontSave).count { it.bounds.isEmpty }, "bed: the keyboard covers the lower row's press, which is still drawn")
        phone.later(5_000)
        phone.keyboardGoes()
        assertEquals(lower.bounds, phone.presses(dontSave).last().bounds, "bed: the press stands where it stood")
        phone.later(200)
        phone.tap(lower)
        assertEquals(both, caught.waiting(), "a tap on it 200 ms after the keyboard went leaves the login")
        phone.later(900)
        phone.tap(lower)
        assertEquals(both.dropLast(1), caught.waiting(), "with only the page told, it takes the login a second after the keyboard went")
    }

    /**
     * The page gets its room back as soon as the keyboard starts to go. So the press counts as in view at once, while the
     * keyboard is still over it.
     */
    @Test
    fun aKeyboardThatSlidesOffACaughtLoginIsWaitedForBeforeItsDontSaveItCounts() {
        val caught = twoWaiting()
        val both = caught.waiting()
        val phone = caught.drawn()
        val lower = phone.presses(dontSave).last()
        phone.keyboardComesUpTo(lower.bounds.top)
        phone.later(5_000)
        phone.keyboardStartsToGo()
        assertEquals(lower.bounds, phone.presses(dontSave).last().bounds, "bed: the press stands where it stood")
        phone.later(200)
        phone.tap(lower)
        assertEquals(both, caught.waiting(), "a tap on it 200 ms after the keyboard started to go leaves the login")
        phone.later(85)
        phone.keyboardHasGone()
        phone.later(815)
        phone.tap(lower)
        assertEquals(both, caught.waiting(), "a tap on it 1.1 s after the keyboard started to go leaves the login")
        phone.later(400)
        phone.tap(lower)
        assertEquals(both.dropLast(1), caught.waiting(), "1.5 s after the keyboard started to go it takes the login")
    }

    /** A phone can be set to move everything slowly. */
    @Test
    fun aKeyboardThatGoesSlowlyIsWaitedForUntilItIsGone() {
        val caught = twoWaiting()
        val both = caught.waiting()
        val phone = caught.drawn()
        val lower = phone.presses(dontSave).last()
        phone.keyboardComesUpTo(lower.bounds.top)
        phone.later(5_000)
        phone.keyboardStartsToGo()
        phone.later(900)
        phone.keyboardHasGone()
        phone.later(700)
        phone.tap(lower)
        assertEquals(both, caught.waiting(), "a tap on it 700 ms after the keyboard was gone leaves the login")
        phone.later(400)
        phone.tap(lower)
        assertEquals(both.dropLast(1), caught.waiting(), "1.1 s after the keyboard was gone it takes the login")
    }

    /** Such a keyboard takes no room, so nothing on the page moves or comes into view as it goes. */
    @Test
    fun onceAFloatingKeyboardWentFromOverACaughtLoginItsDontSaveItWaitsAgain() =
        assertDontSaveItWaitsAgainOnce("the floating keyboard went", WholeAppOnPhone::floatingKeyboardComes, WholeAppOnPhone::floatingKeyboardGoes)

    /** The field is told of that key, also where the phone says nothing of its keyboard. */
    @Test
    fun onceAKeyOfTheKeyboardSentItAwayACaughtLoginsDontSaveItWaitsAgain() =
        assertDontSaveItWaitsAgainOnce("a key of the keyboard sent it away", WholeAppOnPhone::entersTheField, WholeAppOnPhone::pressesTheKeyThatSendsTheKeyboardAway)

    @Test
    fun onceTheSearchFieldLostTheFocusACaughtLoginsDontSaveItWaitsAgain() =
        assertDontSaveItWaitsAgainOnce("the search field lost the focus", WholeAppOnPhone::entersTheField, WholeAppOnPhone::leavesTheField)

    /**
     * The page has stood for a while as [before] leaves it when [event] comes ([happens]): the keyboard starts to go. Nothing
     * on the page moves. A tap on the lower login's "Don't save it" leaves the login there at 200 ms and at 1.1 s, and takes it
     * at 1.5 s.
     */
    private fun assertDontSaveItWaitsAgainOnce(event: String, before: (WholeAppOnPhone) -> Unit, happens: (WholeAppOnPhone) -> Unit) {
        val caught = twoWaiting()
        val both = caught.waiting()
        val phone = caught.drawn()
        before(phone)
        val lower = phone.presses(dontSave).last()
        phone.later(5_000)
        happens(phone)
        assertEquals(lower.bounds, phone.presses(dontSave).last().bounds, "bed: the press stands where it stood")
        phone.later(200)
        phone.tap(lower)
        assertEquals(both, caught.waiting(), "a tap on it 200 ms after $event leaves the login")
        phone.later(900)
        phone.tap(lower)
        assertEquals(both, caught.waiting(), "a tap on it 1.1 s after $event leaves the login, too")
        phone.later(400)
        phone.tap(lower)
        assertEquals(both.dropLast(1), caught.waiting(), "1.5 s after $event it takes the login")
    }

    /** What is saved is listed above the logins that wait, so the next one's Save stands lower than the finger. */
    @Test
    fun rightAfterOneCaughtLoginIsSavedTheNextOnesSaveWaits() {
        val caught = twoWaiting()
        val next = caught.waiting().drop(1)
        val phone = caught.drawn()
        phone.later(1_600)
        phone.tap(phone.presses(save).first())
        assertEquals(next, caught.waiting(), "bed: the first tap saves the upper one")
        phone.later(200)
        phone.tap(phone.press(save))
        assertEquals(next, caught.waiting(), "a tap on the next one's Save 200 ms after the rows moved leaves it waiting")
        phone.later(900)
        phone.tap(phone.press(save))
        assertEquals(emptyList(), caught.waiting(), "a second after they moved it is saved")
    }

    @Test
    fun anAppsStepUpdatesTheLoginOnlyOnceItStoodForASecond() = assertTheStepWaitsFor(Placeholder.APP_UPDATE_CONFIRM)

    @Test
    fun anAppsStepKeepsTheLoginOnlyOnceItStoodForASecond() = assertTheStepWaitsFor(Placeholder.APP_UPDATE_KEEP)

    private fun assertTheStepWaitsFor(press: Placeholder) {
        val caught = Caught()
        caught.catchesInAnApp()
        val step = caught.waiting()
        val phone = caught.drawn()
        val label = UiText.ph(press).shown()
        phone.later(200)
        phone.tap(phone.press(label))
        assertEquals(step, caught.waiting(), "\"$label\" 200 ms after the app opened leaves the step there")
        phone.later(900)
        phone.tap(phone.press(label))
        assertEquals(step, caught.waiting(), "\"$label\" 1.1 s after the app opened leaves it there, too")
        phone.later(400)
        phone.tap(phone.press(label))
        assertEquals(emptyList(), caught.waiting(), "\"$label\" at 1.5 s answers it")
    }

    @Test
    fun aDoubleTapOnUndoLeavesTheRowThatComesUpInItsPlace() {
        val caught = twoSaved()
        assertADoubleTapTakesOneRow(caught.drawn(), undo, caught::saved)
    }

    @Test
    fun onceAnotherSavedLoginIsListedUndoAllWaitsAgain() {
        val caught = twoSaved()
        val phone = caught.drawn()
        phone.later(5_000)
        caught.catches(THREE)
        phone.settle()
        val three = caught.saved()
        assertEquals(3, three.size, "bed: a third login was saved by itself: ${caught.content.state.appliedSaves}")
        phone.later(200)
        phone.tap(phone.press(undoAll))
        assertEquals(three, caught.saved(), "Undo all 200 ms after the third one was listed takes nothing back")
        phone.later(900)
        phone.tap(phone.press(undoAll))
        assertEquals(emptyList(), caught.saved(), "at 1.1 s it takes all three back")
    }

    /** Done puts the whole list away, so it waits too once a row has gone. */
    @Test
    fun rightAfterAnUndoTheListsDoneWaits() {
        val caught = twoSaved()
        val left = caught.saved().take(1)
        val phone = caught.drawn()
        phone.later(1_600)
        phone.tap(phone.presses(undo).last())
        assertEquals(left, caught.saved(), "bed: the tap on Undo takes the lower row")
        phone.later(200)
        phone.tap(phone.press(done))
        assertEquals(left, caught.saved(), "a tap on Done 200 ms after the Undo leaves the list")
        phone.later(900)
        phone.tap(phone.press(done))
        assertEquals(emptyList(), caught.saved(), "at 1.1 s Done closes the list")
    }

    /**
     * [listed] are the two rows on show, the upper one first, each with a press that reads [label]. A double tap on the
     * upper one takes that row only. The lower row comes up under the finger, and its press counts a second later.
     */
    private fun assertADoubleTapTakesOneRow(phone: WholeAppOnPhone, label: String, listed: () -> List<String>) {
        assertEquals(2, listed().size, "bed: two rows are listed")
        val lower = listed().drop(1)
        phone.later(1_600)
        val tapped = phone.presses(label).first()
        phone.tap(tapped)
        assertEquals(lower, listed(), "bed: the first tap takes the upper row")
        val under = phone.press(label)
        assertTrue(under.bounds.contains(tapped.middle), "bed: the lower row's press came up under the finger: ${under.bounds}, ${tapped.middle}")
        phone.later(200)
        phone.tap(tapped)
        assertEquals(lower, listed(), "the second tap leaves the row that came up under it")
        phone.later(900)
        phone.tap(phone.press(label))
        assertEquals(emptyList(), listed(), "a second after it came up its own press takes it")
    }

    // ---- lines that go with their Dismiss ----

    @Test
    fun theRecoveryKitThatWasHiddenUnseenIsToldForASecondAtLeast() {
        val api = EngineLike(vaults())
        api.kitWiped = FakeKitNotices.afterRecovery()
        assertTheirDismissWaits(api, kitWipedLines(assertNotNull(api.kitWiped))) { api.kitWiped != null }
    }

    @Test
    fun theCopyThatTheServersRuleRemovedIsToldForASecondAtLeast() {
        val api = vaults()
        api.script.policyCopyRemoved(notSent = 2, unsure = 1, serverName = "Home")
        val notice = assertNotNull(api.snapshot.policyWipe, "bed: the removal is told")
        assertTheirDismissWaits(api, policyWipeLines(notice)) { api.snapshot.policyWipe != null }
    }

    @Test
    fun aMoveThatTheServerFinishedLaterIsToldForASecondAtLeast() {
        val api = vaults()
        val family = assertNotNull(api.script.publicInstance.accounts[FakeScenes.EMAIL]).vaults.first { it.name == "Family" }
        family.moveUnfinishedInto = "Work"
        family.moveDeleteWaiting = true
        api.script.changed()
        assertTrue(api.script.serverStoresMoveDeleteLater(added = 2, changed = 1), "bed: the server finishes the move")
        fun told() = assertNotNull(api.snapshot.account).movesStoredOutside
        assertTheirDismissWaits(api, moveStoredLines(told().single())) { told().isNotEmpty() }
    }

    @Test
    fun aHalfMadeVaultThatAMoveLeftIsToldForASecondAtLeast() {
        val api = vaults()
        fun account() = assertNotNull(api.snapshot.account)
        runBlocking {
            assertEquals(VaultActionResult.DONE, api.vaults.openMembers(account().vaults.first { it.name == "Family" }), "bed: the members open")
            val member = assertNotNull(account().members).members.first { it.who is PersonName.Contact }
            assertEquals(VaultActionResult.DONE, api.vaults.openMoveEverythingRemoving(member), "bed: the move opens")
            api.script.nextMoveKeepsHalfMade = 1
            assertEquals(VaultActionResult.DONE, api.vaults.moveEverything(assertNotNull(account().moving), "Family 2"), "bed: the move runs")
        }
        assertTheirDismissWaits(api, moveNoteLines(account().moveNotes.single())) { account().moveNotes.isNotEmpty() }
    }

    @Test
    fun whatBecameOfASharedVaultsWaitingChangeIsToldForASecondAtLeast() {
        val api = vaults()
        assertTrue(api.script.changeWaits("Family", WaitingKind.DELETION), "bed: a change waits")
        assertTrue(api.script.waitingFound("Family", CopyKey.WAITING_FOUND_NOT_MADE), "bed: what became of it is found")
        fun told() = assertNotNull(api.snapshot.account).waitingNotices
        assertTheirDismissWaits(api, waitingNoticeLines(told().single())) { told().isNotEmpty() }
    }

    /** The undo stands beside Dismiss, and changes the vault for everyone in it. */
    @Test
    fun theUndoOfASharedVaultsChangeCountsOnlyOnceItsNoticeStoodForASecond() {
        val api = vaults()
        val family = familyOf(api)
        assertTrue(api.script.changeWaits("Family", WaitingKind.DELETION), "bed: a deletion waits")
        family.purgeAtMs = api.script.nowMs + 604_800_000L
        assertTrue(api.script.waitingFound("Family", CopyKey.WAITING_FOUND_DELETED, WaitingUndo.RESTORE_VAULT), "bed: it went through, and can be undone")
        val line = waitingNoticeLines(assertNotNull(api.snapshot.account).waitingNotices.single()).first().shown()
        val restore = UiText.ph(Placeholder.VAULT_RESTORE).shown()
        val phone = WholeAppOnPhone(api)
        phone.later(200)
        phone.tap(phone.pressOf(line, restore))
        assertNotEquals(0L, family.purgeAtMs, "the undo 200 ms after the app opened leaves the vault as it is")
        phone.later(900)
        phone.tap(phone.pressOf(line, restore))
        assertNotEquals(0L, family.purgeAtMs, "the undo 1.1 s after the app opened leaves it so, too")
        phone.later(400)
        phone.tap(phone.pressOf(line, restore))
        assertEquals(0L, family.purgeAtMs, "at 1.5 s it restores the vault")
    }

    /** A tap brings its question up, so the second tap of a double tap can land on the question's own button. */
    @Test
    fun theQuestionOfAnUndoIsAnsweredOnlyOnceItStoodForASecond() {
        val api = vaults()
        val family = familyOf(api)
        val member = anAddedMember(api)
        val line = theWaitingNotice(api)
        val phone = WholeAppOnPhone(api)
        phone.later(1_600)
        phone.tap(phone.pressOf(line, remove))
        phone.tap(phone.pressInTheDialog(UiText.of(CopyKey.CANCEL).shown()))
        assertEquals(1, phone.windows, "the question's Cancel counts at once")
        phone.later(1_600)
        phone.tap(phone.pressOf(line, remove))
        phone.later(200)
        phone.tap(phone.pressInTheDialog(remove))
        assertTrue(member in family.members, "the question's own button 200 ms after it came up leaves the member in the vault")
        phone.later(900)
        phone.tap(phone.pressInTheDialog(remove))
        assertTrue(member in family.members, "the question's own button 1.1 s after it came up leaves them there, too")
        phone.later(400)
        phone.tap(phone.pressInTheDialog(remove))
        assertFalse(member in family.members, "at 1.5 s it takes them out")
    }

    /** The notice names the vault, which someone can rename while the question stands. */
    @Test
    fun theQuestionOfAnUndoWaitsAgainOnceItsNoticeSaysSomethingElse() {
        val api = vaults()
        val family = familyOf(api)
        val member = anAddedMember(api)
        val before = theWaitingNotice(api)
        val phone = WholeAppOnPhone(api)
        phone.later(1_600)
        phone.tap(phone.pressOf(before, remove))
        phone.later(5_000)
        val sure = phone.pressInTheDialog(remove)
        // The same letters, so that everything keeps its size and its place.
        family.name = "Famliy"
        api.script.changed()
        phone.settle()
        assertNotEquals(before, theWaitingNotice(api), "bed: the notice says something else")
        assertEquals(sure.bounds, phone.pressInTheDialog(remove).bounds, "bed: the question's own button stands where it stood")
        phone.later(200)
        phone.tap(phone.pressInTheDialog(remove))
        assertTrue(member in family.members, "the question's own button 200 ms after its notice said something else leaves the member in the vault")
        phone.later(900)
        phone.tap(phone.pressInTheDialog(remove))
        assertFalse(member in family.members, "at 1.1 s it takes them out")
    }

    /** The notice can change while a finger is down on the question's button. The new one stands where the old one stood. */
    @Test
    fun aFingerOnTheQuestionsButtonLeavesTheUndoOfWhatItsNoticeSaysNext() {
        val api = vaults()
        val family = familyOf(api)
        val member = anAddedMember(api)
        val before = theWaitingNotice(api)
        val phone = WholeAppOnPhone(api)
        phone.later(1_600)
        phone.tap(phone.pressOf(before, remove))
        phone.later(5_000)
        val finger = phone.pressInTheDialog(remove)
        phone.lands(finger)
        // The same letters, so that everything keeps its size and its place.
        family.name = "Famliy"
        api.script.changed()
        phone.settle()
        assertNotEquals(before, theWaitingNotice(api), "bed: the notice says something else")
        assertEquals(finger.bounds, phone.pressInTheDialog(remove).bounds, "bed: the question's own button stands under the finger")
        phone.later(1_600)
        phone.lifts()
        assertTrue(member in family.members, "a finger that landed before the notice said something else, and lifted 1.6 s after that, leaves the member in the vault")
        phone.tap(phone.pressInTheDialog(remove))
        assertFalse(member in family.members, "a tap after that takes them out")
    }

    /**
     * A contact's addition to the vault waited, and turned out to have gone through. A notice says so and offers an undo.
     */
    private fun anAddedMember(api: FakeAppApi): FakeMember {
        val member = assertNotNull(familyOf(api).members.firstOrNull { it.contact != null }, "bed: a contact is in the vault")
        assertTrue(api.script.changeWaits("Family", WaitingKind.ADD, WaitingKnown.CANNOT_TELL, member.userId, RoleInVault.READER), "bed: a change waits")
        assertTrue(api.script.waitingFound("Family", CopyKey.WAITING_FOUND_MADE_AFTER_ALL, WaitingUndo.REMOVE_MEMBER), "bed: it went through, and can be undone")
        return member
    }

    /** The first line of the one notice about a change that waited. */
    private fun theWaitingNotice(api: FakeAppApi): String = waitingNoticeLines(assertNotNull(api.snapshot.account).waitingNotices.single()).first().shown()

    private fun familyOf(api: FakeAppApi) = assertNotNull(api.script.publicInstance.accounts[FakeScenes.EMAIL]).vaults.first { it.name == "Family" }

    private fun assertTheirDismissWaits(api: AppApi, lines: List<UiText>, told: () -> Boolean) = assertTheirDismissWaits(WholeAppOnPhone(api), lines, told)

    /**
     * The app just opened on [phone], and tells [lines] from its first drawing on, while [told]. Their Dismiss leaves them at
     * 200 ms and at 1.1 s, and takes them at 1.5 s.
     */
    private fun assertTheirDismissWaits(phone: WholeAppOnPhone, lines: List<UiText>, told: () -> Boolean) {
        val first = lines.first().shown()
        val last = lines.last().shown()
        assertTrue(told() && phone.draws(first), "bed: the lines are on show: ${phone.texts()}")
        phone.later(200)
        phone.tap(phone.pressOf(last, dismiss))
        assertTrue(told(), "a tap 200 ms after the app opened leaves them")
        assertTrue(phone.draws(first), "and they are still on show: ${phone.texts()}")
        phone.later(900)
        phone.tap(phone.pressOf(last, dismiss))
        assertTrue(told(), "a tap 1.1 s after the app opened leaves them, too")
        phone.later(400)
        phone.tap(phone.pressOf(last, dismiss))
        assertFalse(told(), "a tap at 1.5 s puts them away")
        assertFalse(phone.draws(first), "and they are no longer on show: ${phone.texts()}")
    }

    @Test
    fun theLineThatANewDeviceWasApprovedIsToldForASecondAtLeast() =
        assertTheApprovedLineWaitsFor("\"Done\"") { it.tap(it.press(UiText.ph(Placeholder.DONE).shown())) }

    @Test
    fun backWaitsForTheLineThatANewDeviceWasApproved() = assertTheApprovedLineWaitsFor("Back") { it.backOnThePage() }

    /** The person cancels a device link after its approval went out, and the cancel isn't confirmed. */
    private fun assertTheApprovedLineWaitsFor(way: String, out: (WholeAppOnPhone) -> Unit) {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.HOST_LINK_APPROVABLE)
        fun approved() = assertNotNull(api.snapshot.account).deviceLink as? DeviceLinkHost.Approved
        api.script.deviceLinkCancelLate = DeviceLinkLateCancel.NOT_CONFIRMED
        val phone = WholeAppOnPhone(api)
        phone.later(5_000)
        phone.tap(phone.press(UiText.of(CopyKey.CANCEL).shown()))
        val line = approvedLines(assertNotNull(approved(), "bed: the link counts as approved")).first.shown()
        assertTrue(phone.draws(line), "bed: the page says that the new device may be approved: ${phone.texts()}")
        phone.later(200)
        out(phone)
        assertTrue(approved() != null, "$way 200 ms after the line came up leaves it")
        assertTrue(phone.draws(line), "and it is still on show: ${phone.texts()}")
        phone.later(900)
        out(phone)
        assertNull(approved(), "$way at 1.1 s puts it away")
    }

    /** Any Dismiss of the first screen puts away all that it tells, so it waits for the line that came up last. */
    @Test
    fun theFirstScreensDismissWaitsForTheLineThatCameUpLast() {
        val api = FakeKitNotices.keptSignedOut()
        fun late() = assertIs<EntryScreen.FirstRun>(api.snapshot.entry, "bed: the first screen").lateRecovery
        val older = UiText.ph(Placeholder.NOTICE_SIGNED_OUT_BY_SERVER).shown()
        val phone = WholeAppOnPhone(api)
        assertTrue(phone.draws(older), "bed: one line is on show: ${phone.texts()}")
        phone.later(60_000)
        assertTrue(api.script.leftRecoveryAnswered(LateRecoveryResult.REFUSED), "bed: the answer to a recovery comes in")
        phone.settle()
        val newer = UiText.of(assertNotNull(late(), "bed: it is told").line).shown()
        assertTrue(phone.draws(older) && phone.draws(newer), "bed: both lines are on show: ${phone.texts()}")
        phone.later(200)
        phone.tap(phone.pressOf(older, dismiss))
        assertNotNull(late(), "a tap on the older line's Dismiss leaves the line that came up 200 ms ago")
        assertTrue(phone.draws(older) && phone.draws(newer), "both lines are still on show: ${phone.texts()}")
        phone.later(900)
        phone.tap(phone.pressOf(older, dismiss))
        assertFalse(phone.draws(older) || phone.draws(newer), "at 1.1 s one Dismiss puts both away: ${phone.texts()}")
    }

    // ---- the passkeys notice ----

    @Test
    fun thePasskeysNoticesNotNowCountsOnlyOnceTheNoticeStoodForASecond() = assertThePasskeysNoticeWaitsFor(Placeholder.NOT_NOW)

    @Test
    fun thePasskeysNoticesWayToTheSettingCountsOnlyOnceTheNoticeStoodForASecond() = assertThePasskeysNoticeWaitsFor(Placeholder.PASSKEYS_OPEN)

    /** The phone used andvari for passkeys when it was last asked, and now says that it doesn't. Each press of that notice ends it. */
    private fun assertThePasskeysNoticeWaitsFor(press: Placeholder) {
        val asks = ProviderWatch.platform
        try {
            RuntimeEnvironment.getApplication().getSharedPreferences(ProviderWatch.PREFS, Context.MODE_PRIVATE).edit().putBoolean(ProviderWatch.WAS_ON, true).commit()
            ProviderWatch.platform = { false }
            val line = UiText.ph(Placeholder.PASSKEYS_DROPPED_LINE).shown()
            val label = UiText.ph(press).shown()
            val phone = WholeAppOnPhone(vaults())
            assertTrue(phone.draws(line), "bed: the notice is on show: ${phone.texts()}")
            phone.later(200)
            phone.tap(phone.pressOf(line, label))
            assertTrue(phone.draws(line), "\"$label\" 200 ms after the app opened leaves the notice there")
            phone.later(900)
            phone.tap(phone.pressOf(line, label))
            assertTrue(phone.draws(line), "\"$label\" 1.1 s after the app opened leaves it there, too")
            phone.later(400)
            phone.tap(phone.pressOf(line, label))
            assertFalse(phone.draws(line), "\"$label\" at 1.5 s ends it")
        } finally {
            ProviderWatch.platform = asks
            ExternalExcursion.clear()
        }
    }

    // ---- the open vault, and what is told in it ----

    private fun vaults(): FakeAppApi = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)

    private fun contentOf(api: FakeAppApi): FakeVaultContent = assertNotNull(api.fakeContent, "bed: the vault is open")

    /** The open vault with [logins] logins and a notice on show from the start: a lock cut a save short. */
    private fun notice(logins: Int = 0, firstFrameTakes: Long = 0L, thePhoneHasItAfter: Long = 0L): Told {
        val api = vaults()
        val c = contentOf(api)
        repeat(logins) { c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Login $it", "ada", "pw-1", "https://login$it.example") }
        c.raiseLockCut(LockCutKind.SAVE, "Riverside", "", 0, 1)
        return Told(c, WholeAppOnPhone(api, firstFrameTakes, thePhoneHasItAfter)).also { it.assertStands("bed: the notice is on show") }
    }

    /**
     * The open vault with a notice on show: a deletion was refused after its screen was left, which nothing else tells.
     * A line of [next] waits behind it; null: none does.
     */
    private fun noticeBefore(next: LockCutKind?): Told {
        val api = vaults()
        val c = contentOf(api)
        val item = c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Mail", "ada", "pw-1", "https://mail.example")
        c.failNextWith(ItemFailure.Refused("forbidden", 403))
        CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            // The screen that asked is gone, and its work with it. The deletion still runs to its end.
            cancel()
            c.deleteItem(item)
        }
        val told = assertNotNull(c.state.notice, "bed: the refusal is told")
        if (next != null) c.raiseLockCut(next, "Riverside", "", 0, 1)
        assertEquals(told, c.state.notice, "bed: the next line waits behind it")
        return Told(c, WholeAppOnPhone(api)).also { it.assertStands("bed: the notice is on show") }
    }

    /** The open vault, drawn on [phone] with a notice that says [line]. */
    private inner class Told(val content: FakeVaultContent, val phone: WholeAppOnPhone) {
        val line: String = assertNotNull(said().singleOrNull(), "bed: a notice of one line stands: ${said()}")

        private fun said(): List<String> = noticeLines(content.state).map { it.shown() }

        fun itsClose(): WholeAppOnPhone.Press = phone.pressOf(line, close)

        /** The notice that came up in this one's place. */
        fun next(): Told = Told(content, phone).also { assertNotEquals(line, it.line, "bed: the next notice came up") }

        fun assertStands(why: String) {
            assertEquals(listOf(line), said(), why)
            assertTrue(phone.draws(line), "$why; drawn: ${phone.texts()}")
        }

        fun assertGone(why: String) {
            assertEquals(emptyList(), said(), why)
            assertFalse(phone.draws(line), "$why; drawn: ${phone.texts()}")
        }

        /** [event] was just now. A tap on its Close leaves it at 200 ms and takes it at 1.1 s. */
        fun assertItsSecondBeginsNow(event: String) {
            phone.later(200)
            phone.tap(itsClose())
            assertStands("a press on its Close 200 ms after $event leaves it")
            phone.later(900)
            phone.tap(itsClose())
            assertGone("a press on its Close 1.1 s after $event puts it away")
        }

        /**
         * [event] was just now: something starts to go from over the notice, or its window comes up or moves. A press on its
         * Close, made with [how], leaves the notice at 200 ms, at 1.1 s and at 1.4 s, and takes it at 1.5 s.
         */
        fun assertItsSecondBeginsOnceThatIsGone(event: String, how: (WholeAppOnPhone, WholeAppOnPhone.Press) -> Unit = WholeAppOnPhone::tap) {
            phone.later(200)
            how(phone, itsClose())
            assertStands("a press on its Close 200 ms after $event leaves it")
            phone.later(900)
            how(phone, itsClose())
            assertStands("a press on its Close 1.1 s after $event leaves it, too")
            phone.later(300)
            how(phone, itsClose())
            assertStands("a press on its Close 1.4 s after $event leaves it, too")
            phone.later(100)
            how(phone, itsClose())
            assertGone("a press on its Close 1.5 s after $event puts it away")
        }
    }

    // ---- the logins that autofill caught ----

    /** Two logins were caught before the vault's own were last changed, so both wait for the person. */
    private fun twoWaiting() = Caught().apply {
        has(ONE, TWO)
        catches(ONE, TWO, ago = 60_000)
        assertEquals(2, waiting().size, "bed: both wait for the person: ${content.state.pendingSaves}")
    }

    /** Two logins were caught after the vault's own were last changed, so both were saved by themselves. */
    private fun twoSaved() = Caught().apply {
        has(ONE, TWO, THREE)
        content.nowMs += 60_000
        catches(ONE, TWO)
        assertEquals(2, saved().size, "bed: both were saved by themselves: ${content.state.appliedSaves}")
    }

    /** An open vault, its [content], and the logins that autofill catches for it. */
    private inner class Caught {
        private val crypto = createCryptoProvider()
        private val queue = InMemorySaveQueue()
        val content = FakeVaultContent(crypto, queue)

        init {
            // The first read also hands out the key that a login is caught under.
            read()
        }

        private fun read() = assertEquals(ActionResult.Ok, runBlocking { content.readSaveQueue() }, "bed: what was caught is read")

        /** The vault has a login for each of [hosts], changed last just now. */
        fun has(vararg hosts: String) = hosts.forEach { content.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, it, "ada", "pw-1", "https://$it") }

        /** A new password was caught on each of [hosts], [ago] milliseconds before now. The vault reads it now. */
        fun catches(vararg hosts: String, ago: Long = 0L) {
            hosts.forEach { ContentCapture.queue(queue, crypto, "https://$it", "ada", "pw-2", content.nowMs - ago) }
            read()
        }

        /** A new password was caught in an app that andvari can't confirm, for a login that the vault has. */
        fun catchesInAnApp() {
            content.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Example Bank", "ada", "pw-1", BANK_APP)
            content.nowMs += 60_000
            val app = ContentCapture.AppAtSave(AppFillGate.Verdict.CONFIRM, "Example Bank")
            ContentCapture.queue(queue, crypto, BANK_APP, "ada", "pw-2", content.nowMs, app)
            read()
            assertNotNull(content.state.pendingSaves.singleOrNull()?.app, "bed: the app's step waits: ${content.state.pendingSaves}")
        }

        /** The logins that wait for the person, as they are listed. */
        fun waiting(): List<String> = content.state.pendingSaves.map { it.id }

        /** The logins that were saved by themselves, as they are listed. */
        fun saved(): List<String> = content.state.appliedSaves.map { it.id }

        fun drawn() = WholeAppOnPhone(EditorGenerateRig.WithContent(vaults(), content))
    }

    private companion object {
        // Three hosts of the same letters, so that their rows are drawn at one size.
        const val ONE = "one.example"
        const val TWO = "neo.example"
        const val THREE = "eon.example"

        const val BANK_APP = "androidapp://com.example.bank"
    }
}
