package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.client.BackupPlaces
import io.silencelen.andvari.core.client.BackupScratch
import io.silencelen.andvari.core.client.BackupSource
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.ok
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How the last backup ended is told where nobody was told yet: a lock, a page that went or the app's end came first. The
 * vault then says in its list of notices, first and as a warning, that the backup wasn't saved, or that nobody can tell
 * where the file was handed over and no answer came. The line stands through every lock until the person closes it, a later
 * backup is saved, or the answer comes after all. Where the person knows how the backup ended, or stopped it, or no backup
 * was begun, nothing is said.
 *
 * Over the pretend server ([FakeVaultContent]): its close is the lock's, and [FakeVaultContent.reopened] is what the next
 * unlock opens. Where the app itself ends, over the real engine and what the device keeps ([Disk]).
 */
class BackupNotSavedIsToldTest {
    /** A file of a backup, held in memory. [onWrite] runs before each write. */
    private class Scratch(private val onWrite: () -> Unit = {}) : BackupScratch {
        private val runs = ArrayList<ByteArray>()
        var gone = false

        override fun write(bytes: ByteArray) {
            onWrite()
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
            gone = true
        }
    }

    /** The places of a test, in memory: [inContainer] runs as the backup's file is asked for, [inFirstWrite] at its first write. */
    private class Places(private val inContainer: () -> Unit = {}, private val inFirstWrite: () -> Unit = {}) : BackupPlaces {
        val made = ArrayList<Scratch>()
        private var writes = 0

        override fun parts(): BackupScratch = Scratch().also { made.add(it) }

        override fun container(): BackupScratch {
            inContainer()
            return Scratch(onWrite = { if (++writes == 1) inFirstWrite() }).also { made.add(it) }
        }
    }

    /** What the device keeps of the app's records: the next start of the app finds them. */
    private class Disk : KeptStorage {
        private val records = HashMap<String, InMemoryFillSnapshots>()
        private val files = HashMap<String, InMemoryBlobs>()

        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }

        override fun blobs(name: String): BlobStore = files.getOrPut(name) { InMemoryBlobs() }

        /** A copy of it as it lies now: what the next start finds where the app ends at this moment. */
        fun asItLies(): Disk {
            val copy = Disk()
            for ((name, store) in records) store.read()?.let { copy.record(name).write(it.copyOf()) }
            for ((name, store) in files) for (id in store.ids()) store.get(id)?.let { copy.blobs(name).put(id, it) }
            return copy
        }
    }

    private class TestHost(private val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = ORIGIN
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = KdfParams(ops = 1, memBytes = 8 * 1024 * 1024)
        override fun offlineCacheAllowed(): Boolean = true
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

    /** An open vault with one login, on the backup's page. */
    private suspend fun onThePage(crypto: CryptoProvider = quick()): FakeVaultContent {
        val c = FakeVaultContent(crypto)
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "")
        pageOpens(c)
        return c
    }

    private suspend fun pageOpens(c: VaultContent) {
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "the bed: the backup's page opens")
    }

    private suspend fun VaultContent.makes(places: Places = Places()): BackupScratch? = backupInto(PHRASE.toCharArray(), PHRASE.toCharArray(), places)

    /** A backup is made on the open page and handed over, with no answer yet. */
    private suspend fun handedOver(c: VaultContent) {
        assertNotNull(c.makes(), "the bed: the backup's file is made and handed over")
    }

    /** The lines of the list of notices, in order. */
    private fun said(c: VaultContent): List<String> = c.state.vaultNotices.map { it.text }

    // ---- what is said ----

    /** A lock while the backup is made, at the moment [places] names: the line is the first of the list, and a warning. */
    private suspend fun aLockWhileItIsMade(places: (FakeVaultContent) -> Places) {
        val c = onThePage()
        c.raiseNotice(OTHER_VAULT, "Family", ItemNotice.WITHHELD, 0)
        val other = c.state.vaultNotices.single().text
        val held = places(c)
        assertNull(c.makes(held), "the bed: nothing is handed over")
        assertTrue(held.made.isNotEmpty() && held.made.all { it.gone }, "the bed: every file it made is gone")

        val list = c.reopened().state.vaultNotices
        assertTrue(list.any { it.text == other }, "the bed: the next opening still says the other notice")
        assertEquals(listOf(NOT, other), list.map { it.text }, "the next opening says first in its list that the last backup wasn't saved")
        assertTrue(list.first().warning, "it says so as a warning")
    }

    @Test
    fun aLockAsTheBackupsFileIsAskedFor_theNextOpeningSaysItWasNotSaved() = bounded {
        aLockWhileItIsMade { c -> Places(inContainer = { c.close() }) }
    }

    @Test
    fun aLockAtTheFirstWrite_theNextOpeningSaysItWasNotSaved() = bounded {
        aLockWhileItIsMade { c -> Places(inFirstWrite = { c.close() }) }
    }

    @Test
    fun aLockAfterTheFileWasHandedOver_theNextOpeningSaysNobodyCanTell() = bounded {
        val c = onThePage()
        handedOver(c)
        c.close()
        assertEquals(listOf(UNKNOWN), said(c.reopened()), "the next opening says that it can't tell whether the last backup was saved")
    }

    /** What makes the backup is cancelled and its page stays open, as where the page is drawn anew: the open vault says it at once. */
    @Test
    fun theMakingIsCancelledWhileThePageStaysOpen_itIsSaidAtOnce() = bounded {
        val c = onThePage()
        var making: Job? = null
        var made: BackupScratch? = null
        val places = Places(inContainer = { making?.cancel() })
        val job = launch { made = c.makes(places) }
        making = job
        job.join()
        assertTrue(job.isCancelled, "the bed: the making is cancelled")
        assertNull(made, "the bed: nothing is handed over")
        assertNotNull(c.state.exporting, "the bed: the page stays open")
        assertEquals(listOf(NOT), said(c), "the open vault says at once that the last backup wasn't saved")
    }

    /** The page said why, but nobody closed it and no report came that the line stood on the screen: the next opening says it. */
    @Test
    fun thePageSaidWhyAndNobodyClosedIt_thenALock_theNextOpeningSaysItWasNotSaved() = bounded {
        val c = onThePage()
        handedOver(c)
        c.exportNotSaved(true)
        assertEquals(ExportCopy.READ_BACK_FAILED, c.state.exporting?.error, "the bed: the page says why")
        c.close()
        assertEquals(listOf(NOT), said(c.reopened()), "the next opening says that the last backup wasn't saved")
    }

    /** As above, where the backup could not be made at all. */
    @Test
    fun theBackupCouldNotBeMadeAndNobodyClosedThePage_thenALock_theNextOpeningSaysItWasNotSaved() = bounded {
        val c = onThePage()
        assertNull(c.makes(Places(inContainer = { throw IllegalStateException("no room for the file") })), "the bed: nothing is handed over")
        assertEquals(ContentCopy.SOMETHING_WENT_WRONG, c.state.exporting?.error, "the bed: the page says that it went wrong")
        c.close()
        assertEquals(listOf(NOT), said(c.reopened()), "the next opening says that the last backup wasn't saved")
    }

    @Test
    fun theLineStandsThroughEveryLock_untilThePersonClosesIt() = bounded {
        val c = onThePage()
        assertNull(c.makes(Places(inContainer = { c.close() })), "the bed: nothing is handed over")
        val first = c.reopened()
        assertEquals(listOf(NOT), said(first), "the next opening says that the last backup wasn't saved")
        first.close()
        val second = first.reopened()
        assertEquals(listOf(NOT), said(second), "nobody closed the line, so the opening after it says it again")
        second.dismissVaultNotice(second.state.vaultNotices.single().id)
        assertEquals(emptyList(), said(second), "the person closed the line, so it is gone")
        second.close()
        assertEquals(emptyList(), said(second.reopened()), "the person closed the line, so no later opening says it")
    }

    /** The writer that makes the whole file in memory: a lock while it works. */
    @Test
    fun theFileMadeInMemory_aLockWhileItIsMade_theNextOpeningSaysItWasNotSaved() = bounded {
        var stretches = 0
        var lock: () -> Unit = {}
        val c = onThePage(quick(onStretch = { if (++stretches == 1) lock() }))
        lock = { c.close() }
        assertNull(c.backupFile(PHRASE, PHRASE), "the bed: nothing is handed over")
        assertTrue(stretches > 0, "the bed: the lock came while the file was made")
        assertEquals(listOf(NOT), said(c.reopened()), "the next opening says that the last backup wasn't saved")
    }

    /** The same writer: a lock after its file was handed over. */
    @Test
    fun theFileMadeInMemory_aLockAfterItWasHandedOver_theNextOpeningSaysNobodyCanTell() = bounded {
        val c = onThePage()
        assertNotNull(c.backupFile(PHRASE, PHRASE), "the bed: the backup's file is made and handed over")
        c.close()
        assertEquals(listOf(UNKNOWN), said(c.reopened()), "the next opening says that it can't tell whether the last backup was saved")
    }

    /**
     * A later backup fails on its open page, and the person closes that page: they know of that one. The line of the earlier
     * one, of which nobody can tell, stands as it was.
     */
    @Test
    fun aLaterBackupFailsOnItsPageAndIsClosedThere_theEarlierLineStands() = bounded {
        val c = onThePage()
        handedOver(c)
        c.close()
        val next = c.reopened()
        pageOpens(next)
        handedOver(next)
        next.exportNotSaved(false)
        assertEquals(ExportCopy.WRITE_FAILED, next.state.exporting?.error, "the bed: the page says why the later one failed")
        next.closeExport()
        assertNull(next.state.exporting, "the bed: the person closed the page")
        assertEquals(listOf(UNKNOWN), said(next), "the line of the earlier backup stands as it was")
        next.close()
        assertEquals(listOf(UNKNOWN), said(next.reopened()), "it stands through a lock too")
    }

    // ---- where nothing is said ----

    @Test
    fun savedBeforeTheLock_nothingIsSaid() = bounded {
        val c = onThePage()
        handedOver(c)
        c.exportSaved(FILE, FOLDER)
        assertNotNull(c.state.exporting?.done, "the page says that the backup was saved")
        assertEquals(emptyList(), said(c), "the backup was saved, so the list says nothing")
        c.close()
        assertEquals(emptyList(), said(c.reopened()), "the backup was saved, so the next opening says nothing")
    }

    @Test
    fun thePersonClosesThePageAfterItSaidWhy_nothingIsSaid() = bounded {
        val c = onThePage()
        handedOver(c)
        c.exportNotSaved(true)
        assertEquals(ExportCopy.READ_BACK_FAILED, c.state.exporting?.error, "the page says why")
        c.closeExport()
        assertEquals(emptyList(), said(c), "the person read the page and closed it, so the list says nothing")
        c.close()
        assertEquals(emptyList(), said(c.reopened()), "the person read the page and closed it, so the next opening says nothing")
    }

    @Test
    fun thePersonClosesThePageWhileTheBackupIsMade_nothingIsSaid() = bounded {
        val c = onThePage()
        val places = Places(inContainer = { c.closeExport() })
        assertNull(c.makes(places), "nothing is handed over")
        assertTrue(places.made.isNotEmpty() && places.made.all { it.gone }, "every file it made is gone")
        assertEquals(emptyList(), said(c), "the person stopped the backup, so the list says nothing")
        c.close()
        assertEquals(emptyList(), said(c.reopened()), "the person stopped the backup, so the next opening says nothing")
    }

    @Test
    fun twoDifferentPassphrases_noBackupIsBegun_nothingIsSaid() = bounded {
        val c = onThePage()
        val places = Places()
        assertNull(c.backupInto(PHRASE.toCharArray(), "$PHRASE not".toCharArray(), places), "nothing is handed over")
        assertEquals(ExportCopy.PASSPHRASES_DIFFER, c.state.exporting?.error, "the page says that the two differ")
        assertTrue(places.made.isEmpty(), "no file is made")
        c.close()
        assertEquals(emptyList(), said(c.reopened()), "no backup was begun, so the next opening says nothing")
    }

    /** A CSV file is no backup: a lock over it says nothing. */
    @Test
    fun aCsvFileIsMadeAndThenALock_nothingIsSaid() = bounded {
        val c = FakeVaultContent(quick())
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "")
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.CSV), "the CSV page opens")
        assertNotNull(c.csvFile(acknowledged = false, plaintextAcknowledged = true), "the CSV file is made and handed over")
        c.close()
        assertEquals(emptyList(), said(c.reopened()), "no backup was begun, so the next opening says nothing")
    }

    /** An earlier backup went unanswered. A later one that is saved is the last one: no line stands after it. */
    @Test
    fun aLaterBackupIsSaved_noLineStands() = bounded {
        val c = onThePage()
        handedOver(c)
        c.close()
        val next = c.reopened()
        pageOpens(next)
        handedOver(next)
        next.exportSaved(FILE, FOLDER)
        assertNotNull(next.state.exporting?.done, "the page says that the later backup was saved")
        assertEquals(emptyList(), said(next), "the last backup was saved, so the list says nothing")
        next.close()
        assertEquals(emptyList(), said(next.reopened()), "the last backup was saved, so the next opening says nothing")
    }

    // ---- the app ends ----

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    /** The app starts over what [disk] keeps, and the person opens the vault. Its export is not asked about: that is not the subject here. */
    private fun starts(r: ItemRig, disk: Disk, engine: ItemEngine = r.restarted()): EngineVaultContent {
        val kept = ContentStores(r.crypto, disk, InMemorySaveQueue()).keeping(unlock(r), ORIGIN, offlineCacheAllowed = true)
        return EngineVaultContent(engine, r.crypto, TestHost(r), kept).also { it.gate = TestOnlyOpenGate }
    }

    /** The first start of the app over [disk], with one login in the vault, on the backup's page. */
    private suspend fun firstStart(r: ItemRig, disk: Disk): EngineVaultContent {
        r.serve(r.itemRow(r.id(), r.personal, r.personalKey, r.doc.copy(name = "Bank"), rev = 20))
        r.engine.sync().ok()
        val c = starts(r, disk, r.engine)
        pageOpens(c)
        assertEquals(emptyList(), said(c), "the bed: nothing is said before the backup")
        return c
    }

    /** An export is asked about here, and the test answers. */
    private class Asks : ContentGate {
        var answer: ((Boolean) -> Unit)? = null
        override fun passes(use: SecretUse): Boolean = true
        override fun askForExport(onAnswer: (Boolean) -> Unit) {
            answer = onAnswer
        }
        override fun askToShow(itemId: String, onAnswer: (Boolean) -> Unit) = onAnswer(true)
        override fun monotonicMs(): Long = 0L
    }

    /**
     * Another export is asked for while the backup is being made, and its ask is let go before the server has answered. The
     * backup's page goes with that ask, and nobody closed it.
     */
    @Test
    fun theAskForAnotherExportIsLetGoWhileTheBackupIsMade_itIsSaidAtOnce() = bounded {
        val r = ItemRig(DurableCache())
        val c = firstStart(r, Disk())
        val asks = Asks()
        val answers = CompletableDeferred<Unit>()
        var other: Job? = null
        val places = Places(inContainer = {
            c.gate = asks
            r.server.hold = { route -> if (route == "pull") answers.await() }
            other = launch(start = CoroutineStart.UNDISPATCHED) { c.openExport(ExportKind.BACKUP) }
            assertNotNull(c.state.exporting, "the bed: the backup's page stands while the server doesn't answer")
            assertNotNull(asks.answer, "the bed: the other export is asked about")(false)
        })
        assertNull(c.makes(places), "the bed: nothing is handed over")
        answers.complete(Unit)
        assertNotNull(other, "the bed: the other export was asked for").join()
        assertNull(c.state.exporting, "the bed: no export's page is open")
        assertEquals(listOf(NOT), said(c), "nobody closed the backup's page, so the list says at once that the last backup wasn't saved")
    }

    /** A lock's close can stop halfway, before it comes to the export. The vault opens again in the same run of the app. */
    @Test
    fun theVaultOpensAgainWhileABackupStillCountsAsBeingMade_itSaysThatItWasNotSaved() = bounded {
        val r = ItemRig(DurableCache())
        r.serve(r.itemRow(r.id(), r.personal, r.personalKey, r.doc.copy(name = "Bank"), rev = 20))
        r.engine.sync().ok()
        val stores = ContentStores(r.crypto, Disk(), InMemorySaveQueue())
        fun opens(engine: ItemEngine) =
            EngineVaultContent(engine, r.crypto, TestHost(r), stores.keeping(unlock(r), ORIGIN, offlineCacheAllowed = true)).also { it.gate = TestOnlyOpenGate }
        val c = opens(r.engine)
        pageOpens(c)
        var next: List<String>? = null
        c.makes(Places(inContainer = { next = said(opens(r.restarted())) }))
        assertEquals(listOf(NOT), next, "the next opening says that the last backup wasn't saved")
    }

    @Test
    fun theAppEndsWhileTheBackupIsMade_theNextStartSaysItWasNotSaved() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val c = firstStart(r, disk)
        var ended: Disk? = null
        assertNotNull(c.makes(Places(inContainer = { ended = disk.asItLies() })), "the bed: a backup is made")
        val left: Disk = assertNotNull(ended, "the bed: what the device kept in the middle of it")
        assertEquals(listOf(NOT), said(starts(r, left)), "the next start of the app says that the last backup wasn't saved")
    }

    @Test
    fun theAppEndsAfterTheFileWasHandedOver_theNextStartSaysNobodyCanTell() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val c = firstStart(r, disk)
        handedOver(c)
        assertEquals(listOf(UNKNOWN), said(starts(r, disk.asItLies())), "the next start of the app says that it can't tell whether the last backup was saved")
    }

    @Test
    fun theAppEndsAfterTheBackupWasSaved_nothingIsSaid() = bounded {
        val r = ItemRig(DurableCache())
        val disk = Disk()
        val c = firstStart(r, disk)
        handedOver(c)
        c.exportSaved(FILE, FOLDER)
        assertNotNull(c.state.exporting?.done, "the page says that the backup was saved")
        assertEquals(emptyList(), said(starts(r, disk.asItLies())), "the backup was saved, so the next start of the app says nothing")
    }

    private companion object {
        const val NOT = "Your last backup wasn't saved. Make it again."
        const val UNKNOWN = "andvari can't tell whether your last backup was saved. If there's a file, it may not be complete, so make the backup again."
        const val PHRASE = "correct horse battery staple"
        const val ORIGIN = "https://vault.example.com"
        const val OTHER_VAULT = "00000000-0000-4000-8000-0000000000aa"
        const val FILE = "andvari-backup.andvari"
        const val FOLDER = "Documents"
    }
}
