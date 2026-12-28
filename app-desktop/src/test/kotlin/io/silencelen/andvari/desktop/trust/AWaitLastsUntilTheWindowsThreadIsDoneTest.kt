package io.silencelen.andvari.desktop.trust

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import java.awt.EventQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [Settle.screen] also waits until the window's thread has told the scene of a change that the drawing itself made. A menu
 * that closes takes a few frames, and the last of them writes that it is over. Where the window's thread takes that change
 * before the scene does, the scene doesn't know of it until that thread has told it, which can take a while on a busy
 * machine. A test that looked at the window before that would still find the menu in it.
 */
class AWaitLastsUntilTheWindowsThreadIsDoneTest {
    @Test
    fun whatTheWindowsThreadStillHasToTellIsDrawnBeforeTheWaitEnds() {
        val asked = CountDownLatch(1)
        val told = AtomicBoolean(false)
        var renders = 0
        var drawn = false
        Settle.screen(
            "a change on its way",
            render = {
                if (told.get()) drawn = true
                if (++renders == 1) EventQueue.invokeLater {
                    asked.await(HELD_MS, TimeUnit.MILLISECONDS)
                    told.set(true)
                }
            },
            texts = { emptyList() },
            busy = { (told.get() && !drawn).also { asked.countDown() } },
            ready = { true },
        )
        assertTrue(drawn, "the change is drawn when the wait ends, after $renders renders")
    }

    /** Stands there until it goes, as a menu does. It goes in [frames] frames, and the last of them writes that it is over. */
    private class GoesInFrames(private val frames: Int) {
        val isThere = mutableStateOf(true)
        var goes by mutableStateOf(false)
        var stands = false
            private set

        /** Opens once the window's thread has taken that last change, before the scene knows of it. */
        val taken = CountDownLatch(1)
        var wasTaken = false
            private set

        @Composable
        fun Drawn() {
            if (goes) LaunchedEffect(Unit) {
                repeat(frames) { withFrameNanos { } }
                isThere.value = false
                wasTaken = taken.await(Settle.SETTLE_MS, TimeUnit.MILLISECONDS)
            }
            if (isThere.value) {
                DisposableEffect(Unit) {
                    stands = true
                    onDispose { stands = false }
                }
                Text("It stands there.")
            }
        }
    }

    /** Whether what takes [frames] frames to go still stands there once the wait for that has ended. */
    private fun standsAfterTheWait(frames: Int): Boolean {
        val one = GoesInFrames(frames)
        val asked = CountDownLatch(1)
        // Listeners are told of a change in the order they were registered, so this one is told before the scene.
        val listener = Snapshot.registerApplyObserver { changed, _ ->
            if (one.isThere in changed && EventQueue.isDispatchThread()) {
                one.taken.countDown()
                asked.await(HELD_MS, TimeUnit.MILLISECONDS)
            }
        }
        val scene = ImageComposeScene(300, 100, Density(1f)) { one.Drawn() }
        try {
            var t = 0L
            fun settle(what: String) = Settle.screen(
                what,
                render = {
                    repeat(4) {
                        t += 50_000_000L
                        scene.render(t).close()
                    }
                },
                texts = { emptyList() },
                busy = { scene.hasInvalidations().also { if (one.taken.count == 0L) asked.countDown() } },
                ready = { true },
            )
            settle("it stands there")
            assertTrue(one.stands, "rig: it stands there")
            one.goes = true
            settle("it goes")
            assertTrue(one.wasTaken, "rig: the window's thread takes the last change before the scene does")
            return one.stands
        } finally {
            asked.countDown()
            listener.dispose()
            scene.close()
        }
    }

    @Test
    fun whatGoesInAFewFramesIsGoneWhenTheWaitEndsWhereverItsLastFrameFalls() {
        val left = (1..6).filter { standsAfterTheWait(it) }
        assertEquals(emptyList(), left, "still there after the wait, where it takes so many frames to go")
    }

    @Test
    fun aSceneWithNoWorkWaitingIsDrawnOnce() {
        var renders = 0
        Settle.screen("nothing on its way", render = { renders++ }, texts = { emptyList() }, busy = { false }, ready = { true })
        assertEquals(1, renders)
    }

    @Test
    fun aSceneThatNeverRestsIsDrawnTwentyTimesMore() {
        var renders = 0
        Settle.screen("a scene that never rests", render = { renders++ }, texts = { emptyList() }, busy = { true }, ready = { true })
        assertEquals(21, renders)
    }

    private companion object {
        /** How long the window's thread keeps a change to itself, unless the wait looks for waiting work before that. */
        const val HELD_MS = 500L
    }
}
