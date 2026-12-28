package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.deletionScreen
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.readyForDeletion
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.items.ItemCacheNames
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The lines of each forgetting road's question where the account's vault is open here, with a line of loss of that vault
 * that no notice has shown: an editor in it holds work not saved yet, which its note counts as a change not saved and no
 * notice of the open vault says. "Forget this server", the deletion's screen and the forgetting after a deletion whose
 * outcome is not known each say it, then the closing line, as they say the note of an account whose vault is not open
 * ([ForgettingRoadsSayTheNoteLinesTest]). The bed ([editorHoldsWorkNotSaved]) is ForgetLineAcrossSessionEndTest's open
 * editor in the vault ForgettingRoadsNoteRig's cases open.
 */
class ForgettingRoadsSayTheOpenVaultsNoteTest {
    private val crypto = ForgettingRoadsNoteRig.crypto
    private val noted = listOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_GOES)

    /**
     * The open-vault bed: in the vault open now, a new item's editor holds work not saved yet, and the vault's own note
     * counts it as a change not saved, with nothing else to tell.
     */
    private suspend fun Env.editorHoldsWorkNotSaved() {
        val c = assertNotNull(app.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        assertNotNull(c.state.attachmentDraft, "the bed: an editor is open")
        val (o, u) = account()
        assertEquals(
            setOf(UnsavedAtLock.UntoldKind.NOT_SAVED), app.stores.untoldNamed(ItemCacheNames.keptPrefix(crypto, o, u)),
            "the bed: the open vault's note counts the editor's work as not saved, and nothing else",
        )
    }

    @Test fun forgetThisServerSaysTheOpenVaultsWorkNotSaved() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.editorHoldsWorkNotSaved()
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance, "the bed: the server's card is on show")))
        assertEquals(noted, check.notedLines.map { it.key }, "Forget this server's question says the open vault's work not saved, then its closing line")
    }

    @Test fun theDeletionsScreenSaysTheOpenVaultsWorkNotSaved() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).readyForDeletion()
        e.editorHoldsWorkNotSaved()
        val screen = e.deletionScreen()
        assertEquals(noted, screen.notedLines.map { it.key }, "the deletion's screen says the open vault's work not saved, then its closing line")
    }

    @Test fun theForgettingAfterAnUnknownDeletionSaysTheOpenVaultsWorkNotSaved() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(o, u, true)
        e.editorHoldsWorkNotSaved()
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "the bed: the offer to forget the account stands")
        assertEquals(noted, check.notedLines.map { it.key }, "the forgetting's question says the open vault's work not saved, then its closing line")
    }
}
