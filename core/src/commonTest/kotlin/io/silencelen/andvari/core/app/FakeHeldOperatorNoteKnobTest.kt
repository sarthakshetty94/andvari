package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeScript
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull

/**
 * The stand-in's card of an account held as its server's operator takes what the account's notes still have to tell
 * ([FakeScript.HeldOperator.untold]) as the engine does: the removal's question says it, a knob set after the card was
 * read gives a new card, and a yes given to the older one removes nothing.
 */
class FakeHeldOperatorNoteKnobTest {
    private fun heldHere(): FakeAppApi = FakeScenes.at(FakeScene.VAULTS).also { it.script.handoverMadeThisAccountTheOperator() }

    private fun FakeAppApi.card(): HeldOperatorAccount =
        assertNotNull(assertIs<EntryScreen.FirstRun>(snapshot.entry, "on ${snapshot.entry}").heldAsOperator, "rig: the account is held")

    /** The same account held, with [untold] as what its notes still have to tell. */
    private fun FakeAppApi.noted(untold: Set<CopyKey>) {
        val h = assertNotNull(script.heldAsOperator, "rig: the account is held")
        script.heldAsOperator = FakeScript.HeldOperator(h.email, h.serverName, h.origin, h.unsentChanges, h.keptNoCopy, h.userId, h.notStored, untold = untold)
    }

    @Test fun theKnobGivesTheQuestionTheNotesLinesOnANewCardAndAnOlderYesRemovesNothing() {
        val app = heldHere()
        val first = app.card()
        assertEquals(emptyList(), first.notedLines, "rig: nothing noted")
        app.noted(setOf(CopyKey.UNTOLD_MESSAGES, CopyKey.UNTOLD_DELETION))
        assertEquals(PlainResult.STALE, await { app.entry.removeHeldOperatorAccount(first) }, "a yes to the card shown before the note changed")
        assertNotNull(app.script.heldAsOperator, "nothing removed")
        val second = app.card()
        assertNotSame(first, second, "a changed note is a new card")
        assertEquals(
            listOf(CopyKey.UNTOLD_DELETION, CopyKey.UNTOLD_MESSAGES, CopyKey.UNTOLD_OPERATOR_HELD), second.notedLines.map { it.key },
            "in the engine's order, then the line that sends the person to the desktop app",
        )
        assertEquals(PlainResult.DONE, await { app.entry.removeHeldOperatorAccount(second) })
        assertNull(app.script.heldAsOperator)
    }
}
