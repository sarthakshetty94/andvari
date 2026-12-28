package io.silencelen.andvari.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.AndroidUiDispatcher
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Compose draws every change through one dispatcher, the same one for all the tests of a process. What one test leaves on the
 * main thread must not keep the next one from drawing ([WatchedTestApplication]).
 *
 * The cases run in the order of their names, two by two: the first of a pair leaves something, and the second draws.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ATestDrawsWhateverTheOneBeforeItLeftTest {
    private val mainThread get() = shadowOf(Looper.getMainLooper())

    /** A screen says one thing, then another: both are drawn. */
    private fun aScreenDrawsWhatChanges() {
        var says by mutableStateOf("first")
        val drawn = ArrayList<String>()
        val window = Robolectric.buildActivity(ComponentActivity::class.java).create()
        try {
            window.get().setContent {
                val now = says
                SideEffect { drawn += now }
            }
            window.start().resume().visible().windowFocusChanged(true)
            mainThread.idleFor(Duration.ofMillis(100))
            assertEquals(listOf("first"), drawn.distinct(), "bed: the screen is drawn")
            says = "second"
            mainThread.idleFor(Duration.ofMillis(100))
            assertEquals(listOf("first", "second"), drawn.distinct(), "the change is drawn, too")
        } finally {
            window.pause().stop().destroy()
        }
    }

    @Test
    fun a1_aTestEndsWhileComposesWorkWaitsForItsTurn() {
        ComposeLiveness.rearm()
        CoroutineScope(AndroidUiDispatcher.Main).launch { }
        assertFalse(mainThread.isIdle, "bed: the work waits on the main thread, and the test ends")
    }

    @Test
    fun a2_theNextTestDrawsWhatChanges() = aScreenDrawsWhatChanges()

    @Test
    fun b1_aTestEndsWhileSomethingStillMoves() {
        ComposeLiveness.rearm()
        var frames = 0
        CoroutineScope(AndroidUiDispatcher.Main).launch {
            while (true) withFrameNanos { frames++ }
        }
        repeat(100) { if (frames < 3) mainThread.runOneTask() }
        assertTrue(frames >= 3, "bed: it moves from frame to frame, and the test ends")
    }

    @Test
    fun b2_theNextTestDrawsWhatChanges() = aScreenDrawsWhatChanges()
}
