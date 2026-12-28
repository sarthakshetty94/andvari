@file:OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)

package io.silencelen.andvari.desktop.trust

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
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
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface as SkiaSurface
import java.awt.AWTEvent
import java.awt.EventQueue
import java.awt.Toolkit
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.MenuElement
import javax.swing.MenuSelectionManager
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A window of the app, worked as a person does: with the mouse, with the keyboard, or by assistive technology. It is in front
 * unless [inFront] says otherwise, and the mouse's pointer is in it from the start. Each piece of work on it is done while
 * the window's own thread waits, as in [RestoreTestKit.Drawn], which says why.
 */
internal class OnlyTellingWindow(width: Int = 900, height: Int = 3000, inFront: Boolean = true, content: @Composable () -> Unit) {
    /** What took the keyboard's focus, in order. */
    val focus = ArrayList<String>()

    private var front by mutableStateOf(inFront)
    private var size by mutableStateOf(IntSize(width, height))
    private val owners = LinkedHashSet<SemanticsOwner>()
    private val surface = SkiaSurface.makeRasterN32Premul(width, height)
    private var t = 0L
    private val platform = object : PlatformContext by PlatformContext.Empty {
        override val windowInfo: WindowInfo = object : WindowInfo {
            override val isWindowFocused: Boolean get() = front
            override val containerSize: IntSize get() = size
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
        Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
        object : ComposeSceneContext {
            override val platformContext: PlatformContext = platform
        },
        {},
    )

    init {
        alone {
            scene.setContent { CompositionLocalProvider(LocalFocusLog provides focus) { MaterialTheme { content() } } }
            frames()
            scene.sendPointerEvent(PointerEventType.Enter, CORNER)
            frames()
        }
    }

    private fun <T> alone(work: () -> T): T {
        val who = "OnlyTellingWindow"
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

    private fun frames() = repeat(4) {
        t += 50_000_000L
        surface.canvas.clear(0)
        scene.render(surface.canvas.asComposeCanvas(), t)
    }

    // ---- what is drawn ----

    private fun nodes(): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

    private fun textOf(n: SemanticsNode): String? =
        n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.takeIf { it.isNotEmpty() }

    private fun texts(): List<SemanticsNode> = nodes().filter { textOf(it) != null && it.boundsInRoot.run { width > 0f && height > 0f } }.sortedBy { it.boundsInRoot.top }

    /** What the window says, from the top. What came in since the last look is drawn first. */
    fun lines(): List<String> = alone {
        frames()
        texts().mapNotNull { textOf(it) }
    }

    private fun line(text: String): SemanticsNode = assertNotNull(texts().singleOrNull { textOf(it) == text }, "rig: \"$text\" stands there once: ${texts().map { textOf(it) }}")

    /** Where the words of [text] stand. */
    fun place(text: String): Rect = alone { line(text).boundsInRoot }

    fun holdsTheFocus(text: String): Boolean = alone { line(text).config.getOrNull(SemanticsProperties.Focused) == true }

    /** The control named [name] right under [line]. */
    private fun under(line: String, name: String): SemanticsNode {
        val read = texts()
        val at = read.indexOfFirst { textOf(it) == line }
        assertTrue(at >= 0 && read.getOrNull(at + 1)?.let { textOf(it) } == name, "rig: \"$name\" stands right under \"$line\": ${read.map { textOf(it) }}")
        return assertNotNull(generateSequence(read[at + 1]) { it.parent }.firstOrNull { SemanticsActions.OnClick in it.config }, "rig: \"$name\" takes a press")
    }

    /**
     * Where each button that reads [name], or is named so, stands, from the top and as far as it's in view: on the page, or
     * [inTheDialog] that lies over it.
     */
    fun buttons(name: String, inTheDialog: Boolean = false): List<Rect> = alone {
        frames()
        buttonsNamed(name, inTheDialog).map { it.boundsInRoot }
    }

    private fun buttonsNamed(name: String, inTheDialog: Boolean): List<SemanticsNode> {
        val part = if (inTheDialog) assertNotNull(owners.drop(1).lastOrNull(), "rig: a dialog lies over the page") else owners.first()
        return part.getAllSemanticsNodes(mergingEnabled = false)
            .filter { textOf(it) == name || name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            .mapNotNull { one -> generateSequence(one) { it.parent }.firstOrNull { SemanticsActions.OnClick in it.config } }
            .distinctBy { it.id }.filter { it.boundsInRoot.run { width > 0f && height > 0f } }.sortedBy { it.boundsInRoot.top }
    }

    /** What the dialog over the page says that the keyboard's focus can come to, from the top. No button is among it. */
    fun linesOfTheDialog(): List<String> = alone {
        frames()
        linesThatTakeTheFocus(assertNotNull(owners.drop(1).lastOrNull(), "rig: a dialog lies over the page")).mapNotNull { textOf(it) }
    }

    // ---- what a person does ----

    private fun clickAt(at: Offset) {
        scene.sendPointerEvent(PointerEventType.Move, at)
        scene.sendPointerEvent(PointerEventType.Press, at, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        scene.sendPointerEvent(PointerEventType.Release, at, button = PointerButton.Primary)
        frames()
    }

    /** A click of the mouse on the control named [name] right under [line]. */
    fun clickUnder(line: String, name: String) = alone { clickAt(under(line, name).boundsInRoot.center) }

    /** A click of the mouse on the one control named [name], on the page or in a dialog over it. */
    fun click(name: String) = alone { clickAt(line(name).boundsInRoot.center) }

    /** A click of the mouse at one place of the window. */
    fun clicksAt(at: Offset) = alone { clickAt(at) }

    /** The mouse's button goes down at that place, and stays down. */
    fun theButtonGoesDownAt(at: Offset) = alone {
        scene.sendPointerEvent(PointerEventType.Move, at)
        scene.sendPointerEvent(PointerEventType.Press, at, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        frames()
    }

    /** It goes up again, at that place. */
    fun theButtonGoesUpAt(at: Offset) = alone {
        scene.sendPointerEvent(PointerEventType.Release, at, button = PointerButton.Primary)
        frames()
    }

    /** When a window hears that it is in front, where a click brings it there. */
    enum class InFront { BEFORE_THE_CLICK, WHILE_THE_BUTTON_IS_DOWN, AFTER_THE_CLICK }

    /** Another window is in front. A click at one place of this one brings it there, and nothing is drawn before the click is over. */
    fun clicksItToTheFront(at: Offset, heard: InFront) = alone {
        assertTrue(!front, "rig: another window is in front")
        scene.sendPointerEvent(PointerEventType.Move, at)
        frames()
        if (heard == InFront.BEFORE_THE_CLICK) hearsOfTheFront(true)
        scene.sendPointerEvent(PointerEventType.Press, at, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        if (heard == InFront.WHILE_THE_BUTTON_IS_DOWN) hearsOfTheFront(true)
        scene.sendPointerEvent(PointerEventType.Release, at, button = PointerButton.Primary)
        if (heard == InFront.AFTER_THE_CLICK) hearsOfTheFront(true)
        frames()
    }

    /** The mouse's pointer comes into the window from outside it, as the toolkit tells it, whatever lies over the page. */
    fun thePointerComesFromOutside() = alone {
        val there = JPanel()
        there.dispatchEvent(MouseEvent(there, MouseEvent.MOUSE_ENTERED, 0L, 0, 1, 1, 0, false))
        frames()
    }

    /** The mouse's pointer leaves the window and comes back into it. */
    fun thePointerLeavesAndComesBack() = alone {
        scene.sendPointerEvent(PointerEventType.Exit, CORNER)
        frames()
        scene.sendPointerEvent(PointerEventType.Enter, CORNER)
        frames()
    }

    /** A menu of the menu bar opens and goes again, as Swing's menu manager tells it. */
    fun aMenuOpensAndGoes() = alone {
        val menus = MenuSelectionManager.defaultManager()
        menus.selectedPath = arrayOf<MenuElement>(JMenuItem("x"))
        menus.clearSelectedPath()
        frames()
    }

    /** The mouse's button goes down on that control, and [meanwhile] happens before it goes up there. */
    fun slowClickUnder(line: String, name: String, meanwhile: () -> Unit) = alone {
        val at = under(line, name).boundsInRoot.center
        scene.sendPointerEvent(PointerEventType.Move, at)
        scene.sendPointerEvent(PointerEventType.Press, at, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        frames()
        meanwhile()
        scene.sendPointerEvent(PointerEventType.Release, at, button = PointerButton.Primary)
        frames()
    }

    /** The window comes to the front, or ([yes] false) another one does. */
    fun inFront(yes: Boolean) = alone {
        hearsOfTheFront(yes)
        frames()
    }

    /** Those who listen to the toolkit hear of it first, and then the window, as in the app. */
    private fun hearsOfTheFront(yes: Boolean) {
        val told = object : AWTEvent(this, if (yes) WindowEvent.WINDOW_GAINED_FOCUS else WindowEvent.WINDOW_LOST_FOCUS) {}
        Toolkit.getDefaultToolkit().getAWTEventListeners(AWTEvent.WINDOW_FOCUS_EVENT_MASK).forEach { it.eventDispatched(told) }
        front = yes
    }

    /** The window is made lower by so many pixels, so what stands in its middle moves up. */
    fun becomesLower(by: Int) = alone {
        size = IntSize(size.width, size.height - by)
        scene.size = size
        frames()
    }

    /** Another window is in front, and a click on that control brings this one there. */
    fun clickFromBehindUnder(line: String, name: String) = slowClickUnder(line, name) {
        hearsOfTheFront(true)
        frames()
    }

    /** Assistive technology acts on that control, wherever the focus is. */
    fun actUnder(line: String, name: String) = alone {
        assertNotNull(under(line, name).config.getOrNull(SemanticsActions.OnClick)?.action, "rig: \"$name\" can be acted on")()
        frames()
    }

    /** Assistive technology acts on the one button that reads [name], on the page or [inTheDialog] over it, wherever the focus is. */
    fun acts(name: String, inTheDialog: Boolean = false) = alone {
        frames()
        val one = assertNotNull(buttonsNamed(name, inTheDialog).singleOrNull(), "rig: one button is named \"$name\"")
        assertNotNull(one.config.getOrNull(SemanticsActions.OnClick)?.action, "rig: \"$name\" can be acted on")()
        frames()
    }

    /** Whether the one button that reads [name], on the page or [inTheDialog] over it, is off. */
    fun isOff(name: String, inTheDialog: Boolean = false): Boolean = alone {
        frames()
        val one = assertNotNull(buttonsNamed(name, inTheDialog).singleOrNull(), "rig: one button is named \"$name\"")
        SemanticsProperties.Disabled in one.config
    }

    private fun key(key: Key, shift: Boolean = false) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isShiftPressed = shift))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, isShiftPressed = shift))
        frames()
    }

    fun tab() = alone { key(Key.Tab) }

    fun enter() = alone { key(Key.Enter) }

    fun space() = alone { key(Key.Spacebar) }

    /** Tab, until the focus is on something that reads [text]. */
    fun tabTo(text: String) = alone {
        for (n in 1..60) {
            key(Key.Tab)
            if (focus.lastOrNull() == text) return@alone
        }
        assertEquals(text, focus.lastOrNull(), "rig: Tab comes there: $focus")
    }

    /** Tab with Shift held, from the end of the page upwards, until the focus is on something that reads [text]. */
    fun tabBackTo(text: String) = alone {
        for (n in 1..60) {
            key(Key.Tab, shift = true)
            if (focus.lastOrNull() == text) return@alone
        }
        assertEquals(text, focus.lastOrNull(), "rig: Tab with Shift comes there: $focus")
    }

    /** The person types [value] into the first field that hides what is typed. */
    fun typesThePassword(value: String) = alone {
        val field = assertNotNull(nodes().firstOrNull { SemanticsProperties.Password in it.config && SemanticsActions.SetText in it.config }, "rig: a password field")
        assertNotNull(field.config.getOrNull(SemanticsActions.RequestFocus)?.action, "rig: it takes the focus")()
        frames()
        assertNotNull(field.config.getOrNull(SemanticsActions.SetText)?.action, "rig: it takes text")(AnnotatedString(value))
        frames()
    }

    /** Where the first field that hides what is typed stands. */
    fun placeOfThePasswordField(): Rect = alone { nodes().first { SemanticsProperties.Password in it.config && SemanticsActions.SetText in it.config }.boundsInRoot }

    /** Whether the first field that hides what is typed holds the focus. */
    fun thePasswordFieldHoldsTheFocus(): Boolean = alone {
        nodes().first { SemanticsProperties.Password in it.config && SemanticsActions.SetText in it.config }.config.getOrNull(SemanticsProperties.Focused) == true
    }

    fun close() = alone { scene.close() }

    private companion object {
        /** A place in the window with nothing of the page on it. */
        val CORNER = Offset(1f, 1f)
    }
}
