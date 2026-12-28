package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/**
 * A question whose words can be more than the window holds. It looks like Material's dialog, but [title], [text] and the
 * answers stand in one scroll, the answers last. The way out ([dismissButton]) comes first and the yes last; without a
 * [dismissButton], [confirmButton] holds all the answers in that order. An answer that doesn't fit beside the others goes
 * to the next row. Where the question is taller than the window, a scroll bar stands at its side. [words] are what it says
 * about what goes with its yes: where they change, it goes back to its top.
 *
 * Tab comes to each of its lines before the answers ([lineOfTheQuestion]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuestionDialog(
    words: Any,
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) = BasicAlertDialog(onDismissRequest) {
    val scroll = key(words) { rememberScrollState() }
    val lines = remember { Lines() }
    Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor, tonalElevation = AlertDialogDefaults.TonalElevation) {
        Box(propagateMinConstraints = true) {
            Column(Modifier.verticalScroll(scroll).padding(24.dp)) {
                CompositionLocalProvider(LocalLines provides lines) {
                    if (title != null) Part(AlertDialogDefaults.titleContentColor, MaterialTheme.typography.headlineSmall) { Column(Modifier.padding(bottom = 16.dp)) { title() } }
                    if (text != null) Part(AlertDialogDefaults.textContentColor, MaterialTheme.typography.bodyMedium) {
                        Column(Modifier.padding(bottom = 24.dp), Arrangement.spacedBy(8.dp)) { text() }
                    }
                }
                CompositionLocalProvider(LocalAnswersTo provides lines) {
                    Part(MaterialTheme.colorScheme.primary, MaterialTheme.typography.labelLarge) {
                        FlowRow(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            dismissButton?.invoke()
                            confirmButton()
                        }
                    }
                }
            }
            // The library draws it only where there is something to scroll. Left to itself, it is black in both themes.
            VerticalScrollbar(
                rememberScrollbarAdapter(scroll), Modifier.matchParentSize().wrapContentWidth(Alignment.End).padding(horizontal = 4.dp, vertical = 28.dp),
                style = defaultScrollbarStyle().copy(unhoverColor = MaterialTheme.colorScheme.outline, hoverColor = MaterialTheme.colorScheme.onSurfaceVariant),
            )
        }
    }
}

/** A part of the question, in the ink and the letters that Material's dialog gives it. */
@Composable
private fun Part(ink: Color, letters: TextStyle, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalContentColor provides ink) { ProvideTextStyle(letters, content) }
