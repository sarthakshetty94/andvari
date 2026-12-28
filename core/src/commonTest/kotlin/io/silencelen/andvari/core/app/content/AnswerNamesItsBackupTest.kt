package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.client.BackupPlaces
import io.silencelen.andvari.core.client.BackupScratch
import io.silencelen.andvari.core.client.BackupSource
import io.silencelen.andvari.core.client.MadeBackup
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Over the two calls that name the backup they answer for ([VaultContent.backupSaved], [VaultContent.backupNotSaved]). The
 * app hands back what it was given with that backup: the file of [VaultContent.backupInto], or the name beside the bytes of
 * [VaultContent.backupFile]. The answer counts for that backup and no other, whenever it comes: on its open page, once the
 * page went, after a lock, and while a later backup is being made. It counts once.
 */
class AnswerNamesItsBackupTest {
    /** A file of a backup, held in memory. */
    private class Scratch : BackupScratch {
        private val runs = ArrayList<ByteArray>()

        override fun write(bytes: ByteArray) {
            runs.add(bytes.copyOf())
        }

        override fun source(): BackupSource {
            val all = ByteArray(runs.sumOf { it.size })
            var at = 0
            for (run in runs) {
                run.copyInto(all, at)
                at += run.size
            }
            return BackupSource.of(all)
        }

        override fun delete() {
            runs.clear()
        }
    }

    private object Places : BackupPlaces {
        override fun parts(): BackupScratch = Scratch()
        override fun container(): BackupScratch = Scratch()
    }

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

    private suspend fun pageOpens(c: VaultContent) {
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "the backup's page opens")
    }

    /** An open vault with one login, on the backup's page. */
    private suspend fun onThePage(crypto: CryptoProvider = quick()): FakeVaultContent {
        val c = FakeVaultContent(crypto)
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "")
        pageOpens(c)
        return c
    }

    /** A backup is made on the open page and handed over, [streamed] into a file or in memory. What names it. */
    private suspend fun handedOver(c: VaultContent, streamed: Boolean = false): MadeBackup =
        if (streamed) assertNotNull(c.backupInto(PHRASE.toCharArray(), PHRASE.toCharArray(), Places), "the backup is made and handed over")
        else assertNotNull(assertNotNull(c.backupFile(PHRASE, PHRASE), "the backup is made and handed over").backup, "it has a name")

    // Typed on purpose: each is what an app reads.
    private fun page(c: VaultContent): ExportView = assertNotNull(c.state.exporting, "an export's page is open")

    /** The lines of the list of notices, in order. */
    private fun said(c: VaultContent): List<String> = c.state.vaultNotices.map { it.text }

    // ---- what names a backup ----

    @Test
    fun everyBackupHasANameOfItsOwn_andACsvFileHasNone() = bounded {
        val c = onThePage()
        val first = handedOver(c)
        assertNotSame(first, handedOver(c), "a second backup has another name")
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.CSV), "the CSV page opens")
        val csv = assertNotNull(c.csvFile(acknowledged = false, plaintextAcknowledged = true), "the CSV file is made")
        assertNull(csv.backup, "a CSV file is no backup")
    }

    // ---- on its open page ----

    /** On the page that made it, the answer says what the calls without a name say there. */
    @Test
    fun onItsPage_thePageSaysTheSameAsWithTheCallsWithoutAName() = bounded {
        for (streamed in listOf(false, true)) {
            val saved = onThePage()
            val byPage = onThePage()
            saved.backupSaved(handedOver(saved, streamed), FILE, FOLDER)
            handedOver(byPage, streamed)
            byPage.exportSaved(FILE, FOLDER)
            assertNotNull(page(saved).done, "streamed $streamed: the page says that the backup was saved")
            assertEquals(page(byPage).done, page(saved).done, "streamed $streamed: in the same words")
            saved.close()
            assertEquals(emptyList(), said(saved.reopened()), "streamed $streamed: the next opening says nothing")

            for ((written, why) in listOf(false to ExportCopy.WRITE_FAILED, true to ExportCopy.READ_BACK_FAILED)) {
                val c = onThePage()
                c.backupNotSaved(handedOver(c, streamed), written)
                assertEquals(why, page(c).error, "streamed $streamed, written $written: the page says why")
                assertNotNull(page(c).errorToken, "streamed $streamed, written $written: the line carries a token")
                assertEquals(emptyList(), said(c), "streamed $streamed, written $written: the list says nothing beside it")
                c.close()
                assertEquals(listOf(NOT), said(c.reopened()), "streamed $streamed, written $written: nobody reported the line, so the next opening says it")
            }
        }
    }

    // ---- once its page went ----

    /** How the page of a backup goes. */
    private enum class PageGoes { IT_IS_CLOSED, A_CSV_PAGE_OPENS, IT_OPENS_ANEW }

    private suspend fun goes(c: VaultContent, how: PageGoes) {
        when (how) {
            PageGoes.IT_IS_CLOSED -> c.closeExport()
            PageGoes.A_CSV_PAGE_OPENS -> assertEquals(ActionResult.Ok, c.openExport(ExportKind.CSV), "the CSV page opens")
            PageGoes.IT_OPENS_ANEW -> pageOpens(c)
        }
    }

    /** The page on show, if there is one, says nothing of a backup that it didn't make. */
    private fun assertNoPageSaysIt(c: VaultContent, how: PageGoes) {
        if (how == PageGoes.IT_IS_CLOSED) {
            assertNull(c.state.exporting, "$how: no page opens for it")
        } else {
            assertNull(page(c).done, "$how: the page on show says nothing of it")
            assertNull(page(c).error, "$how: the page on show says nothing of it")
        }
    }

    @Test
    fun itsPageWent_andSavedComesLate_theLineGoes() = bounded {
        for (how in PageGoes.entries) {
            val c = onThePage()
            val backup = handedOver(c)
            assertEquals(emptyList(), said(c), "$how: its answer may still come, so nothing is said")
            goes(c, how)
            assertEquals(listOf(UNKNOWN), said(c), "$how: the open vault says that it can't tell")
            if (how == PageGoes.IT_OPENS_ANEW) assertEquals(UNKNOWN, page(c).lastBackup, "$how: and so does the new page")
            c.backupSaved(backup, FILE, FOLDER)
            assertEquals(emptyList(), said(c), "$how: it was saved, so the line goes")
            assertNoPageSaysIt(c, how)
            if (how == PageGoes.IT_OPENS_ANEW) assertNull(page(c).lastBackup, "$how: the line goes from the new page, too")
            c.close()
            assertEquals(emptyList(), said(c.reopened()), "$how: nor does the next opening say it")
        }
    }

    @Test
    fun itsPageWent_andNotSavedComesLate_theLineSaysSo() = bounded {
        for (how in PageGoes.entries) {
            val c = onThePage()
            val backup = handedOver(c)
            goes(c, how)
            c.backupNotSaved(backup, written = false)
            assertEquals(listOf(NOT), said(c), "$how: the open vault says that the last backup wasn't saved")
            assertNoPageSaysIt(c, how)
            if (how == PageGoes.IT_OPENS_ANEW) assertEquals(NOT, page(c).lastBackup, "$how: and so does the new page")
            c.close()
            assertEquals(listOf(NOT), said(c.reopened()), "$how: the next opening says the same")
        }
    }

    // ---- after a lock ----

    /** The answer comes after the next opening: the open vault says the other line at once, with nothing else done. */
    @Test
    fun notSavedComesAfterTheNextOpening_theOpenVaultSaysItAtOnce() = bounded {
        val c = onThePage()
        val backup = handedOver(c)
        c.close()
        val next = c.reopened()
        val seen = ArrayList<List<String>>()
        val watch = next.observe { s -> seen.add(s.vaultNotices.map { it.text }) }
        try {
            c.backupNotSaved(backup, written = false)
        } finally {
            watch.close()
        }
        assertEquals(listOf(listOf(UNKNOWN), listOf(NOT)), seen, "the open vault says it can't tell, and as the answer comes that the backup wasn't saved")
        assertEquals(listOf(NOT), said(next), "one line stands, the later one")
    }

    /** As above with the answer "saved": the line goes by itself, and no later opening says it. */
    @Test
    fun savedComesAfterTheNextOpening_theLineGoesByItself() = bounded {
        val c = onThePage()
        val backup = handedOver(c)
        c.close()
        val next = c.reopened()
        val seen = ArrayList<List<String>>()
        val watch = next.observe { s -> seen.add(s.vaultNotices.map { it.text }) }
        try {
            c.backupSaved(backup, FILE, FOLDER)
        } finally {
            watch.close()
        }
        assertEquals(listOf<List<String>>(listOf(UNKNOWN), emptyList()), seen, "the open vault says it can't tell, and as the answer comes the line goes by itself")
        next.close()
        assertEquals(emptyList(), said(next.reopened()), "the backup was saved, so no later opening says a line of it")
    }

    @Test
    fun theAnswerComesBetweenTheLockAndTheNextOpening_itCounts() = bounded {
        for (streamed in listOf(false, true)) {
            val saved = onThePage()
            val first = handedOver(saved, streamed)
            saved.close()
            saved.backupSaved(first, FILE, FOLDER)
            assertEquals(emptyList(), said(saved.reopened()), "streamed $streamed: it was saved, so the next opening says nothing")

            val not = onThePage()
            val second = handedOver(not, streamed)
            not.close()
            not.backupNotSaved(second, written = true)
            assertEquals(listOf(NOT), said(not.reopened()), "streamed $streamed: the next opening says that it wasn't saved")
        }
    }

    // ---- beside another backup ----

    /** A later backup is being made on the same page as the answer for the earlier one comes. */
    @Test
    fun aLaterBackupIsBeingMade_theAnswerCountsForTheEarlierOne() = bounded {
        for (saved in listOf(true, false)) {
            var during: () -> Unit = {}
            val c = onThePage(quick(onStretch = { during() }))
            val earlier = handedOver(c)
            var answers = 0
            during = { if (++answers == 1) if (saved) c.backupSaved(earlier, FILE, FOLDER) else c.backupNotSaved(earlier, written = false) }
            handedOver(c)
            assertTrue(answers > 0, "saved $saved: the answer came while the later one was made")
            assertEquals(if (saved) emptyList() else listOf(NOT), said(c), "saved $saved: what the list says of the earlier one")
            assertNull(page(c).done, "saved $saved: the page says nothing of how the later one ended")
            assertNull(page(c).error, "saved $saved: the page says nothing of how the later one ended")
            c.close()
            assertEquals(listOf(UNKNOWN), said(c.reopened()), "saved $saved: no answer came for the later one, so the next opening says that it can't tell")
        }
    }

    @Test
    fun twoBackupsAreOut_eachAnswerCountsForItsOwn() = bounded {
        val c = onThePage()
        val earlier = handedOver(c)
        val later = handedOver(c)
        assertEquals(listOf(UNKNOWN), said(c), "the earlier one went with no answer, so it is told")
        c.backupNotSaved(earlier, written = false)
        assertEquals(listOf(NOT), said(c), "the earlier one wasn't saved")
        assertNull(page(c).error, "the page says nothing of it: it waits for the later one's answer")
        c.backupSaved(later, FILE, FOLDER)
        assertNotNull(page(c).done, "the page says that the later one was saved")
        assertEquals(emptyList(), said(c), "the last backup was saved, so nothing is told of the earlier one")
    }

    /** The later one fails on the open page, and then the earlier one turns out to be saved. */
    @Test
    fun theLaterOneFails_andTheEarlierOneWasSaved_theLaterOneIsStillTold() = bounded {
        val c = onThePage()
        val earlier = handedOver(c)
        val later = handedOver(c)
        c.backupNotSaved(later, written = false)
        assertEquals(ExportCopy.WRITE_FAILED, page(c).error, "the page says why the later one wasn't saved")
        assertEquals(listOf(UNKNOWN), said(c), "the list still says that it can't tell of the earlier one")
        c.backupSaved(earlier, FILE, FOLDER)
        assertEquals(emptyList(), said(c), "the earlier one was saved, so its line goes")
        assertEquals(ExportCopy.WRITE_FAILED, page(c).error, "the page still says why the later one wasn't")
        c.close()
        assertEquals(listOf(NOT), said(c.reopened()), "the next opening says that the last backup wasn't saved")
    }

    @Test
    fun theLaterOneWasSaved_anAnswerForTheEarlierOneSaysNothingMore() = bounded {
        val c = onThePage()
        val earlier = handedOver(c)
        val later = handedOver(c)
        c.backupSaved(later, FILE, FOLDER)
        c.backupNotSaved(earlier, written = false)
        assertEquals(emptyList(), said(c), "the last backup was saved, so nothing is told of the earlier one")
        assertNotNull(page(c).done, "the page still says that the later one was saved")
        assertNull(page(c).error, "and no failure")
        c.close()
        assertEquals(emptyList(), said(c.reopened()), "nor does the next opening say anything")
    }

    // ---- once, and for its own content ----

    @Test
    fun theFirstAnswerCounts_andASecondOneChangesNothing() = bounded {
        val c = onThePage()
        val saved = handedOver(c)
        c.backupSaved(saved, FILE, FOLDER)
        val done = page(c).done
        c.backupNotSaved(saved, written = false)
        assertEquals(done, page(c).done, "the page still says that it was saved")
        assertNull(page(c).error, "and no failure")

        val not = handedOver(c)
        c.backupNotSaved(not, written = false)
        c.backupSaved(not, FILE, FOLDER)
        assertEquals(ExportCopy.WRITE_FAILED, page(c).error, "the page still says why it wasn't saved")
        assertNull(page(c).done, "and not that it was")
    }

    /** The call without a name is about what the page shows. The backup's own answer can still correct it. */
    @Test
    fun thePageWasToldNotSaved_andItsOwnAnswerSaysSaved_thePageAndTheNoteFollowThat() = bounded {
        val c = onThePage()
        val backup = handedOver(c)
        c.exportNotSaved(false)
        assertEquals(ExportCopy.WRITE_FAILED, page(c).error, "the page says that nothing was saved")
        c.backupSaved(backup, FILE, FOLDER)
        assertNull(page(c).error, "its own answer corrects that")
        assertNotNull(page(c).done, "the page says that it was saved")
        c.close()
        assertEquals(emptyList(), said(c.reopened()), "so the next opening says nothing")
    }

    @Test
    fun aBackupOfAnotherVaultsPage_changesNothingHere() = bounded {
        val here = onThePage()
        handedOver(here)
        val there = onThePage()
        val theirs = handedOver(there)
        here.backupSaved(theirs, FILE, FOLDER)
        assertNull(page(here).done, "the page here says nothing of it")
        here.backupNotSaved(theirs, written = false)
        assertNull(page(here).error, "the page here says nothing of it")
        there.backupSaved(theirs, FILE, FOLDER)
        assertNotNull(page(there).done, "its own page takes the answer")
        here.close()
        assertEquals(listOf(UNKNOWN), said(here.reopened()), "no answer came for the one made here")
    }

    private companion object {
        const val NOT = "Your last backup wasn't saved. Make it again."
        const val UNKNOWN = "andvari can't tell whether your last backup was saved. If there's a file, it may not be complete, so make the backup again."
        const val PHRASE = "correct horse battery staple"
        const val FILE = "andvari-backup.andvari"
        const val FOLDER = "Documents"
    }
}
