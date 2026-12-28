package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.net.NoAnswerKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * How an import or an export ended is told in its dialog, and goes with it. So from the moment such a line comes up, the
 * dialog's Close or Cancel and Back count only once the line has stood for a second, and a tap beside the dialog closes
 * nothing. Before any end there is nothing to read yet, and each way out counts at once. The whole app is drawn, over the
 * shared code's stand-in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w411dp-h3000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EndsToldOnceInDialogsTest {
    private val close = UiText.ph(Placeholder.CLOSE).shown()
    private val cancel = UiText.of(CopyKey.CANCEL).shown()
    private val runImport = UiText.ph(Placeholder.IMPORT_CONFIRM).shown()
    private val choosePlace = UiText.ph(Placeholder.EXPORT_CHOOSE_PLACE).shown()

    /** The ways out of a dialog that has a Cancel. */
    private val waysOut: Map<String, (WholeAppOnPhone) -> Unit> = mapOf(
        "Cancel" to { phone: WholeAppOnPhone -> phone.tap(phone.press(cancel)) },
        "Back" to { phone: WholeAppOnPhone -> phone.back() },
    )

    /** A tap beside the dialog is a way out as well, as long as no end is told in it. */
    private val besideIt: Pair<String, (WholeAppOnPhone) -> Unit> = "a tap beside it" to { phone: WholeAppOnPhone -> phone.tapBesideTheDialog() }

    @Before
    fun rearm() = ComposeLiveness.rearm()

    /** Each window is closed before the test ends, so nothing its drawing started outlives the test. */
    @After
    fun closeTheWindows() = WholeAppOnPhone.closeAll()

    // ---- the import ----

    /** Close comes up where Import was. The dialog takes another size with the line, so the phone centers it anew. */
    @Test
    fun theSecondTapOnImportLeavesTheDialogThatTellsHowItEnded() {
        val over = importOpen()
        over.imports()
        val done = assertNotNull(over.content.state.csvImport?.done, "bed: the import is done")
        assertTrue(over.phone.draws(done), "bed: a line says so: ${over.phone.texts()}")
        over.phone.later(200)
        over.phone.tap(over.phone.press(close))
        assertTrue(over.stands(), "a tap on Close 200 ms after the import ended leaves the dialog")
        assertTrue(over.phone.draws(done), "and its line is still on show: ${over.phone.texts()}")
        over.phone.later(900)
        over.phone.tap(over.phone.press(close))
        assertTrue(over.stands(), "a tap on Close 1.1 s after the import ended leaves it, too")
        over.phone.later(400)
        over.phone.tap(over.phone.press(close))
        assertFalse(over.stands(), "a tap on Close at 1.5 s closes it")
    }

    @Test
    fun everyWayOutWaitsOnceTheImportStopped() = assertEveryWayOutWaitsUntilThatIsGone("its line came up") { importStopped() }

    /** The dialog's window had the focus, so the phone tells only that window, and not the page's. */
    @Test
    fun onceAWindowOfThePhonesWentFromOverTheStoppedImportEveryWayOutWaitsAgain() =
        assertEveryWayOutWaitsUntilThatIsGone("the phone's window went") { importStopped().then(WholeAppOnPhone::aWindowOfThePhonesComesAndGoes) }

    @Test
    fun aFingerThatLandedBesideTheImportBeforeItStoppedLeavesItWheneverItLifts() =
        assertAFingerBesideItClosesNothing(importOpen(), "the import stopped") { stops(WholeAppOnPhone::act) }

    @Test
    fun beforeTheImportRunsEveryWayOutCountsAtOnce() = assertEveryWayOutCountsAtOnce { importOpen() }

    // ---- the export ----

    @Test
    fun everyWayOutWaitsOnceTheExportWasRefused() = assertEveryWayOutWaitsUntilThatIsGone("its line came up") { exportRefused() }

    @Test
    fun onceAWindowOfThePhonesWentFromOverTheRefusedExportEveryWayOutWaitsAgain() =
        assertEveryWayOutWaitsUntilThatIsGone("the phone's window went") { exportRefused().then(WholeAppOnPhone::aWindowOfThePhonesComesAndGoes) }

    /** The dialog has fields to type in, so the keyboard can float over its Cancel. */
    @Test
    fun onceAFloatingKeyboardWentFromOverTheRefusedExportEveryWayOutWaitsAgain() =
        assertEveryWayOutWaitsUntilThatIsGone("the floating keyboard went") { exportRefused().then { it.floatingKeyboardComes(); it.floatingKeyboardGoes() } }

    /** The dialog's fields bring up the phone's small window with Paste, too, and it can lie over the Cancel. */
    @Test
    fun onceThePhonesPasteWentFromOverTheRefusedExportEveryWayOutWaitsAgain() =
        assertEveryWayOutWaitsUntilThatIsGone("Paste was pressed") {
            exportRefused().then { it.longPressesItsField(); it.later(5_000); it.pressesByTheField("Paste") }
        }

    /** A finger can be on its way to Cancel as the keyboard covers it. */
    @Test
    fun onceTheKeyboardCameUpOverTheRefusedExportEveryWayOutWaitsAgain() =
        assertEveryWayOutWaitsUntilThatIsGone("the keyboard came up") { exportRefused().then(WholeAppOnPhone::floatingKeyboardComes) }

    /**
     * What a dialog draws can stand in another place with nothing in it laid out anew, as when the phone's keyboard pushes it.
     * Here the phone draws nothing either until the first tap is over, so the app finds out only as that finger lands.
     */
    @Test
    fun onceTheRefusedExportWasPushedATapOnItsCancelLeavesItForASecondAndAHalf() {
        val over = exportRefused().then { it.pushesTheTopmostWindow(48, drawn = false) }
        over.phone.later(200)
        over.phone.shortTap(over.phone.press(cancel))
        assertTrue(over.stands(), "a tap on Cancel 200 ms after the dialog was pushed leaves it")
        over.phone.later(1_100)
        over.phone.tap(over.phone.press(cancel))
        assertTrue(over.stands(), "a tap on Cancel 1.1 s after that one leaves it, too")
        over.phone.later(400)
        over.phone.tap(over.phone.press(cancel))
        assertFalse(over.stands(), "1.5 s after the first tap Cancel closes it")
    }

    /** Here the phone draws the dialog where it was pushed to, so the app finds out then. */
    @Test
    fun onceTheRefusedExportWasDrawnWhereItWasPushedToEveryWayOutWaitsAgain() =
        assertEveryWayOutWaitsUntilThatIsGone("the dialog was drawn in another place") { exportRefused().then { it.pushesTheTopmostWindow(48, drawn = true) } }

    @Test
    fun aFingerThatLandedBesideTheExportBeforeItWasRefusedLeavesItWheneverItLifts() =
        assertAFingerBesideItClosesNothing(exportOpen(), "the export was refused") { refused(WholeAppOnPhone::act) }

    @Test
    fun beforeTheExportEndsEveryWayOutCountsAtOnce() = assertEveryWayOutCountsAtOnce { exportOpen() }

    /** The line of the second end has the words of the first one, and is told again. */
    @Test
    fun afterASecondRefusalAFingerThatLandsTooSoonLeavesTheDialogWheneverItLifts() {
        val over = exportRefused()
        over.phone.later(200)
        over.phone.tap(over.phone.press(cancel))
        assertTrue(over.stands(), "Cancel 200 ms after the first refusal leaves the dialog")
        over.phone.later(5_000)
        over.refused()
        over.phone.later(200)
        over.phone.lands(over.phone.press(cancel))
        over.phone.later(1_000)
        over.phone.lifts()
        assertTrue(over.stands(), "a finger that lands on Cancel 200 ms after the second refusal leaves the dialog, whenever it lifts")
        over.phone.tap(over.phone.press(cancel))
        assertFalse(over.stands(), "a finger that lands 1.2 s after it closes the dialog")
    }

    /** It landed before the second refusal was told. */
    @Test
    fun aFingerThatWasOnCancelAsTheNextEndCameLeavesTheDialogWheneverItLifts() {
        val over = exportRefused()
        over.phone.later(5_000)
        over.phone.lands(over.phone.press(cancel))
        // The one finger is on Cancel, so the main action is a screen reader's.
        over.phone.act(over.phone.press(choosePlace))
        assertTrue(over.phone.draws(ExportCopy.PASSPHRASE_REQUIRED), "bed: the export is refused again: ${over.phone.texts()}")
        over.phone.later(1_100)
        over.phone.lifts()
        assertTrue(over.stands(), "a finger that was on Cancel as the second refusal came leaves the dialog, whenever it lifts")
        over.phone.tap(over.phone.press(cancel))
        assertFalse(over.stands(), "a finger that lands after it closes the dialog")
    }

    /** As in an activity that the phone makes anew: the line of an end is there from the first drawing on. */
    @Test
    fun everyWayOutWaitsWhereTheExportComesUpWithTheLineOfItsEnd() =
        assertEveryWayOutWaitsUntilThatIsGone("its window got the focus") { exportOpenedWithItsEnd() }

    // ---- the ways out ----

    /**
     * [ended] opens a dialog that tells an end, and [event] has just happened: something starts to go from over the dialog or
     * comes up over it, or the dialog itself comes up, moves or takes another size. Each way out leaves the dialog at 200 ms,
     * at 1.1 s and at 1.4 s, and closes it at 1.5 s.
     */
    private fun assertEveryWayOutWaitsUntilThatIsGone(event: String, ended: () -> Over) =
        assertEveryWayOutWaits(listOf(200L, 1_100L, 1_400L).map { it to "${if (it < 1_000) "$it ms" else "${it / 1_000.0} s"} after $event" }, 1_500L to "at 1.5 s", ended)

    /** Each way out is tried at each moment of [early], where it closes nothing, and then at [counts], where it closes the dialog. */
    private fun assertEveryWayOutWaits(early: List<Pair<Long, String>>, counts: Pair<Long, String>, ended: () -> Over) {
        val tooSoon = early.associate { (_, words) -> words to mutableListOf<String>() }
        val never = mutableListOf<String>()
        for ((name, leave) in waysOut) {
            val over = ended()
            var gone = 0L
            fun leavesAt(ms: Long): Boolean {
                over.phone.later(ms - gone)
                gone = ms
                leave(over.phone)
                return !over.stands()
            }
            val first = early.firstOrNull { (ms, _) -> leavesAt(ms) }
            if (first != null) tooSoon.getValue(first.second) += name else if (!leavesAt(counts.first)) never += name
        }
        for ((words, names) in tooSoon) assertEquals(emptyList(), names, "the ways out that closed the dialog $words")
        assertEquals(emptyList(), never, "the ways out that did not close it ${counts.second}")
    }

    /** A finger lands beside the dialog of [over] before [end], which [ends] brings about, and lifts 1.1 s after it. */
    private fun assertAFingerBesideItClosesNothing(over: Over, end: String, ends: Over.() -> Unit) {
        over.phone.landsBesideTheDialog()
        over.ends()
        over.phone.later(1_100)
        over.phone.liftsBesideTheDialog()
        assertTrue(over.stands(), "a finger that landed beside the dialog before $end leaves it, whenever it lifts")
        over.phone.tapBesideTheDialog()
        assertTrue(over.stands(), "a whole tap beside it leaves it, too")
        over.phone.later(400)
        over.phone.tap(over.phone.press(cancel))
        assertFalse(over.stands(), "Cancel closes it at 1.5 s")
    }

    private fun assertEveryWayOutCountsAtOnce(opened: () -> Over) {
        val left = (waysOut + besideIt).filter { (_, leave) ->
            val over = opened()
            leave(over.phone)
            over.stands()
        }
        assertEquals(emptySet(), left.keys, "the ways out that did not close the dialog, with nothing told in it yet")
    }

    // ---- the dialogs ----

    /** A dialog over the open vault, whose items are [content]. [stands]: it is still open. */
    private class Over(val content: FakeVaultContent, val phone: WholeAppOnPhone, val stands: () -> Boolean)

    private fun drawn(c: FakeVaultContent) = WholeAppOnPhone(EditorGenerateRig.WithContent(FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS), c))

    /** The dialog just opened. It stands for a while with nothing told in it. */
    private fun Over.opened(): Over {
        phone.settle()
        assertTrue(stands() && phone.windows == 2, "bed: the dialog stands over the page: ${phone.texts()}")
        phone.later(5_000)
        return this
    }

    /** The end has been told for a while when [event] comes. The dialog still stands after it. */
    private fun Over.then(event: (WholeAppOnPhone) -> Unit): Over {
        phone.later(5_000)
        event(phone)
        assertTrue(stands() && phone.windows == 2, "bed: the dialog still stands over the page: ${phone.texts()}")
        return this
    }

    /** The import's dialog, with the plan of a file that adds one login. */
    private fun importOpen(): Over {
        val c = FakeVaultContent()
        val phone = drawn(c)
        val file = "name,url,username,password\nShop,https://shop.example,ada,pw-1\n".encodeToByteArray()
        assertEquals(ActionResult.Ok, runBlocking { c.importCsv(file) }, "bed: the file is read")
        return Over(c, phone) { c.state.csvImport != null }.opened()
    }

    /** Import is pressed with [how], and the import runs until it is done or stops. */
    private fun Over.imports(how: (WholeAppOnPhone, WholeAppOnPhone.Press) -> Unit = WholeAppOnPhone::tap) {
        how(phone, phone.press(runImport))
        val v = assertNotNull(content.state.csvImport, "bed: the dialog is still open")
        assertTrue(!v.busy && (v.done != null || v.error != null), "bed: the import ended: done ${v.done}, stopped ${v.error}")
    }

    /** The import runs, and stops with no answer from the server. It can be run again. */
    private fun Over.stops(how: (WholeAppOnPhone, WholeAppOnPhone.Press) -> Unit = WholeAppOnPhone::tap): Over {
        content.failNextWith(ItemFailure.Unreachable(NoAnswerKind.TRANSPORT))
        imports(how)
        val why = assertNotNull(content.state.csvImport?.error, "bed: the import stopped")
        assertTrue(phone.draws(why), "bed: a line says so: ${phone.texts()}")
        return this
    }

    private fun importStopped(): Over = importOpen().stops()

    /** An encrypted backup's export, just opened and not drawn yet. */
    private fun exportAsked(): Over {
        val c = FakeVaultContent()
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Shop", "ada", "pw-1", "https://shop.example")
        val phone = drawn(c)
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) }, "bed: the export opens")
        return Over(c, phone) { c.state.exporting != null }
    }

    /** The dialog of an encrypted backup, with no passphrase typed. */
    private fun exportOpen(): Over = exportAsked().opened()

    /** The same dialog, first drawn once the export has ended. The phone gives its window the focus a little later. */
    private fun exportOpenedWithItsEnd(): Over {
        val over = exportAsked()
        over.content.exportNotSaved(false)
        over.phone.settle()
        assertTrue(over.phone.draws(ExportCopy.WRITE_FAILED), "bed: a line says how it ended: ${over.phone.texts()}")
        over.phone.later(400)
        over.phone.topmostWindowGetsTheFocus()
        return over
    }

    /** The export's main action is pressed with [how]. With no passphrase it is refused at once, before any place is picked. */
    private fun Over.refused(how: (WholeAppOnPhone, WholeAppOnPhone.Press) -> Unit = WholeAppOnPhone::tap): Over {
        how(phone, phone.press(choosePlace))
        assertTrue(phone.draws(ExportCopy.PASSPHRASE_REQUIRED), "bed: the export is refused, and a line says why: ${phone.texts()}")
        return this
    }

    private fun exportRefused(): Over = exportOpen().refused()
}
