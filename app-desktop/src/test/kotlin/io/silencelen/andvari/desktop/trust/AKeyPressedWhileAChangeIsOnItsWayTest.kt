package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.StateObject
import androidx.compose.runtime.snapshots.StateRecord
import androidx.compose.runtime.snapshots.readable
import androidx.compose.runtime.snapshots.writable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import io.silencelen.andvari.desktop.ThemeMode
import java.awt.EventQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A key pressed in a [LookWindow] while the window's thread hands an earlier change on to the page: what the key changed is
 * drawn too. Compose 1.7.3 takes the list of changes that wait, hands them on, and then puts an empty list in its place
 * without another look. So a change that another thread adds in between is lost, and the page never draws it. [LookWindow]
 * presses its keys on the window's thread, so the key waits until the earlier change has been handed on.
 */
class AKeyPressedWhileAChangeIsOnItsWayTest {
    @Test
    fun whatTheKeyChangedIsDrawn() {
        val earlier = ChangeStoppedOnItsWay()
        var presses by mutableStateOf(0)
        val window = LookWindow(ThemeMode.Light, 320, 240) { KeysPage({ "earlier ${earlier.value}" }, { "presses $presses" }) { presses++ } }
        try {
            window.settle("the page as it starts") { "earlier 0" in it && "presses 0" in it }
            window.press(Key.DirectionDown)
            window.settle("what a key changed with no other change on its way") { "presses 1" in it }
            earlier.stopNext = true
            earlier.value = 1
            assertTrue(earlier.stopped.await(Settle.SETTLE_MS, TimeUnit.MILLISECONDS), "the window's thread stops while it hands the earlier change on")
            window.press(Key.DirectionDown)
            earlier.goOn.countDown()
            window.settle("the earlier change and what the key changed") { "earlier 1" in it && "presses 2" in it }
        } finally {
            window.close()
        }
    }
}

/** A page of two lines, each drawn again only when its words change. It has the focus, and each key down calls [pressed]. */
@Composable
private fun KeysPage(first: () -> String, second: () -> String, pressed: () -> Unit) {
    val focus = remember { FocusRequester() }
    Column(
        Modifier.onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown) pressed()
            true
        }.focusRequester(focus).focusTarget(),
    ) {
        Line(first)
        Line(second)
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun Line(words: () -> String) {
    Text(words())
}

/**
 * A number the page shows. With [stopNext], the window's thread stops while it hands the next change of this number on to
 * the page (Compose looks a changed state up by its hash code there), until [goOn] or for two seconds at most. The limit is
 * needed: a key pressed on that thread gets its turn only after this change, and the test calls [goOn] only after the key.
 */
private class ChangeStoppedOnItsWay : StateObject {
    private class Kept(var number: Int) : StateRecord() {
        override fun create(): StateRecord = Kept(number)
        override fun assign(value: StateRecord) {
            number = (value as Kept).number
        }
    }

    private var kept: StateRecord = Kept(0)
    override val firstStateRecord: StateRecord get() = kept
    override fun prependStateRecord(value: StateRecord) {
        kept = value
    }

    var value: Int
        get() = (kept as Kept).readable(this).number
        set(new) = (kept as Kept).writable(this) { number = new }

    @Volatile var stopNext = false
    val stopped = CountDownLatch(1)
    val goOn = CountDownLatch(1)

    override fun equals(other: Any?) = this === other

    override fun hashCode(): Int {
        if (stopNext && EventQueue.isDispatchThread() && Throwable().stackTrace.any { it.methodName == "recordModificationsOf" }) {
            stopNext = false
            stopped.countDown()
            goOn.await(2, TimeUnit.SECONDS)
        }
        return System.identityHashCode(this)
    }
}
