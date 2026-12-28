package io.silencelen.andvari.app.trust

import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.launchOvertakable

/**
 * A notice that nothing says again once it is closed: each of [lines] as a paragraph of its own, and under the last one the
 * one Close that takes them all away ([onClose]). The Close counts only once it has stood in its place for a second
 * ([ToldOnce]). While a screen reader works the screen by touch, it counts only once the reader has stood on every one of
 * the lines, or was led there: a press before that leads the reader to the first line that it hasn't stood on, and takes
 * nothing away. [paragraph] is every line's own modifier.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OnlyTelling(lines: List<UiText>, enabled: Boolean = true, paragraph: Modifier = Modifier, onClose: () -> Unit) {
    val words = lines.map { withoutBreakMarks(it.shown()) }
    // Other words are another notice: none of its lines was met yet, and its Close has only just come.
    key(words) {
        val unmet = remember { LinesNotMet(words) }
        val page = LocalView.current
        DisposableEffect(page) {
            val reader = ReaderOnThePage.of(page)
            reader?.tell(unmet)
            onDispose { reader?.leave(unmet) }
        }
        val scope = rememberCoroutineScope()
        ToldOnce(words) {
            Say(lines.first(), paragraph.bringIntoViewRequester(unmet.place(0)))
            for (n in 1 until lines.size) NoticeSecondParagraph(lines[n], paragraph.bringIntoViewRequester(unmet.place(n)))
            Quieter(UiText.ph(Placeholder.DISMISS), enabled = enabled) {
                val next = if (page.isReadByTouch()) unmet.takeFirst() else null
                if (next == null) onClose()
                else scope.launchOvertakable {
                    try {
                        // A line can lie out of view, and the reader can't be put on it there.
                        next.place.bringIntoView()
                    } finally {
                        // Also where something else scrolled the page meanwhile, which ends that call.
                        page.putReaderOn(next.words)
                    }
                }
            }
        }
    }
}

/** The lines of one notice ([OnlyTelling]), and which of them a screen reader has stood on since the notice came up. */
@OptIn(ExperimentalFoundationApi::class)
private class LinesNotMet(words: List<String>) {
    class Line(val words: String) {
        val place = BringIntoViewRequester()
        var met = false
    }

    private val lines = words.map { Line(it) }

    fun place(n: Int): BringIntoViewRequester = lines[n].place

    /** The reader stands on [words] now. */
    fun standsOn(words: String) {
        for (line in lines) if (line.words == words) line.met = true
    }

    /**
     * The first line that the reader hasn't stood on; null where there is none. The reader is led there now, so the line
     * counts as met from here on, also where the phone doesn't let the app put the reader there: nobody is kept from closing
     * the notice.
     */
    fun takeFirst(): Line? = lines.firstOrNull { !it.met }?.also { it.met = true }
}

/** Whether a screen reader works the screen by touch now, such as TalkBack. */
private fun View.isReadByTouch(): Boolean =
    context.getSystemService(AccessibilityManager::class.java)?.let { it.isEnabled && it.isTouchExplorationEnabled } == true

/** Puts the screen reader on the line of this page that reads [words]. */
private fun View.putReaderOn(words: String) {
    val line = (this as? RootForTest)?.semanticsOwner?.getAllSemanticsNodes(mergingEnabled = false)
        ?.firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == words } } ?: return
    accessibilityNodeProvider?.performAction(line.id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
}

/**
 * Tells what a screen reader stands on, each time it comes to stand on something of [page]. Compose reports each such step
 * to the phone by way of the view that its page stands in, and has no call of its own for it. So this listens on that view
 * and hands every report on.
 */
private class ReaderOnThePage(private val page: View) : View.AccessibilityDelegate() {
    private val told = ArrayList<LinesNotMet>()

    /** From now on, [lines] hears the words of each text that the reader comes to stand on. */
    fun tell(lines: LinesNotMet) {
        told += lines
    }

    fun leave(lines: LinesNotMet) {
        told -= lines
    }

    override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: AccessibilityEvent): Boolean {
        if (child === page && event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
            val words = page.accessibilityNodeProvider?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)?.text?.toString()
            if (words != null) for (lines in told) lines.standsOn(words)
        }
        return super.onRequestSendAccessibilityEvent(host, child, event)
    }

    companion object {
        /** The one for [page], put in its place at the first call; null where something else listens there already. */
        fun of(page: View): ReaderOnThePage? {
            val around = page.parent as? ViewGroup ?: return null
            val there = around.accessibilityDelegate
            if (there is ReaderOnThePage && there.page === page) return there
            if (there != null && there !is ReaderOnThePage) return null
            return ReaderOnThePage(page).also { around.accessibilityDelegate = it }
        }
    }
}
