package io.silencelen.andvari.core.client.items

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A pull that meets a jump of the server's change counter tells the composition the number of the server's last jump
 * ([ItemEngine.stopMarked]), which came with the answer, and not the answer's own revision: that one is higher where the
 * server took changes after the jump. Where the pull's copy was closed meanwhile, the app holds the number it is told against
 * the copy's cursor, as the policy's checks hold the number that came with the server's rules.
 */
class RestoredStopTellsTheLastJumpTest {
    @Test
    fun aPullThatMeetsAJumpTellsTheCompositionTheLastJumpNotTheRevisionItAnswered() = runBlocking<Unit> {
        val r = ItemRig()
        val cursor = r.cache.cursor()
        val lastJump = cursor + 1_000_000_000L
        // The server took three changes after its jump, so its answer's revision lies above the number of the jump.
        val answered = lastJump + 3
        val heard = ArrayList<Long>()
        r.engine.stopMarked = { heard += it }
        r.server.queue.add(r.response(answered).copy(lastJumpRev = lastJump))
        assertEquals(ItemFailure.Halted, r.engine.sync().failure(), "rig: the pull met the jump and stopped")
        assertEquals("$cursor $answered", r.cache.clientState(ItemStore.RESTORED_STOP), "rig: the pull's own mark holds the cursor and the revision the server answered")
        assertEquals(listOf(lastJump), heard, "the composition hears the number of the server's last jump, not the revision the server answered")
    }
}
