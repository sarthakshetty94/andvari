package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Over the view of the backup's page ([ExportView.lastBackup], [ExportView.errorToken]): the page says how the last
 * backup ended in the words of the list of notices, and only while it has nothing of its own to say. The line that says why
 * a backup wasn't saved carries a token while it stands; once the app reports that the line stood on the screen, nothing
 * more is told of that backup. A backup that nobody answered for is told once the next one begins on its page.
 */
class BackupPageSaysTheLastOneTest {
    private fun bounded(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(60_000) { body() } }

    /** The platform's crypto with a cheap passphrase stretch, so that a case takes no longer than it must. [onStretch] runs before each. */
    private fun quick(onStretch: () -> Unit = {}): CryptoProvider {
        val real = createCryptoProvider()
        return object : CryptoProvider by real {
            override fun argon2id(password: ByteArray, salt: ByteArray, outLen: Int, opsLimit: Long, memLimitBytes: Long): ByteArray {
                onStretch()
                return real.argon2id(password, salt, outLen, 1L, 8L * 1024 * 1024)
            }
        }
    }

    /** An open vault with one login, and a shared vault beside the personal one, so that the page has a vault to tick. */
    private fun vault(crypto: CryptoProvider = quick()): FakeVaultContent {
        val c = FakeVaultContent(crypto)
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "")
        c.addSharedVault(SHARED, "Family", VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED)
        return c
    }

    private suspend fun pageOpens(c: VaultContent) {
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "the backup's page opens")
    }

    private suspend fun onThePage(crypto: CryptoProvider = quick()): FakeVaultContent = vault(crypto).also { pageOpens(it) }

    /** A backup is made on the open page and handed over, with no answer yet. */
    private suspend fun handedOver(c: VaultContent) {
        assertNotNull(c.backupFile(PHRASE, PHRASE), "the backup's file is made and handed over")
    }

    /** A backup is made, handed over and not saved: the page says why. The token of that line. */
    private suspend fun fails(c: VaultContent): Long {
        handedOver(c)
        c.exportNotSaved(false)
        assertEquals(ExportCopy.WRITE_FAILED, page(c).error, "the page says why the backup wasn't saved")
        return assertNotNull(token(c), "the line carries a token")
    }

    // Typed on purpose: each is what an app reads of the page.
    private fun page(c: VaultContent): ExportView = assertNotNull(c.state.exporting, "an export's page is open")
    private fun lastBackup(c: VaultContent): String? = page(c).lastBackup
    private fun token(c: VaultContent): Long? = page(c).errorToken

    private fun lines(s: ContentState): List<String> = s.vaultNotices.map { it.text }

    /** The lines of the list of notices, in order. */
    private fun said(c: VaultContent): List<String> = lines(c.state)

    // ---- the line of the last backup ----

    @Test
    fun thePageSaysTheLastBackupsLine_inTheWordsOfTheList() = bounded {
        for ((handedOver, line) in listOf(false to NOT, true to UNKNOWN)) {
            val c = vault()
            c.raiseBackupNotSaved(handedOver)
            pageOpens(c)
            assertEquals(listOf(line), said(c), "handed over $handedOver: the list says it")
            assertEquals(line, lastBackup(c), "handed over $handedOver: the page says the same")
            assertNull(token(c), "handed over $handedOver: it is no failure of this page")
            c.dismissVaultNotice(c.state.vaultNotices.single().id)
            assertNull(lastBackup(c), "handed over $handedOver: closed in the list, it goes from the page too")
        }
    }

    @Test
    fun nothingIsKnownOfAnEarlierBackup_thePageSaysNothingOfOne() = bounded {
        val c = onThePage()
        assertNull(lastBackup(c), "no backup went untold")
        assertNull(token(c), "nothing failed")
    }

    @Test
    fun untilTheNewBackupsAnswerComes_thePageLeavesTheLineOut_andTheListKeepsIt() = bounded {
        val c = vault()
        c.raiseBackupNotSaved(handedOver = true)
        pageOpens(c)
        assertEquals(UNKNOWN, lastBackup(c), "the page says the last backup's line")
        val made = ArrayList<Pair<String?, List<String>>>()
        val watch = c.observe { s -> s.exporting?.takeIf { it.busy }?.let { made.add(Pair(it.lastBackup, lines(s))) } }
        try {
            handedOver(c)
        } finally {
            watch.close()
        }
        assertTrue(made.isNotEmpty(), "the page showed that a backup is being made")
        assertTrue(made.all { it.first == null }, "the page leaves the line out while a backup is made: $made")
        assertTrue(made.all { it.second == listOf(UNKNOWN) }, "the list keeps it meanwhile: $made")
        assertNull(lastBackup(c), "the page leaves it out too while the app writes the file it was handed")
        assertEquals(listOf(UNKNOWN), said(c), "the list keeps it meanwhile")
        c.exportSaved(FILE, FOLDER)
        assertEquals(emptyList(), said(c), "the new one was saved: the line is gone")
    }

    @Test
    fun besideAnErrorOfThePage_theLineIsLeftOut_andComesBackOnceTheErrorGoes() = bounded {
        val c = vault()
        c.raiseBackupNotSaved(handedOver = true)
        pageOpens(c)

        assertNull(c.backupFile(PHRASE, "$PHRASE not"), "two different passphrases: nothing is made")
        assertEquals(ExportCopy.PASSPHRASES_DIFFER, page(c).error, "the page says that the two differ")
        assertNull(lastBackup(c), "beside it the line is left out")
        assertEquals(listOf(UNKNOWN), said(c), "the list keeps it")
        c.setExportVault(SHARED, false)
        assertNull(page(c).error, "a tick changed: the page's own line goes")
        assertEquals(UNKNOWN, lastBackup(c), "the last backup's line is back")

        fails(c)
        assertNull(lastBackup(c), "beside the line that says why a backup wasn't saved it is left out")
        assertEquals(listOf(UNKNOWN), said(c), "the list keeps it")
        c.setExportVault(SHARED, true)
        assertEquals(UNKNOWN, lastBackup(c), "the last backup's line is back")
    }

    @Test
    fun besideThatABackupWasSaved_theLineIsLeftOut() = bounded {
        val c = onThePage()
        handedOver(c)
        c.exportSaved(FILE, FOLDER)
        assertNotNull(page(c).done, "the page says that the backup was saved")
        c.raiseBackupNotSaved()
        assertEquals(listOf(NOT), said(c), "the list says a line")
        assertNotNull(page(c).done, "the page still says that the backup was saved")
        assertNull(lastBackup(c), "beside it the line is left out")
    }

    @Test
    fun aCsvPage_saysNothingOfTheLastBackup_andItsOwnFailureCarriesNoToken() = bounded {
        val c = vault()
        c.raiseBackupNotSaved()
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.CSV), "the CSV page opens")
        assertNull(lastBackup(c), "a CSV page says nothing of a backup")
        assertEquals(listOf(NOT), said(c), "the list says it")
        c.exportNotSaved(false)
        assertEquals(ExportCopy.WRITE_FAILED, page(c).error, "the CSV page says why its file wasn't saved")
        assertNull(token(c), "that line is of no backup, so it carries no token")
        c.close()
        assertEquals(listOf(NOT), said(c.reopened()), "the next opening says the backup's line alone")
    }

    // ---- the line that says why a backup wasn't saved ----

    @Test
    fun theLineThatSaysWhyCarriesAToken_onlyWhileItStands() = bounded {
        val c = onThePage()
        fails(c)
        c.setExportVault(SHARED, false)
        assertNull(page(c).error, "a tick changed: the line goes")
        assertNull(token(c), "and its token")
        assertNull(c.backupFile(PHRASE, "$PHRASE not"), "two different passphrases: nothing is made")
        assertEquals(ExportCopy.PASSPHRASES_DIFFER, page(c).error, "the page says that the two differ")
        assertNull(token(c), "a refusal carries no token")
        c.close()
        assertEquals(listOf(NOT), said(c.reopened()), "no report came that the line stood on the screen, so the next opening says it")
    }

    /** The writer's own failure, with no answer from the app, is said and told like any other. */
    @Test
    fun aBackupThatCouldNotBeMade_carriesATokenToo() = bounded {
        for (reported in listOf(true, false)) {
            val c = onThePage(quick(onStretch = { throw IllegalStateException("the passphrase could not be stretched") }))
            assertNull(c.backupFile(PHRASE, PHRASE), "nothing is handed over")
            assertEquals(ContentCopy.SOMETHING_WENT_WRONG, page(c).error, "the page says that it went wrong")
            val given = assertNotNull(token(c), "the line carries a token")
            if (reported) c.noticeShown(given)
            c.close()
            val next: List<String> = if (reported) emptyList() else listOf(NOT)
            assertEquals(next, said(c.reopened()), "reported as shown $reported: what the next opening says")
        }
    }

    /** The person left the picker before any backup was begun: the page says that nothing was saved, and no backup is told. */
    @Test
    fun noPlaceWasPickedAndNoBackupBegun_theLineCarriesNoToken_andNothingIsTold() = bounded {
        val c = onThePage()
        c.exportNotSaved(false)
        assertEquals(ExportCopy.WRITE_FAILED, page(c).error, "the page says that nothing was saved")
        assertNull(token(c), "no backup was begun, so the line carries no token")
        c.close()
        assertEquals(emptyList(), said(c.reopened()), "no backup was begun, so the next opening says nothing")
    }

    @Test
    fun reportedAsShown_theNextOpeningSaysNothing_andThePageKeepsItsLine() = bounded {
        val c = onThePage()
        c.noticeShown(fails(c))
        // Any change of the page draws it anew.
        c.setExportAttachments(true)
        assertEquals(ExportCopy.WRITE_FAILED, page(c).error, "the page still says why")
        assertNull(token(c), "it was reported, so the line carries no token anymore")
        assertEquals(emptyList(), said(c), "the person was told, so the list says nothing")
        c.close()
        assertEquals(emptyList(), said(c.reopened()), "the person was told, so the next opening says nothing")
    }

    @Test
    fun aWrongToken_changesNothing() = bounded {
        val c = onThePage()
        val right = fails(c)
        for (wrong in listOf(0L, right - 1, right + 1)) c.noticeShown(wrong)
        c.setExportAttachments(true)
        assertEquals(right, token(c), "the line still carries its token")
        c.close()
        assertEquals(listOf(NOT), said(c.reopened()), "its own token was never reported, so the next opening says it")
    }

    /** A second backup on the same page fails too: the first one's token is no longer the page's. */
    @Test
    fun theTokenOfAnEarlierFailure_doesNotCountForALaterOne() = bounded {
        val c = onThePage()
        val first = fails(c)
        val second = fails(c)
        assertNotEquals(first, second, "each failure has its own token")
        c.noticeShown(first)
        c.close()
        assertEquals(listOf(NOT), said(c.reopened()), "the later line was never reported, so the next opening says it")
    }

    /** The report is about this page's backup alone: the line of an earlier one, of which nobody can tell, stands. */
    @Test
    fun anOlderLineInTheList_staysThroughTheReport() = bounded {
        val c = vault()
        c.raiseBackupNotSaved(handedOver = true)
        pageOpens(c)
        val token = fails(c)
        assertEquals(listOf(UNKNOWN), said(c), "the list says the older line alone")
        c.noticeShown(token)
        c.setExportAttachments(true)
        assertEquals(listOf(UNKNOWN), said(c), "the older line stays")
        c.close()
        assertEquals(listOf(UNKNOWN), said(c.reopened()), "it stays through a lock too")
    }

    /** The page said why, and the person makes the backup again there: the failure is not told, whatever comes of the new one. */
    @Test
    fun aNewBackupAfterASaidFailure_clearsThatFailure() = bounded {
        val c = onThePage()
        fails(c)
        handedOver(c)
        assertNull(page(c).error, "the line of the failure is gone")
        assertNull(token(c), "and its token")
        assertEquals(emptyList(), said(c), "the person read why and began again, so the failure is not told")
        c.exportSaved(FILE, FOLDER)
        c.close()
        assertEquals(emptyList(), said(c.reopened()), "the new one was saved, so the next opening says nothing")
    }

    // ---- a backup nobody answered for ----

    /** A new backup begins on the same page over one nobody answered for: the earlier one is told, until the new one is saved. */
    @Test
    fun aNewBackupOverOneNobodyAnsweredFor_theEarlierIsTold_untilTheNewOneIsSaved() = bounded {
        val c = onThePage()
        handedOver(c)
        handedOver(c)
        assertEquals(listOf(UNKNOWN), said(c), "the earlier one went with no answer, so it is told")
        c.exportSaved(FILE, FOLDER)
        assertNotNull(page(c).done, "the page says that the new one was saved")
        assertEquals(emptyList(), said(c), "the last backup was saved, so nothing is told of the earlier one")
    }

    private companion object {
        const val NOT = "Your last backup wasn't saved. Make it again."
        const val UNKNOWN = "andvari can't tell whether your last backup was saved. If there's a file, it may not be complete, so make the backup again."
        const val PHRASE = "correct horse battery staple"
        const val SHARED = "00000000-0000-4000-8000-0000000000bb"
        const val FILE = "andvari-backup.andvari"
        const val FOLDER = "Documents"
    }
}
