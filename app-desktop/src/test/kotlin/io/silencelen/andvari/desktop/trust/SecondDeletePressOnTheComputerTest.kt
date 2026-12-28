@file:OptIn(InternalComposeUiApi::class)

package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A second press of Delete account while the first one's request is still out. The shared code refuses it at once and
 * the first deletion goes on, so nothing is said of the second press, and the page draws the first one under way until
 * its answer comes: the button is a spinner and takes no press. Drawn off screen over the shared code's stand-in. The
 * second click comes before the page is drawn again, as the second of two quick clicks can.
 */
class SecondDeletePressOnTheComputerTest {
    private val delete = UiText.ph(Placeholder.DELETION_CONFIRM).shown()

    @Test
    fun theSecondPressHasNoLine() {
        assertNull(deletionLine(DeletionResult.UNDER_WAY), "the page shows the first one under way")
    }

    @Test
    fun aSecondQuickClickSaysNothingAndTheFirstDeletionGoesOnToItsEnd() {
        val page = Page()
        try {
            page.readyToDelete()
            page.twoQuickClicks()
            assertNull(page.said(), "nothing is said of the second click")
            page.frames()
            assertNull(page.said(), "nor once the page is drawn again")
            page.api.script.releaseHold()
            page.m.onSnapshot(page.api.snapshot)
            assertEquals(AppPhase.ENTRY, page.api.snapshot.phase, "the first deletion went on to its end")
            assertNotNull(page.m.accountDeletedNotice(), "and the first screen says that the account was deleted")
        } finally {
            page.close()
        }
    }

    @Test
    fun theFirstDeletionIsDrawnUnderWayUntilItsAnswerComes() {
        for (second in listOf(false, true)) {
            val page = Page()
            val which = if (second) "after two quick clicks" else "after one click"
            try {
                page.readyToDelete()
                assertNull(page.spinner(), "bed: nothing runs yet")
                if (second) page.twoQuickClicks() else page.firstClick()
                // Drawn again and again while the request is out.
                repeat(5) { time ->
                    page.frames()
                    assertTrue(page.api.script.holding, "bed: the first request is still out")
                    val spinner = assertNotNull(page.spinner(), "$which, drawing $time: the button is a spinner named $delete; drawn ${page.lines()}")
                    assertTrue(SemanticsProperties.Disabled in page.pressOf(spinner).config, "$which, drawing $time: and takes no press")
                    assertTrue(delete !in page.lines(), "$which, drawing $time: its words are not drawn beside the spinner")
                }
                page.api.script.releaseHold()
                page.m.onSnapshot(page.api.snapshot)
                page.frames()
                assertEquals(AppPhase.ENTRY, page.api.snapshot.phase, "$which: the deletion's answer came")
                assertNull(page.spinner(), "$which: and nothing is drawn under way any more")
            } finally {
                page.close()
            }
        }
    }

    /** Settings' Delete account section over the stand-in, its plan read, in a window that takes clicks as a real one does. */
    private inner class Page {
        val api: FakeDesktopAppApi = FakeScenes.desktopAt(FakeScene.DELETION)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val surface = SkiaSurface.makeRasterN32Premul(WIDTH, HEIGHT)
        private var t = 0L
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(WIDTH, HEIGHT), Dispatchers.Unconfined,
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

        init {
            scene.setContent {
                AndvariDesktopTheme(ThemeMode.Light) {
                    Surface {
                        val s: AppSnapshot by api.snapshots.collectAsState()
                        Column { s.account?.let { DeleteAccountSection(m, s, it) } }
                    }
                }
            }
            frames()
        }

        /** Four frames, 50 ms apart, once every change made so far has reached the drawing. */
        fun frames() {
            Settle.windowThread("SecondDeletePressOnTheComputerTest.Page")
            repeat(4) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
        }

        private fun nodes(): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

        private fun textOf(n: SemanticsNode): String = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }

        /** The words drawn, top to bottom. */
        fun lines(): List<String> = nodes().filter { it.boundsInRoot.height > 0f }.sortedBy { it.boundsInRoot.top }.map(::textOf).filter { it.isNotBlank() }

        /** The spinner that stands in the button's place while work runs, named by the button's words; null where none is drawn. */
        fun spinner(): SemanticsNode? = nodes().firstOrNull { n ->
            n.config.getOrNull(SemanticsProperties.StateDescription) == "working" && delete in n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }

        /** The press [n] is drawn in. */
        fun pressOf(n: SemanticsNode): SemanticsNode =
            assertNotNull(generateSequence(n) { it.parent }.firstOrNull { SemanticsActions.OnClick in it.config }, "a press is drawn round it: ${lines()}")

        private fun node(words: String): SemanticsNode = assertNotNull(nodes().firstOrNull { textOf(it) == words }, "$words is drawn: ${lines()}")

        /** Types [value] into the field labelled [label], as typing it does. */
        private fun type(label: String, value: String) {
            val field = assertNotNull(generateSequence(node(label)) { it.parent }.firstOrNull { SemanticsActions.SetText in it.config }, "$label labels a field")
            assertTrue(assertNotNull(field.config[SemanticsActions.SetText].action)(AnnotatedString(value)), "$label takes typing")
            frames()
        }

        private var at = Offset.Unspecified

        /** The account's address and its password typed: the button takes a press. */
        fun readyToDelete() {
            type(UiText.ph(Placeholder.DELETION_TYPE_EMAIL, FakeScenes.EMAIL).shown(), FakeScenes.EMAIL)
            type(UiText.ph(Placeholder.PASSWORD_FIELD).shown(), FakeScenes.PASSWORD)
            val button = pressOf(node(delete))
            assertTrue(SemanticsProperties.Disabled !in button.config, "bed: the deletion can be asked for: ${lines()}")
            at = button.boundsInRoot.center
        }

        /** The mouse's button pressed and released on the page's button, with no frame drawn. */
        private fun click() {
            scene.sendPointerEvent(PointerEventType.Move, at)
            scene.sendPointerEvent(PointerEventType.Press, at, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, at, button = PointerButton.Primary)
        }

        /** The first click, whose request gets no answer until the test lets it come. */
        fun firstClick() {
            api.script.holdNext()
            click()
            m.onSnapshot(api.snapshot)
            assertTrue(api.script.holding, "bed: the first click's request is out")
        }

        /** Two clicks with no frame between them, the second refused as the shared code refuses it. */
        fun twoQuickClicks() {
            firstClick()
            api.script.forceNext(DeletionResult.UNDER_WAY)
            click()
            m.onSnapshot(api.snapshot)
            assertTrue(api.script.holding, "bed: the first click's request is still out")
        }

        /** The words the page says of an answer now; null where it says nothing. */
        fun said(): String? = m.saidOn(api.snapshot)?.text?.shown()

        fun close() = scene.close()
    }

    private companion object {
        const val WIDTH = 900
        const val HEIGHT = 1600
    }
}
