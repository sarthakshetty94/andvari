package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.toSize
import java.awt.AWTEvent
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import javax.swing.MenuSelectionManager
import javax.swing.event.ChangeListener

/** How long a press that waits has to stand in its place before it counts ([SteadyPress]). */
private const val PRESS_STANDS_MS = 1_000L

/** The clock by which presses wait ([TrustModel.clockMs]); null where none waits. */
internal val LocalPressClock = staticCompositionLocalOf<(() -> Long)?> { null }

/** What the presses here wait for ([Held]); null where they count at once. */
private val LocalSteadyPress = compositionLocalOf<SteadyPress?> { null }

/**
 * Each press in [content] waits ([SteadyPress]). [asked] is what these presses are about, by its words or its id: where that
 * changes, new buttons take the old ones' place, and a click that began on an old one does nothing. Null where the presses
 * count at once, also inside others that wait. Among a question's answers ([QuestionDialog]), a key or a press by assistive
 * technology counts only once the focus has been on each of the question's lines, too.
 */
@Composable
internal fun Held(asked: Any?, content: @Composable () -> Unit) {
    val clock = LocalPressClock.current
    if (asked == null || clock == null) return CompositionLocalProvider(LocalSteadyPress provides null, content = content)
    val window = LocalWindowInfo.current
    val lines = LocalAnswersTo.current
    key(asked) {
        val steady = remember(clock, window, lines) { SteadyPress(clock, window) { lines?.firstNotMet() } }
        steady.StandsInTheWindow()
        CompositionLocalProvider(LocalSteadyPress provides steady) { Column(steady.place) { content() } }
    }
}

/** A question's yes, which waits ([Held]); it belongs to what is [asked]. */
@Composable
internal fun YesButton(asked: Any, text: UiText, enabled: Boolean = true, onClick: () -> Unit) = Held(asked) { DialogButton(text, enabled, onClick) }

/** [onClick] as a press here makes it: it waits where [Held] says so. */
@Composable
internal fun waits(onClick: () -> Unit): () -> Unit {
    val steady = LocalSteadyPress.current ?: return onClick
    return { steady.press(onClick) }
}

/** The presses that wait and stand in the window now. */
private val pressesInTheWindow = LinkedHashSet<SteadyPress>()

/** The second of each begins again, for example when what lay over them goes, or when they're about something else now. */
internal fun pressesWaitAgain() = pressesInTheWindow.forEach { it.waitsAgain() }

/** What the toolkit is asked for: all that it tells of the mouse, but for its wheel, and which window has the focus. */
private const val TOLD = AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK or AWTEvent.WINDOW_FOCUS_EVENT_MASK

/**
 * Hears the app's window come to the front, and the mouse's pointer come into it. The toolkit tells its listeners before the
 * window itself, so a click that comes right after one of these finds the second begun again. The presses that wait can also
 * stand in a dialog, and a dialog can't tell whether the pointer comes to it from the page around it or from outside the
 * window. So the toolkit is asked.
 */
private val theWindowHears = object : AWTEventListener {
    private var left = false

    override fun eventDispatched(event: AWTEvent) {
        when (event.id) {
            WindowEvent.WINDOW_GAINED_FOCUS -> pressesWaitAgain()
            WindowEvent.WINDOW_LOST_FOCUS -> {}
            else -> {
                // If the system doesn't say that the pointer came back, the first thing it does in the window counts as that.
                if (left || event.id == MouseEvent.MOUSE_ENTERED) pressesWaitAgain()
                left = event.id == MouseEvent.MOUSE_EXITED
            }
        }
    }
}

/**
 * A press that counts only while the [window] is in front, and only once it has stood in its place for a second there, by the
 * clock [nowMs]. A click, a key or a press by assistive technology that doesn't count does nothing, and the second begins
 * again. So of clicks that come less than a second apart, only the first can count. A click counts from the moment the
 * mouse's button went down, and the window has to be in front by then. The others count from the moment they act.
 *
 * The second also begins again when the mouse's button goes down on the press too early, when the press moves or another
 * part of it comes into view, when a dialog of the app or a menu of the menu bar that lay over it goes, when another press
 * that waits has acted, when the words over it change, when the window comes to the front, and when the mouse's pointer
 * comes into the window.
 *
 * [firstNotMet] is a line over it that the keyboard's focus hasn't been on. While there is one, a key or a press by assistive
 * technology takes the focus to that line instead, and the second begins again. A click counts by itself, also one that
 * assistive technology makes at that spot: the two can't be told apart.
 */
internal class SteadyPress(private val nowMs: () -> Long, private val window: WindowInfo, private val firstNotMet: () -> Line?) {
    /** The mouse's button went down on it at [atMs], with the window in front or behind another one. */
    private class Down(val atMs: Long, val inFront: Boolean)

    /** Where it stands in the window, and which part of it is in view. */
    private var at: Pair<Offset, Rect>? = null
    private var sinceMs = nowMs()

    /** While the mouse's button is down on it. */
    private var down: Down? = null

    /** Only while that button goes up: a press that is made then is its click. */
    private var click: Down? = null

    /** Goes around the button, or around all those that this is for. */
    val place: Modifier = Modifier
        .onGloballyPositioned {
            val page = it.findRootCoordinates()
            val now = it.positionInWindow() to page.localBoundingBoxOf(it).intersect(Rect(Offset.Zero, page.size.toSize()))
            if (now != at) {
                at = now
                waitsAgain()
            }
        }
        .pointerInput(this) {
            awaitPointerEventScope {
                try {
                    while (true) {
                        val mouse = awaitPointerEvent(PointerEventPass.Initial).changes
                        if (mouse.any { it.changedToDownIgnoreConsumed() }) {
                            down = Down(nowMs(), window.isWindowFocused)
                            // Too early: the second begins again, also where no click comes of it.
                            if (hasOnlyJustCome(nowMs())) waitsAgain()
                        }
                        if (mouse.none { it.pressed }) {
                            click = down
                            down = null
                        }
                        // The button acts between these two passes, as the mouse's button goes up.
                        awaitPointerEvent(PointerEventPass.Final)
                        click = null
                    }
                } finally {
                    down = null
                    click = null
                }
            }
        }

    /** The menu bar's menus changed. Once none of them is open, the second begins again. */
    private val menuWent = ChangeListener { if (MenuSelectionManager.defaultManager().selectedPath.isEmpty()) waitsAgain() }

    /** For as long as this is drawn, the press hears of what goes from over it. */
    @Composable
    fun StandsInTheWindow() = DisposableEffect(this) {
        if (pressesInTheWindow.isEmpty()) Toolkit.getDefaultToolkit().addAWTEventListener(theWindowHears, TOLD)
        pressesInTheWindow += this@SteadyPress
        MenuSelectionManager.defaultManager().addChangeListener(menuWent)
        onDispose {
            MenuSelectionManager.defaultManager().removeChangeListener(menuWent)
            pressesInTheWindow -= this@SteadyPress
            if (pressesInTheWindow.isEmpty()) Toolkit.getDefaultToolkit().removeAWTEventListener(theWindowHears)
        }
    }

    /** The second begins again. */
    fun waitsAgain() {
        sinceMs = nowMs()
    }

    /** Its second wasn't over yet at [ms]. */
    private fun hasOnlyJustCome(ms: Long): Boolean = ms - sinceMs < PRESS_STANDS_MS

    /** Does [act] where the press that is made now counts. */
    fun press(act: () -> Unit) {
        val click = click
        if (!window.isWindowFocused || click?.inFront == false || hasOnlyJustCome(click?.atMs ?: nowMs())) return waitsAgain()
        val line = if (click == null) firstNotMet() else null
        if (line != null) {
            // So a second press right after this one doesn't count either.
            waitsAgain()
            return line.meet()
        }
        act()
        // Another press that waits can come up where this one was, or move there.
        pressesWaitAgain()
    }
}
