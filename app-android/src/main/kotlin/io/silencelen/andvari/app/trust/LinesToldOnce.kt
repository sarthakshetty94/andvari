package io.silencelen.andvari.app.trust

import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

// Some lines are told once: the press beside them puts them away for good. The second tap of a double tap, or a tap meant
// for what stood there before, can land on such a press before anyone has read the line. So it does nothing until it has
// stood in its place for a second. The presses in the rows of the logins that autofill caught or saved wait the same way, and
// so does the undo of a change to a shared vault.

/** How long a press that waits has to stand in its place before it counts. */
internal const val PRESS_STANDS_MS = 1_000L

/**
 * How long something that starts to go from over the app is taken to stay on the screen. The app hears of it as it starts
 * to go. After that it slides or fades away. A window of the app that comes up, moves or is turned is taken to be in place
 * by then, too. Where the phone waits for the app to draw it, the time counts from the moment the phone has that frame
 * ([PressClock.takesShape]).
 */
internal const val STILL_GOES_MS = 500L

/**
 * What the presses that wait count their second by: the time ([nowMs]), and the moment from which they count it at the
 * earliest. [TrustModel] holds the app's. Where a part of the app is drawn without it, no press waits.
 */
internal class PressClock(val nowMs: () -> Long) {
    /** That moment: long ago where nothing has gone from over them yet, and still ahead while something goes. */
    var uncoveredMs: Long = Long.MIN_VALUE / 2
        private set

    /** The drawings that are watched, each with the place on the screen where it was seen last ([WatchesItsWindow]). */
    private val seen = mutableMapOf<View, IntOffset>()

    /** The drawings that came up, came back or took another shape, and that the app hasn't drawn since ([takesShape]). */
    private val undrawn = mutableSetOf<View>()

    /**
     * The phone's keyboard has come up or is gone ([KeyboardEnds]), or a press that waits has acted. Every such press begins
     * its second anew now.
     */
    fun uncovered() = countFrom(nowMs())

    /**
     * Something starts to go from over the presses that wait: a dialog, sheet or menu of the app; a window of the phone's
     * own, after which a window of the app has the focus again; the phone's small window with Paste and Copy, also as it
     * comes up anew ([PasteAndCopy]); the phone's keyboard, also as it starts to come up; what stood in front of the app as
     * it opens or comes back. Or a window of the app moves ([look]), or it comes up, comes back or takes another shape
     * ([takesShape]), and it can still be on its way when the app hears of it. Of all these, the phone says only of its
     * keyboard when it has finished, from Android 11 on ([KeyboardEnds]). So every press that waits begins its second anew
     * [STILL_GOES_MS] from now. Any other window that never takes the focus goes unheard here, such as a notification that
     * drops down or the handles for selecting text. No press waits for that.
     */
    fun goesFromOver() = countFrom(nowMs() + STILL_GOES_MS)

    fun watch(drawing: View) {
        seen[drawing] = onScreen(drawing)
    }

    fun forget(drawing: View) {
        seen.remove(drawing)
        undrawn.remove(drawing)
    }

    /**
     * [drawing] comes up, comes back or takes another shape, as when the phone is turned. As a rule, the phone waits for the
     * app's next frame, and only then moves the window into place or takes away what stood there meanwhile. The app can need
     * a while for that frame. So the presses that wait begin their second anew now, once more as the app starts to draw it
     * ([drawn]), and a last time once the phone has it. Android tells that last moment only where the phone's graphics
     * hardware draws the app, as it usually does.
     */
    fun takesShape(drawing: View) {
        undrawn += drawing
        goesFromOver()
        // Android looks for this before it starts to draw a frame. Asked for in [drawn], it would come a frame too late.
        drawing.viewTreeObserver.registerFrameCommitCallback { goesFromOver() }
    }

    /** The app starts to draw [drawing]. */
    fun drawn(drawing: View) {
        look()
        if (undrawn.remove(drawing)) goesFromOver()
    }

    /**
     * Looks where each watched drawing stands. Where one has moved, all that stands in it has. The phone can tell the new
     * place first and move the window there after that.
     */
    fun look() {
        for (one in seen) {
            val now = onScreen(one.key)
            if (now != one.value) {
                one.setValue(now)
                goesFromOver()
            }
        }
    }

    private fun onScreen(drawing: View): IntOffset = IntArray(2).also { drawing.getLocationOnScreen(it) }.let { IntOffset(it[0], it[1]) }

    /** That moment never moves back to an earlier one: something else can still be on its way out. */
    private fun countFrom(ms: Long) {
        uncoveredMs = maxOf(uncoveredMs, ms)
    }
}

internal val LocalPressClock = staticCompositionLocalOf<PressClock?> { null }

/** What the presses here belong to ([ToldOnce]); null where none of them waits. */
private val LocalToldOnce = compositionLocalOf<Any?> { null }

/** The presses that wait inside [ToldOnce]. Any other press there counts at once. */
private val PRESSES_THAT_WAIT = setOf(
    Placeholder.DISMISS, Placeholder.CLOSE,
    Placeholder.PENDING_SAVE_SAVE, Placeholder.PENDING_SAVE_DISCARD, Placeholder.APP_UPDATE_CONFIRM, Placeholder.APP_UPDATE_KEEP,
    Placeholder.APPLIED_SAVE_UNDO, Placeholder.APPLIED_SAVES_UNDO_ALL, Placeholder.APPLIED_SAVES_DISMISS,
    // The undo of a change to a shared vault, by each of its labels.
    Placeholder.VAULT_REMOVE_MEMBER, Placeholder.VAULT_ADD_THIS_PERSON, Placeholder.ROLE_CHANGE_CONFIRM, Placeholder.VAULT_CANCEL_OFFER,
    Placeholder.VAULT_RESTORE,
    // The two presses of the passkeys notice.
    Placeholder.PASSKEYS_OPEN, Placeholder.NOT_NOW,
)

/**
 * [content] holds a press that belongs to [told] and waits. It begins its second anew when [told] is another one than
 * before, or says something else now.
 */
@Composable
internal fun ToldOnce(told: Any, content: @Composable () -> Unit) = CompositionLocalProvider(LocalToldOnce provides told, content = content)

/** What [press] belongs to here, where it has to wait; null where it counts at once. */
@Composable
internal fun toldBeside(press: UiText): Any? = LocalToldOnce.current?.takeIf { (press as? UiText.Ph)?.placeholder in PRESSES_THAT_WAIT }

/**
 * A press that counts only once it has stood in its place for a second, and a second after what was over it is gone
 * ([PressClock]). Before that it takes a tap, a key or a screen reader's action and does nothing with it. A tap counts from
 * the moment the finger lands, a key and a screen reader's action from the moment they act. [place] goes on the button that is
 * pressed.
 */
internal class SteadyPress(private val clock: PressClock?) {
    /** Its place in all that its window draws, and which part of it is in view. */
    private var at: Pair<IntOffset, IntRect>? = null
    private var sinceMs = clock?.nowMs() ?: 0L
    private var landedMs: Long? = null

    val place: Modifier = if (clock == null) Modifier else Modifier
        .onGloballyPositioned {
            // Any move in what its window draws begins the second anew: a line above it that comes or goes, a page that is
            // scrolled, a dialog laid out anew for the keyboard. So does a change in how much of it is in view: a keyboard
            // that takes room from the page covers a row, and the row stays where it is as that keyboard goes. A keyboard
            // that floats takes no room, and changes neither. WatchesItsWindow sees that one go, except on Android 10, and
            // sees the window itself move.
            val page = it.findRootCoordinates()
            val inView = page.localBoundingBoxOf(it).intersect(Rect(Offset.Zero, page.size.toSize()))
            val now = it.positionInRoot().round() to inView.roundToIntRect()
            if (now != at) {
                at = now
                sinceMs = clock.nowMs()
            }
        }
        // Keyed by this press: if the button stayed while its press changed, it would go on telling the older one.
        .pointerInput(this) {
            awaitPointerEventScope {
                try {
                    while (true) {
                        val lands = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.changedToDownIgnoreConsumed() }
                        if (lands && landedMs == null) {
                            // The window, or all that it draws, can have moved on the screen since it was last drawn.
                            clock.look()
                            landedMs = clock.nowMs()
                        }
                        // The button acts between these two, as the finger lifts.
                        if (awaitPointerEvent(PointerEventPass.Final).changes.none { it.pressed }) landedMs = null
                    }
                } finally {
                    landedMs = null
                }
            }
        }

    /** Does [act] where this press counts by now, and nothing where it doesn't. */
    fun press(act: () -> Unit) {
        if (clock == null) return act()
        val pressedMs = landedMs ?: clock.nowMs()
        if (pressedMs - maxOf(sinceMs, clock.uncoveredMs) < PRESS_STANDS_MS) return
        act()
        // What stood under it can come up in its place, with a press of its own there.
        clock.uncovered()
    }
}

/** The press that belongs to [told], one for each [told]. It counts at once where [told] is null. */
@Composable
internal fun rememberSteadyPress(told: Any?): SteadyPress {
    val clock = LocalPressClock.current
    return remember(clock, told) { SteadyPress(clock.takeIf { told != null }) }
}

/**
 * Stands in the app's page and in each of its dialogs and sheets, and watches the window that it is drawn in. It tells the
 * [PressClock] as that window comes up or comes back, and each time it gets the focus, for example back from the phone's
 * fingerprint prompt. It does so, too, when the phone's keyboard comes up or goes there, when the window has moved on the
 * screen, and when the phone was turned or gives the app another part of the screen.
 */
@Composable
internal fun WatchesItsWindow() {
    val clock = LocalPressClock.current ?: return
    val window = LocalWindowInfo.current
    // A window gets the focus as it opens, and can still be coming up then. If the focus comes later, something else had it.
    LaunchedEffect(clock, window) { snapshotFlow { window.isWindowFocused }.collect { if (it) clock.goesFromOver() } }
    val view = LocalView.current
    // As the window comes up, and each time the phone was turned or the app has another part of the screen.
    DisposableEffect(clock, view, LocalConfiguration.current) {
        clock.takesShape(view)
        // So that the app draws it now in any case. Otherwise the next touch could be what has it drawn, and the press that
        // the touch makes wouldn't count.
        view.invalidate()
        onDispose {}
    }
    // Each time the app starts, for example as it comes back after the phone had stopped it.
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        clock.takesShape(view)
        view.invalidate()
    }
    DisposableEffect(clock, view) {
        // The phone tells the window's outermost view as soon as its keyboard starts to come or go. What Compose says of
        // the keyboard changes only once it has left the screen. On Android 10, a keyboard that floats never reads as
        // shown, so its going isn't seen here. Nothing else in the app listens on that view.
        val root = view.rootView
        var keyboard = false
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val shown = insets.isVisible(WindowInsetsCompat.Type.ime())
            // As it comes up, it covers presses, too, and it can push up what the window draws.
            if (keyboard != shown) clock.goesFromOver()
            keyboard = shown
            // The view still does with the insets what it does by itself.
            ViewCompat.onApplyWindowInsets(v, insets)
        }
        // From Android 11 on, the phone also tells that view when the keyboard has finished coming or going. On Android 10
        // it doesn't, and the library's own stand-in there would hand the window's insets on to the page, which gets its
        // own already.
        val tellsTheEnd = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        if (tellsTheEnd) ViewCompat.setWindowInsetsAnimationCallback(root, KeyboardEnds(clock))
        // The keyboard can push what a window draws, and the phone can move a window, with nothing in it laid out anew. As a
        // rule it is drawn again then. Where it isn't, a press that waits finds out as the finger lands.
        val drawn = ViewTreeObserver.OnDrawListener { clock.drawn(view) }
        clock.watch(view)
        view.viewTreeObserver.addOnDrawListener(drawn)
        // The app may hear that the phone was turned, and draw a frame in the old size, before the new size comes. A dialog
        // takes another size, too, when it says something else, and the phone centers it anew then.
        val resized = View.OnLayoutChangeListener { _, left, top, right, bottom, wasLeft, wasTop, wasRight, wasBottom ->
            if (right - left != wasRight - wasLeft || bottom - top != wasBottom - wasTop) clock.takesShape(view)
        }
        view.addOnLayoutChangeListener(resized)
        onDispose {
            ViewCompat.setOnApplyWindowInsetsListener(root, null)
            if (tellsTheEnd) ViewCompat.setWindowInsetsAnimationCallback(root, null)
            view.viewTreeObserver.removeOnDrawListener(drawn)
            view.removeOnLayoutChangeListener(resized)
            clock.forget(view)
        }
    }
}

/**
 * Tells [clock] when the phone's keyboard has finished coming or going. In a window with such a listener, the phone moves
 * its keyboard in step with the app: a little longer than without one, fast first both ways, and without fading.
 */
private class KeyboardEnds(private val clock: PressClock) : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
    override fun onProgress(insets: WindowInsetsCompat, runningAnimations: MutableList<WindowInsetsAnimationCompat>): WindowInsetsCompat = insets

    override fun onEnd(animation: WindowInsetsAnimationCompat) {
        if (animation.typeMask and WindowInsetsCompat.Type.ime() != 0) clock.uncovered()
    }
}

/**
 * The phone's small window with Paste, Copy and the like, for the text fields in one window of the app. [clock] is told as
 * it goes or comes up anew. Each window of the app has its own, so the page asks for this, and each dialog and sheet does.
 */
@Composable
internal fun pasteAndCopy(clock: PressClock?): TextToolbar {
    val phones = LocalTextToolbar.current
    return remember(clock, phones) { if (clock == null) phones else PasteAndCopy(phones, clock) }
}

/**
 * The phone's own ([phones]), with [clock] told. That window never takes the focus, and a tap goes through it as soon as it
 * starts to fade. The text field that brought it up says here when it goes or comes up anew. Where the phone itself has
 * taken it away meanwhile, [status] still says that it is up, and the clock is told once more than it has to be.
 */
private class PasteAndCopy(private val phones: TextToolbar, private val clock: PressClock) : TextToolbar {
    override val status: TextToolbarStatus get() = phones.status

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        // Where it is up already, it can come up anew in another place, or with other presses.
        tellsIfItIsUp()
        phones.showMenu(rect, onCopyRequested, onPasteRequested, onCutRequested, onSelectAllRequested)
    }

    override fun hide() {
        tellsIfItIsUp()
        phones.hide()
    }

    private fun tellsIfItIsUp() {
        if (status == TextToolbarStatus.Shown) clock.goesFromOver()
    }
}

/**
 * Stands beside something drawn over the page for as long as that is drawn, and tells the [PressClock] as it starts to go.
 */
@Composable
private fun GoesFromOver() {
    val clock = LocalPressClock.current ?: return
    DisposableEffect(clock) { onDispose { clock.goesFromOver() } }
}

// Material's dialog, sheet and menu under their own names, each with GoesFromOver. The dialog and the sheet also have
// WatchesItsWindow and pasteAndCopy, in parts that are drawn in their own window. Every screen here draws these.

/** [part] of a dialog or sheet, with the [pasteAndCopy] of the window that it is drawn in. */
@Composable
private fun InItsWindow(part: @Composable () -> Unit) = CompositionLocalProvider(LocalTextToolbar provides pasteAndCopy(LocalPressClock.current), content = part)

/** [closesFromBeside]: whether a tap beside the dialog asks to close it, as Back does. */
@Composable
internal fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    closesFromBeside: Boolean = true,
) {
    GoesFromOver()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            WatchesItsWindow()
            InItsWindow(confirmButton)
        },
        dismissButton = dismissButton?.let { part -> @Composable { InItsWindow(part) } },
        title = title?.let { part -> @Composable { InItsWindow(part) } },
        text = text?.let { part -> @Composable { InItsWindow(part) } },
        properties = DialogProperties(dismissOnClickOutside = closesFromBeside),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModalBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    containerColor: Color,
    dragHandle: (@Composable () -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    GoesFromOver()
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismissRequest, sheetState = sheetState, containerColor = containerColor,
        dragHandle = dragHandle?.let { part -> @Composable { InItsWindow(part) } },
    ) {
        WatchesItsWindow()
        InItsWindow { content() }
    }
}

@Composable
internal fun DropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    androidx.compose.material3.DropdownMenu(expanded = expanded, onDismissRequest = onDismissRequest) {
        // Inside it: Material draws this for as long as the menu is on the screen.
        GoesFromOver()
        content()
    }
