package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.content.UnsavedAtLock.UntoldKind
import io.silencelen.andvari.core.client.BackupPlaces
import io.silencelen.andvari.core.client.BackupScratch
import io.silencelen.andvari.core.client.BackupSource
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.ok
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a note's list tells ([UnsavedAtLock.untold]), compared by what it holds. */
internal data class Told(val backup: BackupEnd? = null, val changes: Int = 0, val deletions: Int = 0)

internal fun UnsavedAtLock.told(): Told = untold().let { Told(it.backup, it.changes, it.deletions) }

/**
 * Over one part of an account's note ([UnsavedAtLock.untold]): how the last backup ended, and how many changes and
 * deletions only the app's memory holds. What lies at rest of the two, by its bytes; what a later start of the app reads
 * from them, odd ones too; that a reader which knows neither of the two takes the rest as before; which answer counts for
 * which backup; and what takes the two away. The note of a process never tells what that process still holds: only a note
 * made later over the same record does, as after a start of the app.
 */
class UntoldAtRestTest {
    /** A record that holds nothing, with [more] behind it. */
    private fun bare(more: String = "") = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[]$more}"

    /** A record that holds one deletion a lock cut short, with [more] behind it. */
    private fun withACut(more: String = "") = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[[\"ITEM_DELETE\",0,0]]$more}"

    private fun stored(text: String) = InMemoryFillSnapshots().also { it.write(text.encodeToByteArray()) }

    private fun text(store: FillSnapshotStore): String? = store.read()?.decodeToString()

    /** What the next start of the app tells from [store]. */
    private fun nextStart(store: FillSnapshotStore): Told = UnsavedAtLock(store).told()

    /** The kinds of work [note] tells as cut short. */
    private fun cuts(note: UnsavedAtLock): List<LockCutKind> = note.taken()?.cuts.orEmpty().map { it.kind }

    /** A backup whose file was handed over and that went with no answer. */
    private fun unanswered(note: UnsavedAtLock): BackupRun = note.backupBegins().also {
        note.backupHandedOver(it)
        note.backupGivenUp(it)
    }

    /** A store that counts what is done to its record. */
    private class Counted : FillSnapshotStore {
        private var bytes: ByteArray? = null
        var changes = 0

        override fun write(bytes: ByteArray): Boolean {
            changes++
            this.bytes = bytes
            return true
        }

        override fun read(): ByteArray? = bytes

        override fun delete() {
            changes++
            bytes = null
        }
    }

    /** A store whose every call throws. */
    private class Broken : FillSnapshotStore {
        override fun write(bytes: ByteArray): Boolean = throw IllegalStateException("the record cannot be written")
        override fun read(): ByteArray? = throw IllegalStateException("the record cannot be read")
        override fun delete(): Unit = throw IllegalStateException("the record cannot be removed")
    }

    // ---- the bytes ----

    @Test
    fun aBackupLiesAtRestFromItsStart_andItsRecordGoesOnceItIsSaved() {
        val store = InMemoryFillSnapshots()
        val note = UnsavedAtLock(store)
        val run = note.backupBegins()
        assertEquals(bare(",\"backup\":1"), text(store), "begun: it isn't saved")
        note.backupHandedOver(run)
        assertEquals(bare(",\"backup\":2"), text(store), "handed over: nobody can tell")
        note.backupGivenUp(run)
        assertEquals(bare(",\"backup\":2"), text(store), "it went with no answer: still nobody can tell")
        note.backupNotSaved(run)
        assertEquals(bare(",\"backup\":1"), text(store), "the answer came: it isn't saved")
        note.backupSaved(run)
        assertNull(store.read(), "saved: the record is gone")
    }

    @Test
    fun aBackupThePersonKnowsOf_andALineThePersonClosed_leaveNoRecord() {
        val known = InMemoryFillSnapshots()
        UnsavedAtLock(known).let { it.backupKnown(it.backupBegins()) }
        assertNull(known.read(), "the person knows how it ended: the record is gone")

        val closed = InMemoryFillSnapshots()
        val note = UnsavedAtLock(closed)
        unanswered(note)
        assertEquals(Told(BackupEnd.UNKNOWN), note.told(), "it went with no answer, so it is told")
        note.backupClosed()
        assertEquals(Told(), note.told(), "the person closed the line, so nothing is told")
        assertNull(closed.read(), "the person closed the line: the record is gone")
    }

    /** The device takes no write as the backup starts, as on a full disk. How it ended is written once that is known. */
    @Test
    fun theWriteAtTheStartIsRefused_itIsMadeOnceTheEndIsKnown() {
        for (handedOver in listOf(false, true)) {
            val store = InMemoryFillSnapshots()
            val note = UnsavedAtLock(store)
            store.refuse = true
            val run = note.backupBegins()
            assertNull(store.read(), "the bed: nothing could be written")
            store.refuse = false
            if (handedOver) note.backupHandedOver(run) else note.backupNotSaved(run)
            assertEquals(Told(if (handedOver) BackupEnd.UNKNOWN else BackupEnd.NOT_SAVED), nextStart(store), "the next start of the app tells it")
        }
    }

    @Test
    fun theTwoNumbersLieAtRest_changesFirst_andGoAtNone() {
        val store = InMemoryFillSnapshots()
        val note = UnsavedAtLock(store)
        note.onlyInMemory(2, 1)
        assertEquals(bare(",\"onlyInMemory\":[2,1]"), text(store), "2 changes and 1 deletion")
        note.onlyInMemory(0, 3)
        assertEquals(bare(",\"onlyInMemory\":[0,3]"), text(store), "no change and 3 deletions")
        note.onlyInMemory(4, 0)
        assertEquals(bare(",\"onlyInMemory\":[4,0]"), text(store), "4 changes and no deletion")
        note.onlyInMemory(0, 0)
        assertNull(store.read(), "none: the record is gone")
    }

    /** The two stand last, the backup before the numbers, whichever of all the things kept was noted first. */
    @Test
    fun withEverythingElseANoteKeeps_theTwoStandLast_inOneOrder() {
        for (first in listOf(true, false)) {
            val store = InMemoryFillSnapshots()
            val note = UnsavedAtLock(store)
            if (first) {
                note.onlyInMemory(2, 1)
                note.backupBegins()
            }
            note.save("Mail", "item-1")
            note.import(5, 2)
            note.cut(LockCutKind.ITEM_DELETE, "Bank")
            note.markUnshown(4)
            note.editorEnd(CloseRoad.SERVER_END, "Bank")
            note.editorOpen(true)
            if (!first) {
                note.onlyInMemory(2, 1)
                note.backupBegins()
            }
            assertEquals(
                "{\"saves\":1,\"importKept\":5,\"importLost\":2,\"cuts\":[[\"ITEM_DELETE\",0,0]],\"unshown\":4,\"editorOpen\":1," +
                    "\"ends\":[[\"SERVER_END\",1]],\"backup\":1,\"onlyInMemory\":[2,1]}",
                text(store),
                "the two noted first: $first",
            )
        }
    }

    /** With no backup and no number to keep, a record is byte for byte what it always was, also where both stood and went. */
    @Test
    fun aRecordWithNeither_isByteForByteAsItAlwaysWas() {
        for (went in listOf(true, false)) {
            fun note(store: FillSnapshotStore): UnsavedAtLock = UnsavedAtLock(store).also {
                if (went) {
                    it.onlyInMemory(2, 1)
                    val run = it.backupBegins()
                    it.onlyInMemory(0, 0)
                    it.backupSaved(run)
                }
            }

            val csv = InMemoryFillSnapshots()
            note(csv).import(200, 1)
            assertEquals("{\"saves\":0,\"importKept\":200,\"importLost\":1,\"cuts\":[]}", text(csv), "an import; the two stood and went: $went")

            val work = InMemoryFillSnapshots()
            note(work).let {
                it.save("Mail", "item-1")
                it.save("Mail again", "item-1")
                it.save("Bank", "item-2")
                it.import(5, 2)
                it.cut(LockCutKind.ITEM_COPY, "Mail", "Vault B")
                it.cut(LockCutKind.ITEM_DELETE, "Bank")
                it.cut(LockCutKind.RESTORE, "Old item")
                it.cut(LockCutKind.VERSION, "Old item")
                it.cut(LockCutKind.VAULT_COPY, "Vault A", "Vault B", 1, 4)
            }
            assertEquals(
                "{\"saves\":2,\"importKept\":5,\"importLost\":2,\"cuts\":[[\"ITEM_COPY\",0,0],[\"ITEM_DELETE\",0,0],[\"RESTORE\",0,0],[\"VERSION\",0,0],[\"VAULT_COPY\",1,4]]}",
                text(work),
                "work of every kind; the two stood and went: $went",
            )

            val editor = InMemoryFillSnapshots()
            val h = note(editor)
            h.editorOpen(true)
            assertEquals("{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"editorOpen\":1}", text(editor), "an open editor; the two stood and went: $went")
            h.editorEnd(CloseRoad.SERVER_END, "Bank")
            assertEquals("{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"ends\":[[\"SERVER_END\",1]]}", text(editor), "an editor's end; the two stood and went: $went")
        }
        val all = UnsavedAtLock.AtRest(1, 2, 3, listOf(Triple(LockCutKind.EDIT, 0, 1)), 4, 1)
        assertEquals("{\"saves\":1,\"importKept\":2,\"importLost\":3,\"cuts\":[[\"EDIT\",0,1]],\"unshown\":4,\"editorOpen\":1}", UnsavedAtLock.encode(all).decodeToString(), "both marks")
    }

    // ---- read back ----

    @Test
    fun aBackupsEndIsReadBack_andOneThisAppDoesNotKnowIsReadAsNobodyCanTell() {
        assertEquals(Told(), nextStart(stored(withACut())), "no backup is kept, so nothing is told of one")
        assertEquals(Told(BackupEnd.NOT_SAVED), nextStart(stored(withACut(",\"backup\":1"))), "it wasn't saved")
        assertEquals(Told(BackupEnd.UNKNOWN), nextStart(stored(withACut(",\"backup\":2"))), "nobody can tell")
        for (odd in listOf("3", "\"1\"", "null", "[1]")) {
            val note = UnsavedAtLock(stored(withACut(",\"backup\":$odd")))
            assertEquals(Told(BackupEnd.UNKNOWN), note.told(), "\"backup\":$odd is read as nobody can tell")
            assertEquals(listOf(LockCutKind.ITEM_DELETE), cuts(note), "\"backup\":$odd: the rest of the record is still told")
        }
    }

    @Test
    fun aNumberThatIsNotOneOfAtLeastNone_isReadAsNone_andTheRestOfTheRecordIsStillTold() {
        val read = listOf(
            "[2,1]" to Told(null, 2, 1),
            "[1]" to Told(null, 1, 0),
            "[1,2,3]" to Told(null, 1, 2),
            "[-1,2]" to Told(null, 0, 2),
            "[\"1\",2]" to Told(null, 0, 2),
            "{}" to Told(),
            "7" to Told(),
        )
        for ((odd, expected) in read) {
            val note = UnsavedAtLock(stored(withACut(",\"onlyInMemory\":$odd")))
            assertEquals(expected, note.told(), "\"onlyInMemory\":$odd")
            assertEquals(listOf(LockCutKind.ITEM_DELETE), cuts(note), "\"onlyInMemory\":$odd: the rest of the record is still told")
        }
    }

    /**
     * A record as a reader takes it that knows neither of the two: saves, an import's two counts, the work cut short, the
     * marks and the ends, each by the rules it always had. Its answers as a list; null where it turns the record down.
     */
    private fun readWithoutTheTwo(bytes: ByteArray): List<Any>? = runCatching {
        val o = Json.parseToJsonElement(bytes.decodeToString()) as JsonObject
        fun count(e: JsonElement?): Int = (e as JsonPrimitive).also { require(!it.isString) }.int.also { require(it >= 0) }
        val cuts = (o["cuts"] as JsonArray).map { e ->
            val a = e as JsonArray
            require(a.size == 3)
            val kind = (a[0] as JsonPrimitive).also { require(it.isString) }.content
            Triple(LockCutKind.entries.first { it.name == kind }, count(a[1]), count(a[2]))
        }
        val unshown = if (o.containsKey("unshown")) count(o["unshown"]) else 0
        val editorOpen = if (o.containsKey("editorOpen")) count(o["editorOpen"]) else 0
        listOf(count(o["saves"]), count(o["importKept"]), count(o["importLost"]), cuts, unshown, editorOpen, endsWithoutTheTwo(o["ends"]))
    }.getOrNull()

    private fun endsWithoutTheTwo(e: JsonElement?): List<Pair<CloseRoad, Int>> {
        val list = e as? JsonArray ?: return emptyList()
        val known = LinkedHashMap<CloseRoad, Int>()
        for (entry in list) {
            val a = entry as? JsonArray ?: continue
            if (a.size != 2) continue
            val name = (a[0] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val road = CloseRoad.entries.firstOrNull { it.name == name }?.takeIf { it != CloseRoad.LOCK } ?: continue
            val n = (a[1] as? JsonPrimitive)?.takeIf { !it.isString }?.let { runCatching { it.int }.getOrNull() } ?: continue
            if (n < 1) continue
            known[road] = (known[road] ?: 0).let { if (it > Int.MAX_VALUE - n) Int.MAX_VALUE else it + n }
        }
        return known.map { it.key to it.value }
    }

    @Test
    fun aReaderThatKnowsNeither_takesTheRecordWithTheSameAnswers() {
        val rest = "{\"saves\":2,\"importKept\":1,\"importLost\":3,\"cuts\":[[\"EDIT\",0,1]],\"unshown\":4,\"editorOpen\":1,\"ends\":[[\"SERVER_END\",2]]"
        val answers = listOf(2, 1, 3, listOf(Triple(LockCutKind.EDIT, 0, 1)), 4, 1, listOf(CloseRoad.SERVER_END to 2))
        assertEquals(answers, readWithoutTheTwo("$rest}".encodeToByteArray()), "the record without the two")
        assertEquals(answers, readWithoutTheTwo("$rest,\"backup\":2,\"onlyInMemory\":[2,1]}".encodeToByteArray()), "the same record with the two")

        // As the note writes it, and not only as this test does.
        val store = InMemoryFillSnapshots()
        val note = UnsavedAtLock(store)
        note.cut(LockCutKind.ITEM_DELETE, "Bank")
        val before = assertNotNull(readWithoutTheTwo(assertNotNull(store.read())), "the note's record without the two is taken")
        note.backupBegins()
        note.onlyInMemory(2, 1)
        assertEquals(withACut(",\"backup\":1,\"onlyInMemory\":[2,1]"), text(store), "the two lie in the record")
        assertEquals(before, readWithoutTheTwo(assertNotNull(store.read())), "the note's record with the two is taken with the same answers")
    }

    /** A yes takes the mark of lines not shown yet: both stay, whether the note is held or only its record is there. */
    @Test
    fun theMarkOfLinesNotShownYetGoes_andTheTwoStay() {
        val before = bare(",\"unshown\":4,\"backup\":2,\"onlyInMemory\":[2,1]")
        val after = bare(",\"backup\":2,\"onlyInMemory\":[2,1]")

        val held = stored(before)
        val note = UnsavedAtLock(held)
        note.dropUnshownMark()
        assertEquals(after, text(held), "the note is held")
        assertEquals(Told(BackupEnd.UNKNOWN, 2, 1), note.told(), "the note still tells both")

        val alone = stored(before)
        UnsavedAtLock.markAtRestDropped(alone)
        assertEquals(after, text(alone), "only the record is there")
        assertEquals(Told(BackupEnd.UNKNOWN, 2, 1), nextStart(alone), "the next start tells both")
    }

    // ---- who tells them ----

    @Test
    fun theProcessThatHoldsThemTellsNothing_theNextStartOfTheAppTellsThem() {
        val store = InMemoryFillSnapshots()
        val note = UnsavedAtLock(store)
        val run = note.backupBegins()
        assertEquals(Told(), note.told(), "the backup is being made here, so nothing is told")
        assertEquals(Told(BackupEnd.NOT_SAVED), nextStart(store), "the app ends while it is made: it wasn't saved")
        note.backupHandedOver(run)
        note.onlyInMemory(3, 1)
        assertEquals(Told(), note.told(), "the answer may still come and the changes are still held, so nothing is told")
        assertTrue(note.holdsUntold(), "the note holds both all the same")
        assertEquals(Told(BackupEnd.UNKNOWN, 3, 1), nextStart(store), "the app ends now: the next start tells both")
    }

    /** A later backup begins while one still stands with no answer: the earlier one is told from then on. */
    @Test
    fun aBackupBeginsOverOneWithNoAnswer_theEarlierIsToldFromThen() {
        val note = UnsavedAtLock(InMemoryFillSnapshots())
        note.backupHandedOver(note.backupBegins())
        assertEquals(Told(), note.told(), "its answer may still come")
        val later = note.backupBegins()
        assertEquals(Told(BackupEnd.UNKNOWN), note.told(), "the earlier one is told")
        note.backupKnown(later)
        assertEquals(Told(BackupEnd.UNKNOWN), note.told(), "the person knows of the later one; the earlier one is still told")
    }

    // ---- the numbers' writes ----

    @Test
    fun theNumbersAreWrittenOnlyWhenOneChanges_andLieAtRestWhenTheCallReturns() {
        val store = Counted()
        val note = UnsavedAtLock(store)
        note.onlyInMemory(0, 0)
        assertEquals(0, store.changes, "none, as before: nothing is written")
        note.onlyInMemory(2, 1)
        assertEquals(bare(",\"onlyInMemory\":[2,1]"), text(store), "at rest as the call returns")
        assertEquals(1, store.changes, "written once")
        note.onlyInMemory(2, 1)
        assertEquals(1, store.changes, "the same numbers: nothing is written")
        note.onlyInMemory(2, 2)
        assertEquals(bare(",\"onlyInMemory\":[2,2]"), text(store), "at rest as the call returns")
        assertEquals(2, store.changes, "one number changed: written once")
        note.onlyInMemory(0, 0)
        assertNull(store.read(), "gone as the call returns")
        assertEquals(3, store.changes, "removed once")
        note.onlyInMemory(0, 0)
        assertEquals(3, store.changes, "none, as before: nothing is done")
    }

    @Test
    fun aStoreThatThrowsOnEveryCall_theNoteThrowsNothing_andStillHoldsBoth() {
        val note = UnsavedAtLock(Broken())
        note.onlyInMemory(2, 1)
        note.onlyInMemory(0, 0)
        val run = note.backupBegins()
        assertTrue(note.holdsUntold(), "the backup is held")
        note.backupHandedOver(run)
        note.backupGivenUp(run)
        assertEquals(Told(BackupEnd.UNKNOWN), note.told(), "the open app still tells it")
        note.backupSaved(run)
        assertEquals(Told(), note.told(), "the answer still counts")
    }

    /** An earlier run's numbers and this run's own lie at rest as one sum, never past the largest number. */
    @Test
    fun anEarlierRunsNumbersAreAddedToThisRuns_andStopAtTheLargestNumber() {
        val store = stored(bare(",\"onlyInMemory\":[${Int.MAX_VALUE - 1},5]"))
        val note = UnsavedAtLock(store)
        note.onlyInMemory(10, 1)
        assertEquals(bare(",\"onlyInMemory\":[${Int.MAX_VALUE},6]"), text(store), "added, and stopped at the largest number")
        assertEquals(Told(null, Int.MAX_VALUE - 1, 5), note.told(), "this run tells the earlier run's alone")
        assertEquals(Told(null, Int.MAX_VALUE, 6), nextStart(store), "the next start tells the sum")
        note.onlyInMemoryClosed()
        assertEquals(Told(), note.told(), "the person closed the line of the earlier run's")
        assertEquals(bare(",\"onlyInMemory\":[10,1]"), text(store), "this run's own still lie at rest")
    }

    // ---- no name ----

    private class Disk : KeptStorage {
        private val records = HashMap<String, FillSnapshotStore>()
        private val files = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = files.getOrPut(name) { InMemoryBlobs() }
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

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    /** A file of a backup, held in memory. */
    private class Scratch : BackupScratch {
        private var all = ByteArray(0)

        override fun write(bytes: ByteArray) {
            all += bytes
        }

        override fun source(): BackupSource = BackupSource.of(all.copyOf())

        override fun delete() {}
    }

    private class Places : BackupPlaces {
        override fun parts(): BackupScratch = Scratch()
        override fun container(): BackupScratch = Scratch()
    }

    /** A real backup of a vault with an item, and changes of it that only memory holds: the record is numbers alone. */
    @Test
    fun aBackupAndChangesOfANamedItem_leaveNoNameNoIdAndNoPlaceAtRest() = runBlocking<Unit> {
        withTimeout(60_000) {
            val r = ItemRig(DurableCache())
            val item = r.id()
            r.serve(r.itemRow(item, r.personal, r.personalKey, r.doc.copy(name = "Secret Bank"), rev = 20))
            r.engine.sync().ok()
            val disk = Disk()
            val stores = ContentStores(r.crypto, disk, InMemorySaveQueue())
            val c = EngineVaultContent(r.engine, r.crypto, TestHost(r), stores.keeping(unlock(r), ORIGIN, offlineCacheAllowed = true))
            // The export is not asked about: that is not the subject here.
            c.gate = TestOnlyOpenGate
            assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "the backup's page opens")
            assertNotNull(c.backupInto(PHRASE.toCharArray(), PHRASE.toCharArray(), Places()), "the backup's file is made and handed over")
            stores.onlyInMemory(ORIGIN, r.userId, 2, 1)

            val kept = disk.record(ItemCacheNames.keptPrefix(r.crypto, ORIGIN, r.userId) + ContentStores.UNSAVED)
            val lies = assertNotNull(text(kept), "the record is there")
            for (word in listOf("Secret", "Bank", item, r.personal, r.userId, ORIGIN, PHRASE)) assertFalse(word in lies, "\"$word\" in: $lies")
            assertEquals(bare(",\"backup\":2,\"onlyInMemory\":[2,1]"), lies, "numbers alone")
        }
    }

    // ---- what takes them away ----

    @Test
    fun clearTakesEverything() {
        val store = stored(withACut(",\"unshown\":4,\"backup\":2,\"onlyInMemory\":[5,6]"))
        val note = UnsavedAtLock(store)
        note.backupBegins()
        note.onlyInMemory(1, 1)
        note.clear()
        assertNull(store.read(), "the record is gone")
        assertEquals(Told(), note.told(), "nothing is told")
        assertFalse(note.holdsUntold(), "nothing of the two is held")
        assertFalse(note.holdsAny(), "nor anything else")
    }

    @Test
    fun whatTakesTheNoticesAndTheEditors_leavesBoth() {
        val store = InMemoryFillSnapshots()
        val note = UnsavedAtLock(store)
        note.editor(LockCutKind.EDIT, "Bank")
        note.markUnshown(3)
        note.backupGivenUp(note.backupBegins())
        note.onlyInMemory(2, 1)
        note.dropNotices()
        assertEquals("{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[[\"EDIT\",0,1]],\"backup\":1,\"onlyInMemory\":[2,1]}", text(store), "the mark goes, both stay")
        note.dropEditors()
        assertEquals(bare(",\"backup\":1,\"onlyInMemory\":[2,1]"), text(store), "the editor goes, both stay")
        assertEquals(Told(BackupEnd.NOT_SAVED), note.told(), "the backup is still told")
        assertEquals(Told(BackupEnd.NOT_SAVED, 2, 1), nextStart(store), "the next start tells both")
    }

    @Test
    fun dropUntoldTakesBoth_andOnlyThem() {
        val store = stored(withACut(",\"unshown\":4,\"backup\":2,\"onlyInMemory\":[5,6]"))
        val note = UnsavedAtLock(store)
        note.backupBegins()
        note.onlyInMemory(1, 1)
        note.dropUntold()
        assertEquals(withACut(",\"unshown\":4"), text(store), "both are gone, the rest lies there as it was")
        assertEquals(Told(), note.told(), "nothing of the two is told")
        assertFalse(note.holdsUntold(), "nothing of the two is held")
        val writes = store.writes
        note.dropUntold()
        assertEquals(writes, store.writes, "with neither there, nothing is written")
        assertEquals(listOf(LockCutKind.ITEM_DELETE), cuts(note), "the work cut short is still told")
    }

    // ---- each answer counts for its own backup ----

    @Test
    fun savedForTheEarlierBackup_endsItsLine_andLeavesTheOneThatRuns() {
        val store = InMemoryFillSnapshots()
        val note = UnsavedAtLock(store)
        val first = unanswered(note)
        assertEquals(Told(BackupEnd.UNKNOWN), note.told(), "the first one is told")
        val second = note.backupBegins()
        assertEquals(Told(BackupEnd.UNKNOWN), note.told(), "the first one is still told while the second is made")
        note.backupSaved(first)
        assertEquals(Told(), note.told(), "the first one was saved, so nothing is told")
        assertEquals(bare(",\"backup\":1"), text(store), "the second is still under way")
        note.backupGivenUp(second)
        assertEquals(Told(BackupEnd.NOT_SAVED), note.told(), "the second one went with no answer, so it is told")
    }

    @Test
    fun anAnswerForTheEarlierBackup_afterTheLaterOneWentToo_changesNothing() {
        val store = InMemoryFillSnapshots()
        val note = UnsavedAtLock(store)
        val first = unanswered(note)
        val second = unanswered(note)
        note.backupSaved(first)
        assertEquals(Told(BackupEnd.UNKNOWN), note.told(), "saved is the first one's answer: the second is still told")
        note.backupNotSaved(first)
        assertEquals(Told(BackupEnd.UNKNOWN), note.told(), "not saved is the first one's answer too: nothing changes")
        assertEquals(bare(",\"backup\":2"), text(store), "nor at rest")
        note.backupNotSaved(second)
        assertEquals(Told(BackupEnd.NOT_SAVED), note.told(), "the second one's own answer counts")
    }

    @Test
    fun savedForTheLaterBackup_endsBoth() {
        val running = InMemoryFillSnapshots()
        val note = UnsavedAtLock(running)
        unanswered(note)
        val second = note.backupBegins()
        note.backupHandedOver(second)
        note.backupSaved(second)
        assertEquals(Told(), note.told(), "the last backup was saved, so nothing is told")
        assertNull(running.read(), "nor kept at rest")

        val gone = InMemoryFillSnapshots()
        val other = UnsavedAtLock(gone)
        unanswered(other)
        other.backupSaved(unanswered(other))
        assertEquals(Told(), other.told(), "its answer came after it went: nothing is told either")
        assertNull(gone.read(), "nor kept at rest")
    }

    // ---- what a question says of it, by kind ----

    /** The kinds a question says of [note]: one that forgets the account and a sign-out's say the same of these two. */
    private fun asked(note: UnsavedAtLock): Set<UntoldKind> {
        val kinds = note.untilClosed()
        assertEquals(kinds, note.untoldKinds(), "a question that forgets the account says the same")
        assertEquals(kinds, note.untoldAtSignOut(), "and so does a sign-out's")
        return kinds
    }

    @Test
    fun eachStateOfABackupIsSaidByItsOwnKind() {
        val note = UnsavedAtLock(InMemoryFillSnapshots())
        assertEquals(emptySet(), asked(note), "no backup was begun")
        val run = note.backupBegins()
        assertEquals(setOf(UntoldKind.BACKUP_BEING_MADE), asked(note), "it is being made")
        note.backupHandedOver(run)
        assertEquals(setOf(UntoldKind.BACKUP_UNKNOWN), asked(note), "handed over, with no answer yet")
        note.backupNotSaved(run)
        assertEquals(setOf(UntoldKind.BACKUP_NOT_SAVED), asked(note), "the answer came: it wasn't saved")
        note.backupGivenUp(run)
        assertEquals(setOf(UntoldKind.BACKUP_NOT_SAVED), asked(note), "its page has gone")
        val later = note.backupBegins()
        assertEquals(setOf(UntoldKind.BACKUP_NOT_SAVED, UntoldKind.BACKUP_BEING_MADE), asked(note), "a later one is being made, and until it is handed over the earlier one is the last")
        note.backupHandedOver(later)
        assertEquals(setOf(UntoldKind.BACKUP_UNKNOWN), asked(note), "the later one is the last now")
        note.backupSaved(later)
        assertEquals(emptySet(), asked(note), "it was saved, so nothing is said of either")
    }

    @Test
    fun theNumbersAreOneKind_andOnlyAnEarlierRunsAreSaid() {
        for ((changes, deletions) in listOf(1 to 0, 0 to 1, 3 to 2)) {
            val store = InMemoryFillSnapshots()
            val note = UnsavedAtLock(store)
            note.onlyInMemory(changes, deletions)
            assertEquals(emptySet(), asked(note), "$changes and $deletions: this run still holds them")
            val next = UnsavedAtLock(store)
            assertEquals(setOf(UntoldKind.HELD_IN_MEMORY), asked(next), "$changes and $deletions: the next start of the app says them as one kind")
            next.onlyInMemoryClosed()
            assertEquals(emptySet(), asked(next), "$changes and $deletions: the person closed the line")
        }
    }

    /** The backup's lines come first, what an earlier run's memory held comes last, and the closing line follows them all. */
    @Test
    fun theLinesStandInOneOrder_andOneThatIsBeingMadeNeedsNoClosingLineAlone() {
        fun lines(kinds: Set<UntoldKind>): List<CopyKey> = UntoldKind.lines(kinds).map { it.key }
        val every = UntoldKind.entries.toSet()
        assertEquals(UntoldKind.entries.map { it.key } + CopyKey.UNTOLD_GOES, lines(every), "each once, in one order, then the closing line")
        assertEquals(listOf(CopyKey.BACKUP_CUT_SHORT_IN_QUESTION, CopyKey.BACKUP_CUT_SHORT_UNKNOWN_IN_QUESTION, CopyKey.BACKUP_STILL_BEING_MADE), lines(every).take(3), "a backup's lines are the first")
        assertEquals(listOf(CopyKey.WAITED_IN_MEMORY_IN_QUESTION, CopyKey.UNTOLD_GOES), lines(every).takeLast(2), "what an earlier run's memory held is the last of them")
        assertEquals(emptyList(), lines(emptySet()), "nothing to say: no closing line either")
        assertEquals(listOf(CopyKey.BACKUP_STILL_BEING_MADE), lines(setOf(UntoldKind.BACKUP_BEING_MADE)), "alone, it says by itself what to do")
        assertEquals(
            listOf(CopyKey.BACKUP_CUT_SHORT_IN_QUESTION, CopyKey.BACKUP_STILL_BEING_MADE, CopyKey.UNTOLD_GOES),
            lines(setOf(UntoldKind.BACKUP_BEING_MADE, UntoldKind.BACKUP_NOT_SAVED)), "with an earlier one's line, the closing line stands",
        )
    }

    // ---- the open vault is told of a late answer ----

    @Test
    fun theOpenVaultIsToldOnceOfALateAnswerThatChangedSomething_andNeverOfOneOnTheRunningBackup() {
        val note = UnsavedAtLock(InMemoryFillSnapshots())
        var told = 0
        note.untoldChanged = { told++ }

        val run = note.backupBegins()
        note.backupHandedOver(run)
        note.backupGivenUp(run)
        assertEquals(0, told, "no answer came yet")
        note.backupNotSaved(run)
        assertEquals(1, told, "the late answer changed the line")
        note.backupNotSaved(run)
        assertEquals(1, told, "the same answer again changes nothing")
        note.backupSaved(run)
        assertEquals(2, told, "the late answer took the line away")
        note.backupSaved(run)
        assertEquals(2, told, "the same answer again changes nothing")

        val here = note.backupBegins()
        note.backupHandedOver(here)
        note.backupNotSaved(here)
        note.backupSaved(here)
        assertEquals(2, told, "an answer on the backup that runs is its page's to say")
    }

    @Test
    fun anOpenVaultThatThrowsAsItIsTold_theAnswerStillCounts_andNothingIsThrownOn() {
        val store = InMemoryFillSnapshots()
        val note = UnsavedAtLock(store)
        val run = unanswered(note)
        var told = 0
        note.untoldChanged = {
            told++
            throw IllegalStateException("the list could not be drawn")
        }
        note.backupNotSaved(run)
        assertEquals(1, told, "the open vault is told")
        assertEquals(Told(BackupEnd.NOT_SAVED), note.told(), "the answer counts")
        note.backupSaved(run)
        assertEquals(2, told, "the open vault is told")
        assertEquals(Told(), note.told(), "the answer counts")
        assertNull(store.read(), "nothing is kept at rest")
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"
        const val ORIGIN = "https://vault.example.com"
    }
}
