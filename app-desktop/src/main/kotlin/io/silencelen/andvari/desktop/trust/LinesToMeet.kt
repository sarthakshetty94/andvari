package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.focusable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

/** The question whose words are drawn here ([lineOfTheQuestion]); null elsewhere, and for the words on a button. */
internal val LocalLines = staticCompositionLocalOf<Lines?> { null }

/** The question whose answers are drawn here ([Held]); null elsewhere. */
internal val LocalAnswersTo = staticCompositionLocalOf<Lines?> { null }

/** A text that the keyboard's focus can come to, and whether it has, since the text came up. */
internal class Line {
    private val focus = FocusRequester()
    var met = false
        private set

    /** Goes on the text, ahead of what makes it focusable. */
    val place: Modifier = Modifier.onFocusChanged { if (it.isFocused) met = true }.focusRequester(focus)

    /** Gives it the keyboard's focus. */
    fun takesTheFocus() = focus.requestFocus()

    /** As [takesTheFocus], for a press that leads to it. It counts as met from then on, even if the focus doesn't come. */
    fun meet() {
        met = true
        takesTheFocus()
    }
}

/** The lines of one question ([QuestionDialog]), as they stand there now. */
internal class Lines {
    private val here = ArrayList<Line>()

    /** Of the lines that the focus hasn't been on since they came up, the one that came up first; null where there is none. */
    fun firstNotMet(): Line? = here.firstOrNull { !it.met }

    /** The question says something new now, so the second of its yes begins again. */
    fun comes(line: Line) {
        here += line
        pressesWaitAgain()
    }

    /** The question no longer says it, and the second of its yes begins again. */
    fun goes(line: Line) {
        here -= line
        pressesWaitAgain()
    }
}

/**
 * Goes on every text that a question can show ([QuestionDialog]), with the [words] that it says. In a question, Tab comes to
 * it, with the focus mark round it, and scrolls it into view, and the question knows whether the focus has been on it. Other
 * words in its place are a new line. Anywhere else this does nothing.
 */
@Composable
internal fun Modifier.lineOfTheQuestion(words: String): Modifier {
    val lines = LocalLines.current ?: return this
    val line = remember(lines, words) { Line() }
    DisposableEffect(line) {
        lines.comes(line)
        onDispose { lines.goes(line) }
    }
    val (_, mark) = focusMark(words, MaterialTheme.shapes.small)
    return then(MARK_AROUND_THE_LINE).then(line.place).then(mark).focusable().then(FOCUS_LINE_ROOM)
}

/** The focus mark's room ([FOCUS_LINE_ROOM]), taken from the space around the line. So nothing moves, with the mark or without. */
private val MARK_AROUND_THE_LINE = Modifier.layout { marked, room ->
    val side = FOCUS_LINE_SIDE.roundToPx()
    val over = 4.dp.roundToPx()
    val placed = marked.measure(room.offset(2 * side, 2 * over))
    layout((placed.width - 2 * side).coerceAtLeast(0), (placed.height - 2 * over).coerceAtLeast(0)) { placed.place(-side, -over) }
}
