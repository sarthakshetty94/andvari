package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forget this server" counts the vaults kept here under Recently removed that it deletes, as the sign-out counts its
 * own: a line right after the count of changes not sent, or alone; a line that says it cannot tell where the count is not
 * known; none at 0, where only the rest decides whether it asks. The new keys are named as text.
 */
class ForgetServerHeldLinesTest {
    private fun check(unsent: Int?, held: Int?, stopped: Boolean = false) =
        ForgetServerCheck("https://h.example", stopped, unsent, false, heldCopies = held)

    private fun keyOf(line: CopyLine?): String? = line?.key?.name

    @Test fun oneKeptVaultWithNothingUnsentAsksAndCountsIt() {
        val c = check(0, 1)
        assertTrue(c.needsConfirmation, "the kept vault goes: it asks first")
        assertNull(c.countLine, "no change waits")
        assertNull(c.restoredLine)
        assertEquals("FORGET_HELD_LOST_ONE", keyOf(c.heldLine))
        assertEquals(listOf("1"), c.heldLine?.values)
    }

    @Test fun threeKeptVaultsWithNothingUnsentAskAndAreCounted() {
        val c = check(0, 3)
        assertTrue(c.needsConfirmation)
        assertNull(c.countLine)
        assertEquals("FORGET_HELD_LOST", keyOf(c.heldLine))
        assertEquals(listOf("3"), c.heldLine?.values)
    }

    @Test fun aHeldCountThatCannotBeToldWithNothingUnsentSaysThatKeptVaultsMayGo() {
        val c = check(0, null)
        assertTrue(c.needsConfirmation, "a held count that cannot be told asks first")
        assertNull(c.countLine)
        assertEquals("FORGET_HELD_UNKNOWN", keyOf(c.heldLine))
        assertEquals(emptyList(), c.heldLine?.values)
    }

    @Test fun keptVaultsWithChangesUnsentGiveBothLines() {
        val many = check(2, 3)
        assertTrue(many.needsConfirmation)
        assertEquals(CopyKey.RESTORED_UNSENT_MANY, many.countLine?.key)
        assertEquals(listOf("2"), many.countLine?.values)
        assertEquals("FORGET_HELD_LOST", keyOf(many.heldLine))
        assertEquals(listOf("3"), many.heldLine?.values)
        val one = check(1, 1)
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, one.countLine?.key)
        assertEquals("FORGET_HELD_LOST_ONE", keyOf(one.heldLine))
        val neither = check(null, null)
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, neither.countLine?.key)
        assertEquals("FORGET_HELD_UNKNOWN", keyOf(neither.heldLine))
        val stopped = check(2, 1, stopped = true)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, stopped.restoredLine?.key)
        assertEquals("FORGET_HELD_LOST_ONE_STOPPED", keyOf(stopped.heldLine))
    }

    @Test fun noKeptVaultDrawsNoLineAndOnlyTheRestDecides() {
        assertNull(check(0, 0).heldLine)
        assertFalse(check(0, 0).needsConfirmation, "nothing kept and nothing waiting: nothing is asked")
        assertNull(check(2, 0).heldLine)
        assertTrue(check(2, 0).needsConfirmation, "changes not sent still ask")
        assertNull(check(null, 0).heldLine)
        assertTrue(check(null, 0).needsConfirmation, "a count of changes that cannot be told still asks")
        assertNull(check(0, 0, stopped = true).heldLine)
        assertTrue(check(0, 0, stopped = true).needsConfirmation, "a stop still asks")
        val unchanged = ForgetServerCheck("https://h.example", false, 0, false)
        assertEquals(0, unchanged.heldCopies, "a check made without the count counts none")
        assertNull(unchanged.heldLine)
        assertFalse(unchanged.needsConfirmation)
    }
}
