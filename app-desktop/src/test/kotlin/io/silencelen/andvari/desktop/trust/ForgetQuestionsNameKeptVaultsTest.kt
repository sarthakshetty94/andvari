package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface as SkiaSurface
import java.awt.EventQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Two more questions delete the vaults this computer keeps under Recently removed, which the account no longer has at the
 * server: forgetting the account after a deletion that got no answer, and forgetting an earlier account. Each names them
 * once, right after what it says of the changes not sent, in the shared code's own line; with none kept, each is as it was.
 */
class ForgetQuestionsNameKeptVaultsTest {
    private class At(val api: FakeDesktopAppApi, val m: TrustModel) {
        /** The offer to forget the account after a deletion that got no answer. */
        val unknown: ForgetUnknownDeletion get() = assertNotNull(m.forgetUnknownCheck(), "bed: the forgetting is offered")
    }

    private val eve = "eve@example.com"
    private val cancel = UiText.of(CopyKey.CANCEL).shown()
    private val forget = UiText.ph(Placeholder.FORGET_UNKNOWN_CONFIRM).shown()

    private fun said(line: CopyLine): String = UiText.of(line).shown()

    private fun model(api: FakeDesktopAppApi): TrustModel =
        TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }

    /** A deletion of the account got no answer, with [kept] vaults under Recently removed: the vault open, or [locked]. */
    private fun deletionWithNoAnswer(kept: Int?, locked: Boolean = false): At {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = model(api)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        api.script.heldCopiesAtForget(kept)
        api.script.deletionOutcomeUnknown = true
        m.onSnapshot(api.snapshot)
        if (locked) {
            m.lockNow()
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        }
        return At(api, m)
    }

    /**
     * A sign-in refused because this computer remembers an earlier account under the address, whose copy it keeps
     * ([copyKept]) with [kept] vaults under Recently removed: the second step of forgetting that account is on show.
     */
    private fun earlierAccountAsked(kept: Int?, copyKept: Boolean = true): Pair<At, EarlierAccountKnown> {
        val api = FakeScenes.desktopAt(FakeScene.SIGN_IN)
        val m = model(api)
        api.script.publicInstance.addAccount(eve, FakeScenes.PASSWORD)
        api.script.heldCopiesAtForget(kept)
        api.script.earlierAccountKnown = true
        api.script.earlierCopyKept = copyKept
        api.script.identityFault = true
        val screen = assertIs<EntryScreen.SignIn>(api.snapshot.entry)
        m.run({ entry.submitSignIn(screen, eve, FakeScenes.PASSWORD) })
        val offered = assertNotNull(api.snapshot.earlierAccount, "bed: the forgetting is offered")
        m.quietly { m.api.entry.askToForgetEarlierAccount(offered) }
        val asked = assertNotNull(api.snapshot.earlierAccount)
        assertTrue(asked.confirming, "bed: its second step is on show")
        return At(api, m) to asked
    }

    private fun drawn(content: @Composable () -> Unit): List<String> {
        val d = RestoreTestKit.Drawn(content)
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    /** The lines of the second step of forgetting the account after a deletion that got no answer, top to bottom. */
    private fun At.secondStep(): List<String> {
        val check = unknown
        m.askToForgetAfterUnknownDeletion(check)
        assertSame(check, m.forgetUnknownAsked.value, "bed: the second step is on show")
        return drawn { ForgetUnknownDeletionOffer(m, api.snapshot) }
    }

    /**
     * [content] in a window of [width] x [height] pixels at density 1, whose lines can be read for their color. Each piece
     * of work on its scene runs while the window's thread is held, as [RestoreTestKit.Drawn] does.
     */
    @OptIn(InternalComposeUiApi::class)
    private class Window(width: Int, height: Int, content: @Composable () -> Unit) {
        private val who = "ForgetQuestionsNameKeptVaultsTest.Window"
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
                    override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                        override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                            owners += semanticsOwner
                        }

                        override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                            owners -= semanticsOwner
                        }

                        override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                        override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
                    }
                }
            },
            {},
        )
        private val surface = SkiaSurface.makeRasterN32Premul(width, height)
        private var t = 0L

        /** The theme's error color. */
        var error: Color = Color.Unspecified
            private set

        init {
            alone {
                scene.setContent {
                    MaterialTheme {
                        error = MaterialTheme.colorScheme.error
                        Surface { Column { content() } }
                    }
                }
            }
        }

        /** Runs [work] while the window's thread is held, then waits until that thread has done what it was given meanwhile. */
        private fun <T> alone(work: () -> T): T {
            val held = CountDownLatch(1)
            val done = CountDownLatch(1)
            EventQueue.invokeLater {
                held.countDown()
                done.await()
            }
            val r = try {
                assertTrue(held.await(Settle.SETTLE_MS, TimeUnit.MILLISECONDS), "$who: the window's thread did not answer within ${Settle.SETTLE_MS} ms")
                work()
            } finally {
                done.countDown()
            }
            Settle.windowThread(who)
            return r
        }

        /** [n] frames, 50 ms apart. */
        private fun frames(n: Int = 3) = repeat(n) {
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        /** The one node that draws [line]. */
        private fun node(line: String): SemanticsNode {
            val found = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .filter { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == line }
            assertEquals(1, found.size, "one node draws \"$line\"")
            return found.single()
        }

        fun colorOf(line: String): Color = alone {
            frames()
            val laid = ArrayList<TextLayoutResult>()
            val read = assertNotNull(node(line).config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "\"$line\" is laid out")
            assertTrue(read(laid), "\"$line\" is laid out")
            laid.single().layoutInput.style.color
        }

        fun close() = alone { scene.close() }
    }

    @Test
    fun afterADeletionWithNoAnswerTheKeptVaultsComeRightAfterTheChangesNotSent() {
        for (kept in listOf<Int?>(1, 3, null)) for (locked in listOf(false, true)) {
            val case = "kept $kept, locked $locked"
            val a = deletionWithNoAnswer(kept, locked)
            val check = a.unknown
            val unsent = said(check.unsentLine)
            val held = said(assertNotNull(check.heldLine, "the check names the kept vaults ($case)"))
            assertEquals(listOf(unsent, held), forgetUnknownConfirmLines(check).map { it.shown() }.takeLast(2), "the last two lines ($case)")
            val lines = a.secondStep()
            assertEquals(1, lines.count { it == held }, "the kept vaults are named once ($case): $lines")
            assertEquals(listOf(unsent, held, cancel, forget), lines.takeLast(4), "right after the changes not sent, above the two buttons ($case)")
        }
    }

    @Test
    fun afterADeletionWithNoAnswerTheKeptVaultsStandInTheErrorColorAsTheChangesNotSentDo() {
        val a = deletionWithNoAnswer(2)
        val check = a.unknown
        a.m.askToForgetAfterUnknownDeletion(check)
        val w = Window(480, 900) { ForgetUnknownDeletionOffer(a.m, a.api.snapshot) }
        try {
            for (line in listOf(check.unsentLine, assertNotNull(check.heldLine))) assertEquals(w.error, w.colorOf(said(line)), said(line))
        } finally {
            w.close()
        }
    }

    @Test
    fun withNoKeptVaultTheQuestionIsAsBefore() {
        val a = deletionWithNoAnswer(0)
        val check = a.unknown
        assertNull(check.heldLine)
        val step = listOf(check.confirmLine, check.unsentLine).map { said(it) }
        assertEquals(step, forgetUnknownConfirmLines(check).map { it.shown() })
        assertEquals(step + listOf(cancel, forget), a.secondStep())
    }

    /** The confirmation's lines are the shared code's list, drawn whole: the line of the kept vaults needs nothing of the window. */
    @Test
    fun theEarlierAccountsConfirmationDrawsItsLineOfTheKeptVaultsOnce() {
        // What a kept copy adds is the line of its changes not sent; what kept vaults add beside that is their own line.
        val bare = earlierAccountAsked(0, copyKept = false).second.confirmLines
        val none = earlierAccountAsked(0).second.confirmLines
        val unsent = said(assertNotNull(none.singleOrNull { line -> bare.none { it.key == line.key } }, "bed: the line of the changes not sent"))
        for (kept in listOf<Int?>(1, 3, null)) {
            val (a, asked) = earlierAccountAsked(kept)
            val held = said(assertNotNull(asked.confirmLines.singleOrNull { line -> none.none { it.key == line.key } }, "the confirmation holds one line more ($kept)"))
            val lines = drawn { EarlierAccountOffer(a.m, a.api.snapshot) }
            assertEquals(1, lines.count { it == held }, "the kept vaults are named once ($kept): $lines")
            assertTrue(unsent in lines, "the changes not sent are still said ($kept): $lines")
            assertEquals(lines.indexOf(unsent) + 1, lines.indexOf(held), "right after the changes not sent ($kept): $lines")
        }
    }
}
