package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.MOVED
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.THERE
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.bed
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.deletionScreen
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.former
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.noteAt
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.pinnedThere
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.readyForDeletion
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The lines of each forgetting road's question over a note of an account whose vault is not open: the note's kind, then
 * the closing line. "Forget this server" says the kept account's note at a former address of its server; the deletion's
 * screen carries the lines in what it draws; the forgetting after a deletion whose outcome is not known never says that
 * every change has synced while they stand; the forgetting at a moved server's new address says the note of the account
 * held there. That each question asks is [ForgettingRoadsAYesBeforeTheNoteChangedTest]'s.
 */
class ForgettingRoadsSayTheNoteLinesTest {
    private val crypto = ForgettingRoadsNoteRig.crypto
    private val noted = listOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_GOES)

    @Test fun forgetThisServerSaysTheNoteAtAFormerAddress() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (_, u) = e.account()
        e.app.noteHeld(former, u)
        e.noteAt(former, u)
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance, "rig: the server's card is on show")))
        assertEquals(noted, check.notedLines.map { it.key }, "the question says the note at the former address, then its closing line")
    }

    @Test fun theDeletionsScreenCarriesTheNoteAtAFormerAddress() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).readyForDeletion()
        val (_, u) = e.account()
        e.app.noteHeld(former, u)
        e.noteAt(former, u)
        val screen = e.deletionScreen()
        assertEquals(noted, screen.notedLines.map { it.key }, "the screen says the note at the former address, then its closing line")
        assertTrue(screen.countLinesAndCaught.map { it.key }.containsAll(noted), "and the lines it draws carry them")
    }

    @Test fun theForgettingAfterAnUnknownDeletionSaysTheNoteAndNeverThatEverythingSynced() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        e.app.noteHeld(former, u)
        e.noteAt(former, u)
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(o, u, true)
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        assertEquals(0, check.unsentChanges, "rig: no change waits")
        assertEquals(noted, check.notedLines.map { it.key }, "the question says the note at the former address, then its closing line")
        assertNotEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT, check.unsentLineWith(0)?.key, "never that every change synced while the note has something to tell")
    }

    @Test fun forgetAtTheNewAddressSaysTheNoteOfTheAccountHeldThere() = runBlocking<Unit> {
        val b = bed()
        b.e.noteAt(MOVED, THERE)
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.pinnedThere()), "rig: the question at the new address stands")
        assertEquals(noted, check.notedLines.map { it.key }, "the question says the note of the account held there, then its closing line")
    }
}
