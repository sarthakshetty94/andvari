package io.silencelen.andvari.desktop.trust

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull

/** [text] without the marks that only say where a line may break. */
internal fun withoutBreakMarks(text: String): String = text.filterNot { it == Char(0x200B) || it == Char(0x2060) }

/** What [owner] draws and the keyboard's focus can come to, from the top, but for its buttons and its fields. */
internal fun linesThatTakeTheFocus(owner: SemanticsOwner): List<SemanticsNode> = owner.getAllSemanticsNodes(mergingEnabled = false)
    .filter { SemanticsProperties.Text in it.config && SemanticsActions.RequestFocus in it.config }
    .filterNot { line -> generateSequence(line) { it.parent }.any { SemanticsActions.OnClick in it.config || SemanticsActions.SetText in it.config } }
    .sortedBy { it.positionInRoot.y }

/**
 * The keyboard's focus comes to each line of the dialog that lies over the page, from the top. [owners] are what the window
 * draws, the page first, and [draws] draws it again after each. Where no dialog lies over the page, nothing happens.
 */
internal fun goThroughTheWords(owners: Collection<SemanticsOwner>, draws: () -> Unit) {
    val dialog = owners.drop(1).lastOrNull() ?: return
    for (line in linesThatTakeTheFocus(dialog)) {
        line.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
        draws()
    }
}
