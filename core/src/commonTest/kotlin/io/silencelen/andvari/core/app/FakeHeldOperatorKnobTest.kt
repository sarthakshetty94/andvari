package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The stand-in's card of an account held as its server's operator takes the count of vaults kept under Recently removed
 * ([io.silencelen.andvari.core.app.fake.FakeScript.heldCopiesAtForget]) as the engine does: a count set after the card was
 * read gives a new card, and a yes given to the older one removes nothing. The same holds for the forgetting after a
 * deletion whose outcome is not known.
 */
class FakeHeldOperatorKnobTest {
    private fun heldHere(): FakeAppApi = FakeScenes.at(FakeScene.VAULTS).also { it.script.handoverMadeThisAccountTheOperator() }

    private fun FakeAppApi.card(): HeldOperatorAccount =
        assertNotNull(assertIs<EntryScreen.FirstRun>(snapshot.entry, "on ${snapshot.entry}").heldAsOperator, "rig: the account is held")

    @Test fun theOperatorCardIsANewObjectWhenTheKeptCountChangesAndAnOlderYesRemovesNothing() {
        val app = heldHere()
        val first = app.card()
        assertEquals(0, first.heldCopies)
        assertNull(first.heldLine)
        app.script.heldCopiesAtForget(2)
        val second = app.card()
        assertNotSame(first, second, "a count changed after the first read is a new card")
        assertEquals(2, second.heldCopies)
        assertEquals("OPERATOR_HELD_REMOVE_HELD", second.heldLine?.key?.name)
        assertEquals(PlainResult.STALE, await { app.entry.removeHeldOperatorAccount(first) }, "a yes to the card shown before the count changed")
        assertNotNull(app.script.heldAsOperator, "nothing removed")
        app.script.heldCopiesAtForget(null)
        val third = app.card()
        assertNotSame(second, third, "a count that can no longer be told is a new card too")
        assertNull(third.heldCopies)
        assertEquals("OPERATOR_HELD_REMOVE_HELD_UNKNOWN", third.heldLine?.key?.name)
        assertEquals(PlainResult.DONE, await { app.entry.removeHeldOperatorAccount(third) })
        assertNull(app.script.heldAsOperator)
    }

    @Test fun twin_theSameCardWhileTheKeptCountHolds() {
        val app = heldHere()
        app.script.heldCopiesAtForget(3)
        val first = app.card()
        assertSame(first, app.card(), "nothing changed: the same object")
        app.script.heldCopiesAtForget(3)
        assertSame(first, app.card(), "the same count set again changes nothing")
        assertEquals(PlainResult.DONE, await { app.entry.removeHeldOperatorAccount(first) })
    }

    @Test fun forgetAfterAnUnknownDeletionRefusesAYesGivenBeforeTheKeptCountChanged() {
        val f = FakeScenes.at(FakeScene.VAULTS).also { it.script.deletionOutcomeUnknown = true }
        val first = assertNotNull(f.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        f.script.heldCopiesAtForget(1)
        val now = assertNotNull(f.forgetAfterUnknownDeletionCheck())
        assertNotSame(first, now)
        assertEquals(PlainResult.STALE, await { f.forgetAfterUnknownDeletion(first) }, "a yes to the check shown before the count changed")
        assertNotNull(f.forgetAfterUnknownDeletionCheck(), "nothing forgotten: the offer stands")
        assertEquals(PlainResult.DONE, await { f.forgetAfterUnknownDeletion(now) })
    }
}
