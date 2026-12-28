package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Three more questions delete the vaults this phone keeps under Recently removed, which the account no longer has at the
 * server: forgetting the account after a deletion that got no answer, removing an operator's account held here, and
 * forgetting an earlier account. Each names them once, right after what it says of the changes not sent, in the shared
 * code's own line; with none kept, each is as it was.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class ForgetQuestionsNameKeptVaultsOnPhoneTest {
    private val eve = "eve@example.com"

    private fun said(line: CopyLine): String = UiText.of(line).shown()

    private fun model(api: FakeAppApi): TrustModel =
        TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }

    /** A deletion of the account got no answer, with [kept] vaults under Recently removed: the vault open, or [locked]. */
    private fun deletionWithNoAnswer(kept: Int?, locked: Boolean): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.DELETION_OUTCOME_UNKNOWN)
        api.script.heldCopiesAtForget(kept)
        val m = model(api)
        if (locked) {
            m.act { lock() }
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        }
        return api to m
    }

    /** The account a hand-over made its server's operator, held on this phone with [kept] vaults under Recently removed. */
    private fun operatorsAccountHeldHere(kept: Int?): HeldOperatorAccount {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val m = model(api)
        api.script.heldCopiesAtForget(kept)
        api.script.handoverMadeThisAccountTheOperator()
        m.onSnapshot(api.snapshot)
        return assertNotNull(assertIs<EntryScreen.FirstRun>(api.snapshot.entry).heldAsOperator, "bed: the first screen shows the account held here")
    }

    /** The second step of forgetting an earlier account that a refused sign-in offered, on show. */
    private class Asked(val api: FakeAppApi, val m: TrustModel, val offer: EarlierAccountKnown)

    /**
     * A sign-in refused because this phone remembers an earlier account under the address, whose copy it keeps ([copyKept])
     * with [kept] vaults under Recently removed: the second step of forgetting that account is on show.
     */
    private fun earlierAccountAsked(kept: Int?, copyKept: Boolean = true): Asked {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.SIGN_IN)
        val m = model(api)
        api.script.publicInstance.addAccount(eve, FakeScenes.PASSWORD)
        api.script.heldCopiesAtForget(kept)
        api.script.earlierAccountKnown = true
        api.script.earlierCopyKept = copyKept
        api.script.identityFault = true
        val screen = assertIs<EntryScreen.SignIn>(api.snapshot.entry)
        m.run({ entry.submitSignIn(screen, eve, FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertNotNull(api.snapshot.earlierAccount, "bed: the forgetting is offered")
        m.askToForgetEarlierAccount()
        val offer = assertNotNull(api.snapshot.earlierAccount)
        assertTrue(offer.confirming, "bed: its second step is on show")
        return Asked(api, m, offer)
    }

    /** [content] drawn in the app's theme, each piece under the one before. */
    private class Read(content: @Composable () -> Unit) {
        /** The theme's error color; it stands before the drawing, which sets it. */
        var error: Color = Color.Unspecified
            private set
        private val drawn = DrawnForReading(1f) {
            error = MaterialTheme.colorScheme.error
            Column { content() }
        }

        /** The lines on it, top to bottom. */
        val lines: List<String> = drawn.nodes(merged = false).sortedBy { it.boundsInRoot.top }.mapNotNull { DrawnForReading.textOf(it) }

        /** The color of the one line that reads [line]. */
        fun colorOf(line: String): Color = drawn.layout(line).layoutInput.style.color
    }

    @Test
    fun afterADeletionWithNoAnswerTheKeptVaultsComeRightAfterTheChangesNotSent() {
        for (kept in listOf<Int?>(1, 3, null)) for (locked in listOf(false, true)) {
            val case = "kept $kept, locked $locked"
            val (_, m) = deletionWithNoAnswer(kept, locked)
            val check = assertNotNull(m.forgetUnknownCheck())
            val held = assertNotNull(check.heldLine, "the check names the kept vaults ($case)")
            assertEquals(
                listOf(check.confirmLine, check.unsentLine, held).map { said(it) },
                forgetUnknownLines(check, confirming = true).map { it.shown() },
                "the second step's lines ($case)",
            )
            assertEquals(emptyList(), forgetUnknownLines(check, confirming = false), "the offer is its button alone ($case)")
        }
    }

    @Test
    fun theSecondStepDrawsTheKeptVaultsOnceAboveItsTwoButtons() {
        // Locked, where nothing of the vault is open: the step is drawn as the lock screen draws it.
        val (api, m) = deletionWithNoAnswer(2, locked = true)
        m.askToForgetUnknownDeletion()
        val check = assertNotNull(m.forgetUnknownAsked.value, "bed: the second step is on show")
        val held = said(assertNotNull(check.heldLine))
        val d = Read { ForgetUnknownDeletionOffer(m, api.snapshot) }
        assertEquals(1, d.lines.count { it == held }, "the kept vaults are named once: ${d.lines}")
        val buttons = listOf(UiText.ph(Placeholder.FORGET_UNKNOWN_DELETION_CONFIRM).shown(), UiText.of(CopyKey.CANCEL).shown())
        assertEquals(listOf(said(check.unsentLine), held) + buttons, d.lines.takeLast(4), "right after the changes not sent")
    }

    @Test
    fun theKeptVaultsStandInTheInkOfTheLinesBesideThem() {
        val (api, m) = deletionWithNoAnswer(2, locked = true)
        m.askToForgetUnknownDeletion()
        val check = assertNotNull(m.forgetUnknownAsked.value, "bed: the second step is on show")
        val held = said(assertNotNull(check.heldLine))
        val d = Read { ForgetUnknownDeletionOffer(m, api.snapshot) }
        assertEquals(d.colorOf(said(check.unsentLine)), d.colorOf(held), "as the changes not sent")
        assertNotEquals(d.error, d.colorOf(held), "plain ink, as the other lines of this step")
    }

    /**
     * The question is Material's own dialog, which this class does not draw, so the card's source is read: the dialog's
     * text is what is lost, then the account's own line of the kept vaults.
     */
    @Test
    fun theRemovalOfAnOperatorsAccountIsGivenTheKeptVaultsLineAfterWhatIsLost() {
        for (kept in listOf<Int?>(1, 3, null)) assertNotNull(operatorsAccountHeldHere(kept).heldLine, "the account names the kept vaults ($kept)")
        val screens = File("src/main/kotlin/io/silencelen/andvari/app/trust/EntryScreens.kt").readText()
        val card = screens.substringAfter("internal fun HeldOperatorCard(").substringBefore("\n}\n")
        val text = card.substringAfter("AlertDialog(").substringBefore("confirmButton = {")
        assertEquals(1, Regex("held\\.heldLine").findAll(text).count(), "the dialog's text is given the kept vaults' line once: $text")
        assertTrue(text.indexOf("held.removeLine") in 0 until text.indexOf("held.heldLine"), "after what is lost: $text")
        val drawn = screens.substringAfter("private fun WithWhatElseGoes(").substringBefore("\n}\n")
        assertTrue("Column(Modifier.verticalScroll(rememberScrollState()))" in drawn, "the text scrolls: $drawn")
        val line = "for (line in lines) Say(line, Modifier.padding(top = 8.dp))"
        assertTrue(drawn.indexOf("text()") in 0 until drawn.indexOf(line), "the kept vaults' line under it, a paragraph of its own in the same ink: $drawn")
    }

    @Test
    fun withNoKeptVaultTheQuestionsAreAsBefore() {
        for (locked in listOf(false, true)) {
            val (_, m) = deletionWithNoAnswer(0, locked)
            val check = assertNotNull(m.forgetUnknownCheck())
            assertNull(check.heldLine)
            assertEquals(listOf(check.confirmLine, check.unsentLine).map { said(it) }, forgetUnknownLines(check, confirming = true).map { it.shown() })
        }
        assertNull(operatorsAccountHeldHere(0).heldLine, "the removal says only what is lost")
    }

    /** The confirmation's lines are the shared code's list, drawn whole: the line of the kept vaults needs nothing of the app. */
    @Test
    fun theEarlierAccountsConfirmationDrawsItsLineOfTheKeptVaultsOnce() {
        // What a kept copy adds is the line of its changes not sent; what kept vaults add beside that is their own line.
        val bare = earlierAccountAsked(0, copyKept = false).offer.confirmLines
        val none = earlierAccountAsked(0).offer.confirmLines
        val unsent = said(assertNotNull(none.singleOrNull { line -> bare.none { it.key == line.key } }, "bed: the line of the changes not sent"))
        for (kept in listOf<Int?>(1, 3, null)) {
            val w = earlierAccountAsked(kept)
            val held = said(assertNotNull(w.offer.confirmLines.singleOrNull { line -> none.none { it.key == line.key } }, "the confirmation holds one line more ($kept)"))
            val lines = Read { EarlierAccountOffer(w.m, w.api.snapshot, w.offer) }.lines
            assertEquals(1, lines.count { it == held }, "the kept vaults are named once ($kept): $lines")
            assertTrue(unsent in lines, "the changes not sent are still said ($kept): $lines")
            assertEquals(lines.indexOf(unsent) + 1, lines.indexOf(held), "right after the changes not sent ($kept): $lines")
        }
    }
}
