package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.EditorLockRig.bounded
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.deletionScreen
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.readyForDeletion
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Delete account is under way, and its server takes its time. No export begins meanwhile, neither a backup nor a CSV file,
 * and the export's page says why. Once the server has refused the deletion, the account is still there, and a backup is made
 * again. Over the real app interface.
 */
class NoExportBeginsWhileTheAccountIsBeingDeletedTest {
    private val crypto = ForgettingRoadsNoteRig.crypto

    /** The person opens the page of an export of [kind], gives the yes that it asks for, and asks for its file by [make]. What the page says then; null where a file was made. */
    private suspend fun Env.asksFor(kind: ExportKind, make: suspend VaultContent.() -> Any?): String? {
        val c = assertNotNull(app.content, "the bed: the vault is open")
        assertEquals(ActionResult.Ok, c.openExport(kind), "the bed: the export's page opens")
        app.answerTheAskForSetup(RestoredStopRig.STRONG)
        if (c.make() != null) return null
        return assertNotNull(c.state.exporting, "the bed: the export's page is open").error ?: "nothing"
    }

    /** Delete account, whose server answers only once the person has asked for an export by [make]: what the export's page said meanwhile. */
    private suspend fun Env.duringTheDeletion(ends: DeletionResult, kind: ExportKind = ExportKind.BACKUP, make: suspend VaultContent.() -> Any?): String? {
        val screen = deletionScreen()
        var asked = false
        var said: String? = null
        server.during[WireRoute.ACCOUNT_DELETE] = {
            said = asksFor(kind, make)
            asked = true
        }
        assertEquals(ends, app.settings.deleteAccount(screen, RestoredStopRig.EMAIL, RestoredStopRig.STRONG, null), "the bed: how the deletion ended")
        assertTrue(asked, "the bed: the export was asked for while the deletion was under way")
        return said
    }

    @Test
    fun aBackupInMemoryIsNotBegunAndThePageSaysWhy() = bounded {
        val e = RestoredStopRig.env(crypto).readyForDeletion()
        assertEquals(WHY, e.duringTheDeletion(DeletionResult.DONE) { backupFile(PHRASE, PHRASE) }, "no backup is made while the account is being deleted, and its page says why")
    }

    /** As the phone app and the desktop app make it. */
    @Test
    fun aBackupIntoFilesIsNotBegunAndThePageSaysWhy() = bounded {
        val e = RestoredStopRig.env(crypto).readyForDeletion()
        val said = e.duringTheDeletion(DeletionResult.DONE) { backupInto(PHRASE.toCharArray(), PHRASE.toCharArray(), MemoryBackupPlaces()) }
        assertEquals(WHY, said, "no backup is made while the account is being deleted, and its page says why")
    }

    @Test
    fun aCsvFileIsNotMadeAndThePageSaysWhy() = bounded {
        val e = RestoredStopRig.env(crypto).readyForDeletion()
        assertEquals(WHY, e.duringTheDeletion(DeletionResult.DONE, ExportKind.CSV) { csvFile(true, true) }, "no CSV file is made while the account is being deleted, and its page says why")
    }

    @Test
    fun onceTheServerHasRefusedTheDeletionABackupIsMadeAgain() = bounded {
        val e = RestoredStopRig.env(crypto).readyForDeletion()
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Refused(409, WireError("account_delete_blocked", "account_delete_blocked"))
        assertEquals(WHY, e.duringTheDeletion(DeletionResult.BLOCKED) { backupFile(PHRASE, PHRASE) }, "no backup is made while the account is being deleted, and its page says why")
        assertEquals(null, e.asksFor(ExportKind.BACKUP) { backupFile(PHRASE, PHRASE) }, "the account is still there, so a backup is made")
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"
        const val WHY = "Nothing was saved, because andvari is still working on deleting this account. If the account is still there afterwards, try again."
    }
}
