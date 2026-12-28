package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.offset

/** Whoever used the app this short a time ago is taken to be at the computer still ([TrustModel.usedWithin]). */
private const val STILL_THERE_MS = 30_000L

/**
 * A notice that nothing says again once it is closed: [text], and under it the one Close that takes it away ([onClose]).
 * The Close counts only once it has stood in its place for a second, with the window in front. A key, or a press by assistive
 * technology, counts only once the text has had the keyboard's focus since it came up, or was given it: such a press before
 * that gives the text the focus and takes nothing away. Tab comes to the text before the Close, and the focus mark goes round
 * it. A click counts by itself, also one that assistive technology makes at that spot: the two can't be told apart. The mark's
 * room at the sides is taken from the margin, so the words start where those of the other notices do.
 *
 * A dialog of the app ([AlertDialog]) or a menu of the menu bar can lie over the Close. When it goes, the Close's second
 * begins again, so the second click of a double click there closes nothing. Something of another program can lie there too,
 * while the focus stays with the app. So the second also begins again when the mouse's pointer comes into the window
 * ([pointerComesIn]). [SteadyPress] says the rest.
 *
 * Where [typing] is given, the text fills the column, and it also takes the focus once by itself: as it comes up, where the
 * window is in front and the person has just used the app, and otherwise when the window next comes to the front. While the
 * person is typing, as [typing] says, it leaves the focus where it is.
 */
@Composable
internal fun OnlyTelling(model: TrustModel, text: UiText, typing: (() -> Boolean)? = null, onClose: () -> Unit) {
    // Other words are another notice: its text hasn't had the focus yet, and its Close has only just come.
    key(text.shown()) {
        val window = LocalWindowInfo.current
        val line = remember { Line() }
        val close = remember(window) { SteadyPress(model::clockMs, window) { line.takeIf { !it.met } } }
        close.StandsInTheWindow()
        val (_, mark) = focusMark(text.shown(), MaterialTheme.shapes.small)
        val width = if (typing == null) Modifier else Modifier.fillMaxWidth()
        Say(text, width.then(MARK_IN_THE_MARGIN).then(line.place).then(mark).then(FOCUS_LINE_ROOM).focusable())
        Box(close.place) { Quieter(UiText.ph(Placeholder.DISMISS)) { close.press(onClose) } }
        val inFront = window.isWindowFocused
        var wasBehind by remember { mutableStateOf(false) }
        LaunchedEffect(inFront) {
            // Whoever brings the window to the front is there.
            if (!inFront) wasBehind = true
            else if (!line.met && typing != null && !typing() && (wasBehind || model.usedWithin(STILL_THERE_MS))) line.takesTheFocus()
        }
    }
}

/**
 * The app's own dialog, drawn as Material's. When it goes, the second of each press that waits ([SteadyPress]) begins again.
 * Every screen of the app draws its dialogs with this one, or with [BasicAlertDialog].
 */
@Composable
internal fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) = OverThePage {
    androidx.compose.material3.AlertDialog(onDismissRequest, confirmButton, dismissButton = dismissButton, title = title, text = text)
}

/** As [AlertDialog], for a [content] that draws all of the dialog ([QuestionDialog]). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BasicAlertDialog(onDismissRequest: () -> Unit, content: @Composable () -> Unit) = OverThePage {
    androidx.compose.material3.BasicAlertDialog(onDismissRequest, content = content)
}

/**
 * When what lies over the page goes, the presses that wait begin their second again. Its words and its answers belong to no
 * question that it was opened from.
 */
@Composable
private fun OverThePage(dialog: @Composable () -> Unit) {
    DisposableEffect(Unit) { onDispose { pressesWaitAgain() } }
    CompositionLocalProvider(LocalLines provides null, LocalAnswersTo provides null, content = dialog)
}

/**
 * Goes on everything that the app's window draws. When the mouse's pointer comes into the window, the second of each press
 * that waits ([SteadyPress]) begins again.
 */
internal fun Modifier.pointerComesIn(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        var left = false
        while (true) {
            val type = awaitPointerEvent(PointerEventPass.Initial).type
            // If the system doesn't say that the pointer came back, the first thing it does in the window counts as that.
            if (left || type == PointerEventType.Enter) pressesWaitAgain()
            left = type == PointerEventType.Exit
        }
    }
}

/** The focus mark's room at the sides of a notice's text ([FOCUS_LINE_ROOM]), taken from the margin around its column. */
private val MARK_IN_THE_MARGIN = Modifier.layout { marked, room ->
    val side = FOCUS_LINE_SIDE.roundToPx()
    val placed = marked.measure(room.offset(horizontal = 2 * side))
    layout((placed.width - 2 * side).coerceAtLeast(0), placed.height) { placed.place(-side, 0) }
}
