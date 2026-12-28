package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.awt.EventQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Surface as SkiaSurface

/**
 * The desktop's questions that sign out, in the app's smallest window on Windows, with everything standing at once that the
 * sign-out deletes: a change that was not sent, a vault kept under Recently removed, and all that the account's notes still
 * have to tell. The question scrolls, so its last line can be brought whole into sight, and with it the buttons, which stand
 * under that line: in the first question, in the second, and over a copy that can't be opened.
 */
class SignOutQuestionsFitTheSmallestWindowTest {
    private val stay = UiText.ph(Placeholder.STAY_SIGNED_IN).shown()
    private val signOut = UiText.ph(Placeholder.SIGN_OUT).shown()
    private val signOutAnyway = UiText.ph(Placeholder.SIGN_OUT_ALL_THE_SAME).shown()

    /** The stand-in's computer, signed in, with everything standing that its sign-out question can have to say. */
    private class Computer {
        val api: FakeDesktopAppApi = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })

        init {
            val c = assertNotNull(api.fakeContent, "bed: the vault is open")
            c.setOffline(true)
            val saved = runBlocking { c.saveLogin(null, LoginInput("Bank", "me", "pw-Bank", listOf("https://bank.test"), "", "", false), null) }
            assertEquals(ActionResult.Ok, saved, "bed: a login is kept here, and not sent")
            api.script.heldCopiesAtSignOut(1)
            api.script.untoldAtSignOut = setOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_NEW_PASSWORD, CopyKey.UNTOLD_MESSAGES)
            m.onSnapshot(api.snapshot)
        }

        fun lock() {
            api.lock()
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "bed: locked")
        }

        fun check(): SignOutCheck = assertNotNull(api.signOutCheck(), "bed: a sign-out can be asked for")
    }

    /**
     * [content] drawn in a window with room for [WIDTH] by [HEIGHT] pixels, which is what the app's smallest window leaves
     * inside its frame on Windows. What is read and used is the window in front: the question's own.
     */
    @OptIn(InternalComposeUiApi::class)
    private class SmallestWindow(content: @Composable () -> Unit) {
        private val who = "the smallest window"
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val surface = SkiaSurface.makeRasterN32Premul(WIDTH, HEIGHT)
        private var t = 0L
        private val platform = object : PlatformContext by PlatformContext.Empty {
            // The window's size, so that a question's window is as wide as in the app (the empty context's size is zero).
            override val windowInfo: androidx.compose.ui.platform.WindowInfo = object : androidx.compose.ui.platform.WindowInfo {
                override val isWindowFocused: Boolean = false

                @androidx.compose.ui.ExperimentalComposeUiApi
                override val containerSize: IntSize = IntSize(WIDTH, HEIGHT)
            }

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
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(WIDTH, HEIGHT), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )

        init {
            alone { scene.setContent { AndvariDesktopTheme(ThemeMode.Light) { Surface { Column(Modifier.fillMaxSize()) { content() } } } } }
        }

        /** Runs [work] on this thread while the window's thread is held, as [RestoreTestKit.Drawn] does, and why it does. */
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

        private fun textOf(n: SemanticsNode): String? =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.takeIf { it.isNotBlank() }

        /** Everything in the window in front, in sight or not. */
        private fun front(): List<SemanticsNode> = owners.last().getAllSemanticsNodes(mergingEnabled = false)

        /** The one node that draws [text]. */
        private fun drawing(text: String): SemanticsNode {
            val all = front()
            return assertNotNull(all.singleOrNull { textOf(it) == text }, "\"$text\" is drawn, once: ${all.mapNotNull(::textOf)}")
        }

        /** What the window in front says, top to bottom, in sight or not. */
        fun lines(): List<String> = alone {
            frames()
            front().sortedBy { it.positionInRoot.y }.mapNotNull(::textOf)
        }

        /** Whether [text] can be seen whole: nothing of it is cut, by the place its words scroll in or by the window. */
        fun seen(text: String): Boolean = alone {
            frames()
            val n = drawing(text)
            val b = n.boundsInRoot
            b.top >= -0.5f && b.bottom <= HEIGHT + 0.5f && b.left >= -0.5f && b.right <= WIDTH + 0.5f &&
                b.height >= n.size.height - 0.5f && b.width >= n.size.width - 0.5f
        }

        /** Scrolls the question to its end. */
        fun scrollToItsEnd() {
            alone {
                frames()
                val question = assertNotNull(front().singleOrNull { SemanticsProperties.VerticalScrollAxisRange in it.config }, "the question can scroll")
                val scroll = assertNotNull(question.config.getOrNull(SemanticsActions.ScrollBy)?.action, "the question takes a scroll")
                assertTrue(scroll(0f, 20_000f), "the question is scrolled")
                // The scroll is animated: enough frames for it to end.
                frames(40)
            }
        }

        /** Clicks the button that says [text]. */
        fun press(text: String) {
            alone {
                frames()
                val button = generateSequence(drawing(text)) { it.parent }.firstOrNull { SemanticsActions.OnClick in it.config }
                val config = assertNotNull(button, "\"$text\" takes a click").config
                assertFalse(SemanticsProperties.Disabled in config, "\"$text\" can be clicked now")
                assertEquals(true, config[SemanticsActions.OnClick].action?.invoke(), "\"$text\" is clicked")
            }
        }

        fun close() {
            alone { scene.close() }
        }
    }

    /** [c]'s sign-out question in the smallest window, for [block]. */
    private fun asked(c: Computer, block: (SmallestWindow) -> Unit) {
        val w = SmallestWindow { SignOutQuestion(c.m, null, c.api.snapshot) {} }
        try {
            block(w)
        } finally {
            w.close()
        }
    }

    /**
     * [w] says [lines] in their order, each once. Its last one can be brought whole into sight, and [buttons] are in sight
     * with it. Where [theyDoNotFit], that last one or a button is out of sight at first, or cut.
     */
    private fun assertTheLastLineCanBeReached(w: SmallestWindow, lines: List<CopyLine>, buttons: List<String>, theyDoNotFit: Boolean = false) {
        val said = lines.map { UiText.of(it).shown() }
        assertEquals(said, w.lines().filter { it in said }, "each line is said once, in this order")
        val last = said.last()
        if (theyDoNotFit) assertFalse(w.seen(last) && buttons.all { w.seen(it) }, "bed: the question does not all fit this window")
        w.scrollToItsEnd()
        assertTrue(w.seen(last), "\"$last\" can be brought whole into sight")
        for (button in buttons) assertTrue(w.seen(button), "\"$button\" stands there too")
    }

    @Test
    fun theFirstQuestionScrollsToItsLastLineAndItsThreeButtonsStand() {
        val c = Computer()
        val check = c.check()
        val lines = listOfNotNull(check.line, check.heldLine) + check.notedLines
        assertEquals(
            listOf(
                CopyKey.SIGN_OUT_UNSENT_LOST_ONE, CopyKey.SIGN_OUT_HELD_LOST_ONE,
                CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_NEW_PASSWORD, CopyKey.UNTOLD_MESSAGES, CopyKey.UNTOLD_GOES,
            ),
            lines.map { it.key }, "bed: everything stands",
        )
        val sendFirst = UiText.of(assertNotNull(check.sendFirstLabel, "bed: the change can be sent first")).shown()
        asked(c) { w -> assertTheLastLineCanBeReached(w, lines, listOf(stay, sendFirst, signOut), theyDoNotFit = true) }
    }

    @Test
    fun theSecondQuestionShowsItsLastLineTooAndItsButtonsStand() {
        val c = Computer()
        val check = c.check()
        asked(c) { w ->
            w.press(signOut)
            assertTrue(signOutAnyway in w.lines(), "bed: a change waits, so a second question follows")
            assertTheLastLineCanBeReached(w, listOfNotNull(check.line, check.heldLine) + check.notedLines, listOf(stay, signOutAnyway))
        }
    }

    @Test
    fun theWindowOverACopyThatCannotBeOpenedShowsItsLastLineAndItsThreeButtonsStand() {
        val c = Computer()
        c.lock()
        c.api.script.openingFails(true)
        val check = c.check()
        val lines = listOfNotNull(check.unopenableLine) + check.notedLines
        assertEquals(
            listOf(CopyKey.SIGN_OUT_COPY_UNOPENABLE, CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_NEW_PASSWORD, CopyKey.UNTOLD_MESSAGES, CopyKey.UNTOLD_GOES),
            lines.map { it.key }, "bed: everything stands, over a copy that can't be opened",
        )
        val answers = listOf(assertNotNull(check.tryAgainLabel), assertNotNull(check.deleteCopyLabel)).map { UiText.of(it).shown() }
        asked(c) { w -> assertTheLastLineCanBeReached(w, lines, listOf(stay) + answers) }
    }

    private companion object {
        const val WIDTH = 464
        const val HEIGHT = 539
    }
}
