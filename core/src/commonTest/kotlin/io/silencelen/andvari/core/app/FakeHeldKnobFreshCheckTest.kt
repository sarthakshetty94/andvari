package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The stand-in hands out the same check object while what it says holds, so an app that keeps it keeps a valid one. The
 * count of vaults kept under Recently removed ([io.silencelen.andvari.core.app.fake.FakeScript.heldCopiesAtForget]) is
 * part of what it says: a count set after the first read gives a new object with the new count, never the older one.
 */
class FakeHeldKnobFreshCheckTest {
    private fun standIn() = FakeScenes.at(FakeScene.VAULTS).also { it.script.deletionOutcomeUnknown = true }

    @Test fun forgetAfterAnUnknownDeletionGivesANewCheckWhenTheKeptCountChangesBetweenReads() {
        val f = standIn()
        val first = assertNotNull(f.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        assertEquals(0, first.heldCopies)
        assertNull(first.heldLine)
        f.script.heldCopiesAtForget(2)
        val second = assertNotNull(f.forgetAfterUnknownDeletionCheck())
        assertNotSame(first, second, "a count changed after the first read is a new check")
        assertEquals(2, second.heldCopies)
        assertEquals("DELETION_UNKNOWN_FORGET_HELD", second.heldLine?.key?.name)
        f.script.heldCopiesAtForget(null)
        val third = assertNotNull(f.forgetAfterUnknownDeletionCheck())
        assertNotSame(second, third, "a count that can no longer be told is a new check too")
        assertNull(third.heldCopies)
        assertEquals("DELETION_UNKNOWN_FORGET_HELD_UNKNOWN", third.heldLine?.key?.name)
    }

    @Test fun twin_theSameCheckWhileTheKeptCountHolds() {
        val f = standIn()
        f.script.heldCopiesAtForget(3)
        val first = assertNotNull(f.forgetAfterUnknownDeletionCheck())
        assertSame(first, f.forgetAfterUnknownDeletionCheck(), "nothing changed: the same object")
        f.script.heldCopiesAtForget(3)
        assertSame(first, f.forgetAfterUnknownDeletionCheck(), "the same count set again changes nothing")
    }
}
