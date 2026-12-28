package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Over the stores of the accounts' notes ([ContentStores.keeping], [ContentStores.onlyInMemory]): how the last backup
 * ended and how many changes only the app's memory holds, across what happens to an account on the device. The app follows
 * its server to a new address: both go with it, onto an address with nothing there, with a record there, or with a note
 * this run of the app holds there; and an answer that comes later still counts. A sign-out takes both, because its question
 * said them. A removal of the copy by the server's rules leaves both, and so does turning off the switch that keeps the
 * person signed in. Forgetting the server and deleting the account take the whole record. No other account and no other
 * server ever sees them.
 */
class UntoldAtAMoveTest {
    /** A record that holds nothing, with [more] behind it. */
    private fun bare(more: String = "") = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[]$more}"

    /** A record that holds one deletion a lock cut short, with [more] behind it. */
    private fun withACut(more: String = "") = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[[\"ITEM_DELETE\",0,0]]$more}"

    /** A backup whose file was handed over and that went with no answer. */
    private fun unanswered(note: UnsavedAtLock): BackupRun = note.backupBegins().also {
        note.backupHandedOver(it)
        note.backupGivenUp(it)
    }

    /** The kinds of work [note] tells as cut short. */
    private fun cuts(note: UnsavedAtLock): List<LockCutKind> = note.taken()?.cuts.orEmpty().map { it.kind }

    /** What the device keeps, and every record written there, in order: its name and its text. */
    private class Disk : KeptStorage {
        private val records = HashMap<String, FillSnapshotStore>()
        private val files = HashMap<String, InMemoryBlobs>()
        val written = ArrayList<Pair<String, String>>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) {
            val held = InMemoryFillSnapshots()
            object : FillSnapshotStore by held {
                override fun write(bytes: ByteArray): Boolean {
                    written += name to bytes.decodeToString()
                    return held.write(bytes)
                }
            }
        }
        override fun blobs(name: String): BlobStore = files.getOrPut(name) { InMemoryBlobs() }
    }

    /** One device: what it keeps, and the run of the app over it. */
    private class Device {
        val r = ItemRig(DurableCache())
        private val disk = Disk()
        var stores = ContentStores(r.crypto, disk, InMemorySaveQueue())
            private set

        /** The app ends and starts again: what its memory held is gone. */
        fun startsAgain() {
            stores = ContentStores(r.crypto, disk, InMemorySaveQueue())
        }

        private fun name(origin: String, userId: String): String = ItemCacheNames.keptPrefix(r.crypto, origin, userId) + ContentStores.UNSAVED

        private fun record(origin: String, userId: String): FillSnapshotStore = disk.record(name(origin, userId))

        /** Every text written as the account's record at [origin] since the last [forgetWrites], in order. */
        fun written(origin: String): List<String> = disk.written.filter { it.first == name(origin, r.userId) }.map { it.second }

        fun forgetWrites() = disk.written.clear()

        /** The account's record at [origin] as it lies on the device; null: none. */
        fun atRest(origin: String, userId: String = r.userId): String? = record(origin, userId).read()?.decodeToString()

        /** An earlier run of the app left [text] at [origin]. */
        fun lies(origin: String, text: String) {
            record(origin, r.userId).write(text.encodeToByteArray())
        }

        /** The account's note, as a vault open at [origin] holds it. */
        fun note(origin: String, userId: String = r.userId): UnsavedAtLock = stores.keeping(unlock(userId), origin, offlineCacheAllowed = true).unsaved

        /** What the vault open at [origin] tells of the account. */
        fun told(origin: String, userId: String = r.userId): Told = note(origin, userId).told()

        /** What a question says of the account at [origin] by kind, its vault open or not. */
        fun asked(origin: String): Set<UnsavedAtLock.UntoldKind> = stores.untoldNamed(ItemCacheNames.keptPrefix(r.crypto, origin, r.userId))

        fun holds(origin: String, userId: String = r.userId): Boolean = stores.holdsUnsaved(origin, userId)

        /** The person signs out, after the question that said what the note tells. */
        fun signsOut(origin: String, userId: String = r.userId) = stores.drop(origin, userId, CopyDeletion.SIGNED_OUT)

        /** The app follows the server to its new address, the vault closed. */
        fun moves() = assertTrue(stores.carry(FROM, TO, r.userId), "the account's records move")

        private fun unlock(userId: String): OpenedAccount {
            val seed = ByteArray(32) { 4 }
            val identity = r.crypto.boxKeypairFromSeed(seed)
            val genesis = VerifiedGenesis(GenesisFieldsRig.of(userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
            return OpenedAccount(userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
        }
    }

    // ---- the app follows its server to a new address ----

    @Test
    fun nothingLiesAtTheNewAddress_bothGoThere_andTheOldRecordIsGone() {
        val d = Device()
        val note = d.note(FROM)
        unanswered(note)
        note.onlyInMemory(2, 1)
        d.moves()
        assertNull(d.atRest(FROM), "the old address holds no record")
        assertEquals(Told(), d.told(FROM), "nothing is told of the old address")
        assertEquals(bare(",\"backup\":2,\"onlyInMemory\":[2,1]"), d.atRest(TO), "both lie at the new address")
        assertEquals(Told(BackupEnd.UNKNOWN), d.told(TO), "the backup is told there; the changes this run still holds are not")
        d.startsAgain()
        assertEquals(Told(BackupEnd.UNKNOWN, 2, 1), d.told(TO), "the next start of the app tells both there")
    }

    /** The app can end between two writes, so what the record at the new address told is in the first one made over it. */
    @Test
    fun whatTheRecordAtTheNewAddressTold_isInTheFirstWriteMadeOverIt() {
        val d = Device()
        d.lies(FROM, withACut())
        d.lies(TO, bare(",\"backup\":2,\"onlyInMemory\":[5,6]"))
        d.forgetWrites()
        d.moves()
        assertEquals(withACut(",\"backup\":2,\"onlyInMemory\":[5,6]"), d.written(TO).firstOrNull(), "the first write at the new address holds both")
        assertEquals(Told(BackupEnd.UNKNOWN, 5, 6), d.told(TO), "both are told there")
    }

    /** What moves, what lies at the new address, what lies there after the move, and what is told of it. */
    private class Onto(val moving: String?, val there: String, val after: String, val told: Told)

    /**
     * A record lies at the new address: the backup that moves takes the place of the one there, and where none moves the one
     * there stays; the numbers are added, each to its own kind. The same whether the record there holds only these two or
     * work a lock cut short beside them, and where nothing at all moves the record there stays as it was.
     */
    @Test
    fun aRecordLiesAtTheNewAddress_theMovingBackupStands_anEmptyPlaceIsFilled_andTheNumbersAreAdded() {
        val moves = listOf(
            Onto(",\"backup\":2", ",\"backup\":1", ",\"backup\":2", Told(BackupEnd.UNKNOWN)),
            Onto(",\"backup\":1", ",\"backup\":2", ",\"backup\":1", Told(BackupEnd.NOT_SAVED)),
            Onto(",\"backup\":1", "", ",\"backup\":1", Told(BackupEnd.NOT_SAVED)),
            Onto(",\"onlyInMemory\":[2,1]", ",\"backup\":1", ",\"backup\":1,\"onlyInMemory\":[2,1]", Told(BackupEnd.NOT_SAVED, 2, 1)),
            Onto(",\"backup\":2,\"onlyInMemory\":[2,1]", ",\"onlyInMemory\":[5,6]", ",\"backup\":2,\"onlyInMemory\":[7,7]", Told(BackupEnd.UNKNOWN, 7, 7)),
            Onto(",\"onlyInMemory\":[2,1]", ",\"backup\":1,\"onlyInMemory\":[5,6]", ",\"backup\":1,\"onlyInMemory\":[7,7]", Told(BackupEnd.NOT_SAVED, 7, 7)),
            Onto(",\"backup\":2,\"onlyInMemory\":[2,1]", ",\"backup\":1,\"onlyInMemory\":[5,6]", ",\"backup\":2,\"onlyInMemory\":[7,7]", Told(BackupEnd.UNKNOWN, 7, 7)),
            Onto(null, ",\"backup\":1,\"onlyInMemory\":[5,6]", ",\"backup\":1,\"onlyInMemory\":[5,6]", Told(BackupEnd.NOT_SAVED, 5, 6)),
        )
        for (cut in listOf(false, true)) for (move in moves) {
            fun lying(more: String) = if (cut) withACut(more) else bare(more)
            val scene = "moving ${move.moving} onto ${lying(move.there)}"
            val d = Device()
            move.moving?.let { d.lies(FROM, bare(it)) }
            d.lies(TO, lying(move.there))
            d.moves()
            assertNull(d.atRest(FROM), "$scene: the old address holds no record")
            assertEquals(lying(move.after), d.atRest(TO), "$scene: what lies at the new address")
            assertEquals(move.told, d.told(TO), "$scene: what is told there")
            d.startsAgain()
            assertEquals(move.told, d.told(TO), "$scene: what the next start of the app tells there")
        }
    }

    /** This run of the app holds a note at the new address already, with work a lock cut short in it or not. */
    @Test
    fun thisRunHoldsANoteAtTheNewAddress_theMovingBackupStands_andTheNumbersAreAdded() {
        for (cut in listOf(false, true)) {
            fun lying(more: String) = if (cut) withACut(more) else bare(more)
            val d = Device()
            val there = d.note(TO)
            if (cut) there.cut(LockCutKind.ITEM_DELETE, "Bank")
            there.backupGivenUp(there.backupBegins())
            there.onlyInMemory(5, 6)
            val note = d.note(FROM)
            val run = unanswered(note)
            note.onlyInMemory(2, 1)
            d.moves()
            assertNull(d.atRest(FROM), "work cut short there $cut: the old address holds no record")
            assertEquals(lying(",\"backup\":2,\"onlyInMemory\":[7,7]"), d.atRest(TO), "work cut short there $cut: what lies at the new address")
            assertEquals(Told(BackupEnd.UNKNOWN), d.told(TO), "work cut short there $cut: the moving backup is told")

            run.notes.backupSaved(run)
            assertEquals(Told(), d.told(TO), "work cut short there $cut: the late answer, saved, ends the line")
            assertEquals(lying(",\"onlyInMemory\":[7,7]"), d.atRest(TO), "work cut short there $cut: the numbers stay")
            val work: List<LockCutKind> = if (cut) listOf(LockCutKind.ITEM_DELETE) else emptyList()
            assertEquals(work, cuts(d.note(TO)), "work cut short there $cut: it is still told")
        }
    }

    @Test
    fun thisRunHoldsANoteAtTheNewAddress_andNoBackupMoves_theOneThereStays() {
        val d = Device()
        val there = d.note(TO)
        there.cut(LockCutKind.ITEM_DELETE, "Bank")
        val run = unanswered(there)
        d.note(FROM).onlyInMemory(2, 1)
        d.moves()
        assertEquals(withACut(",\"backup\":2,\"onlyInMemory\":[2,1]"), d.atRest(TO), "the backup of the new address stays, the numbers come")
        assertEquals(Told(BackupEnd.UNKNOWN), d.told(TO), "it is still told")
        run.notes.backupSaved(run)
        assertEquals(Told(), d.told(TO), "its own late answer still ends its line")
    }

    /** The answer comes after the move: it counts at the new address, and the vault open there is told of it. */
    @Test
    fun aLateAnswerForTheBackupOfBeforeTheMove_countsAtTheNewAddress() {
        val d = Device()
        val run = unanswered(d.note(FROM))
        d.moves()
        val open = d.note(TO)
        var told = 0
        open.untoldChanged = { told++ }
        assertEquals(Told(BackupEnd.UNKNOWN), open.told(), "the vault open at the new address tells the backup")
        run.notes.backupNotSaved(run)
        assertEquals(Told(BackupEnd.NOT_SAVED), open.told(), "the answer changes its line")
        assertEquals(bare(",\"backup\":1"), d.atRest(TO), "and its record")
        assertEquals(1, told, "the open vault is told of it")
        run.notes.backupSaved(run)
        assertEquals(Told(), open.told(), "saved: its line goes")
        assertNull(d.atRest(TO), "and its record")
        assertNull(d.atRest(FROM), "nothing is written at the old address")
        assertEquals(2, told, "the open vault is told of it")
    }

    /**
     * As above where a record lies at the new address with work a lock cut short, left there by an earlier run of the app: the
     * vault that opens there after the move hears the answer all the same.
     */
    @Test
    fun aLateAnswerAfterAMoveOntoARecordWithWorkCutShort_endsTheLineInTheVaultOpenThere() {
        val d = Device()
        d.lies(TO, withACut())
        val run = unanswered(d.note(FROM))
        d.moves()
        val open = d.note(TO)
        assertEquals(Told(BackupEnd.UNKNOWN), open.told(), "the vault open at the new address tells the backup")
        run.notes.backupSaved(run)
        assertEquals(Told(), open.told(), "the backup was saved, so the open vault tells nothing of it")
        assertEquals(withACut(), d.atRest(TO), "nor does its record")
        assertEquals(listOf(LockCutKind.ITEM_DELETE), cuts(open), "the work cut short is still told")
    }

    /** The numbers this run of the app still holds go on as its own at the new address: an earlier run's there are told alone. */
    @Test
    fun theNumbersOfThisRunStayItsOwnAfterAMove_ontoARecordOfNumbers() {
        val d = Device()
        d.lies(TO, bare(",\"onlyInMemory\":[5,6]"))
        d.note(FROM).onlyInMemory(2, 1)
        d.moves()
        assertEquals(bare(",\"onlyInMemory\":[7,7]"), d.atRest(TO), "both lie at the new address, added")
        assertEquals(Told(null, 5, 6), d.told(TO), "this run still holds its own, so the earlier run's are told alone")
        d.stores.onlyInMemory(TO, d.r.userId, 0, 0)
        assertEquals(bare(",\"onlyInMemory\":[5,6]"), d.atRest(TO), "the server has this run's now: the earlier run's stay")
        assertEquals(Told(null, 5, 6), d.told(TO), "and are still told")
    }

    /** As above where the record at the new address also holds work a lock cut short. */
    @Test
    fun theNumbersOfThisRunStayItsOwnAfterAMove_ontoARecordWithWorkCutShort() {
        val d = Device()
        d.lies(TO, withACut(",\"onlyInMemory\":[5,6]"))
        d.note(FROM).onlyInMemory(2, 1)
        d.moves()
        assertEquals(withACut(",\"onlyInMemory\":[7,7]"), d.atRest(TO), "both lie at the new address, added")
        assertEquals(Told(null, 5, 6), d.told(TO), "this run still holds its own, so the earlier run's are told alone")
        d.stores.onlyInMemory(TO, d.r.userId, 0, 0)
        assertEquals(withACut(",\"onlyInMemory\":[5,6]"), d.atRest(TO), "the server has this run's now: the earlier run's stay")
    }

    // ---- the account's ends on this device ----

    /** A note with work cut short, a backup nobody answered for and this run's numbers; [again]: the app started again since. */
    private fun kept(d: Device, again: Boolean): BackupRun {
        val note = d.note(FROM)
        note.cut(LockCutKind.ITEM_DELETE, "Bank")
        val run = unanswered(note)
        note.onlyInMemory(2, 1)
        assertEquals(withACut(BOTH), d.atRest(FROM), "both lie at rest beside the work cut short")
        if (again) d.startsAgain()
        return run
    }

    @Test
    fun aSignOutTakesBoth_andLeavesTheRestOfTheNote() {
        for (again in listOf(false, true)) {
            val d = Device()
            val run = kept(d, again)
            d.signsOut(FROM)
            assertEquals(withACut(), d.atRest(FROM), "started again $again: both are gone, the work cut short stays")
            assertEquals(Told(), d.told(FROM), "started again $again: neither is told")
            // The answer comes after the sign-out, in the run that made the backup.
            if (!again) {
                run.notes.backupNotSaved(run)
                assertEquals(withACut(), d.atRest(FROM), "a late answer brings nothing back")
                assertEquals(Told(), d.told(FROM), "a late answer brings nothing back")
            }
            d.startsAgain()
            assertEquals(Told(), d.told(FROM), "started again $again: the next start of the app tells neither")
        }
    }

    @Test
    fun aSignOutOverANoteThatHoldsOnlyTheTwo_leavesNoRecord() {
        val d = Device()
        d.lies(FROM, bare(BOTH))
        assertTrue(d.holds(FROM), "the note holds the two")
        d.signsOut(FROM)
        assertNull(d.atRest(FROM), "nothing is left to keep")
        assertFalse(d.holds(FROM), "the note holds nothing")
    }

    @Test
    fun aRemovalOfTheCopyByTheServersRules_keepsBoth() {
        for (again in listOf(false, true)) {
            val d = Device()
            kept(d, again)
            d.stores.drop(FROM, d.r.userId, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)
            assertEquals(withACut(BOTH), d.atRest(FROM), "started again $again: both stay")
            assertTrue(d.holds(FROM), "started again $again: the note holds something, so its record is found again")
            d.stores.dropAtRest(FROM, d.r.userId)
            assertEquals(withACut(BOTH), d.atRest(FROM), "started again $again: both stay where only the copy at rest goes")
            d.startsAgain()
            assertEquals(Told(BackupEnd.UNKNOWN, 2, 1), d.told(FROM), "started again $again: the next start of the app tells both")
        }
    }

    /** The switch that keeps the person signed in goes off over a stopped copy: the person stays signed in, and both stay. */
    @Test
    fun theSwitchThatKeepsThePersonSignedInGoesOff_bothStay() {
        for (again in listOf(false, true)) {
            val d = Device()
            kept(d, again)
            d.stores.dropKeepingLines(FROM, d.r.userId, CopyDeletion.SIGNED_OUT, null)
            assertEquals(withACut(BOTH), d.atRest(FROM), "started again $again: both stay")
            assertEquals(BackupEnd.UNKNOWN, d.told(FROM).backup, "started again $again: the backup is still told")
        }
    }

    @Test
    fun forgettingTheServer_andDeletingTheAccount_takeTheWholeRecord() {
        for (why in listOf(CopyDeletion.FORGOT_SERVER, CopyDeletion.ACCOUNT_DELETED)) for (again in listOf(false, true)) {
            val d = Device()
            val run = kept(d, again)
            d.stores.drop(FROM, d.r.userId, why)
            assertNull(d.atRest(FROM), "$why, started again $again: the record is gone")
            assertEquals(Told(), d.told(FROM), "$why, started again $again: nothing is told")
            assertFalse(d.holds(FROM), "$why, started again $again: nothing is held")
            if (!again) {
                run.notes.backupNotSaved(run)
                assertNull(d.atRest(FROM), "$why: a late answer writes nothing back")
            }
        }
    }

    // ---- who sees them ----

    /** A note is found again for either of the two alone, told already or not; with neither there is nothing to find. */
    @Test
    fun aNoteWithEitherOfTheTwoHoldsSomething() {
        for (more in listOf(",\"backup\":1", ",\"backup\":2", ",\"onlyInMemory\":[1,0]", ",\"onlyInMemory\":[0,1]")) {
            val d = Device()
            d.lies(FROM, bare(more))
            assertTrue(d.holds(FROM), "an earlier run of the app left $more")
        }
        val d = Device()
        assertFalse(d.holds(FROM), "nothing is kept")
        val run = d.note(FROM).backupBegins()
        assertTrue(d.holds(FROM), "a backup is being made")
        run.notes.backupKnown(run)
        assertFalse(d.holds(FROM), "the person knows how it ended")
        d.stores.onlyInMemory(FROM, d.r.userId, 0, 1)
        assertTrue(d.holds(FROM), "this run holds a deletion that waits")
        d.stores.onlyInMemory(FROM, d.r.userId, 0, 0)
        assertFalse(d.holds(FROM), "nothing waits anymore")
    }

    @Test
    fun anotherAccountAtTheSameServer_andTheSameOneAtAnother_neverSeeThem() {
        for (again in listOf(false, true)) {
            val d = Device()
            kept(d, again)
            assertEquals(Told(), d.told(FROM, OTHER_USER), "started again $again: another account at the same server is told nothing")
            assertEquals(Told(), d.note(FROM, OTHER_USER).told(), "started again $again: nor in its open vault")
            assertFalse(d.holds(FROM, OTHER_USER), "started again $again: nothing is held for it")
            assertNull(d.atRest(FROM, OTHER_USER), "started again $again: no record lies there for it")
            assertEquals(Told(), d.told(TO), "started again $again: the same account at another server is told nothing")
            assertEquals(BackupEnd.UNKNOWN, d.told(FROM).backup, "started again $again: the account itself is still told")
        }
    }

    /** The other account signs out: the first one's two stay as they are. */
    @Test
    fun anotherAccountsSignOut_leavesThemAsTheyAre() {
        val d = Device()
        kept(d, again = false)
        d.note(FROM, OTHER_USER).onlyInMemory(9, 9)
        d.signsOut(FROM, OTHER_USER)
        assertNull(d.atRest(FROM, OTHER_USER), "the other account's record is gone")
        assertEquals(withACut(BOTH), d.atRest(FROM), "the first account's lies as it was")
        assertEquals(BackupEnd.UNKNOWN, d.told(FROM).backup, "and is still told")
    }

    @Test
    fun whatIsTold_isReadWithNoVaultOpen_andReadingChangesNothing() {
        val d = Device()
        d.lies(FROM, withACut(",\"backup\":1,\"onlyInMemory\":[2,1]"))
        val kinds = setOf(UnsavedAtLock.UntoldKind.BACKUP_NOT_SAVED, UnsavedAtLock.UntoldKind.DELETION, UnsavedAtLock.UntoldKind.HELD_IN_MEMORY)
        repeat(2) { assertEquals(kinds, d.asked(FROM), "read ${it + 1}: a question says both, with no vault open") }
        assertEquals(withACut(",\"backup\":1,\"onlyInMemory\":[2,1]"), d.atRest(FROM), "the record lies as it was")
        val open = d.note(FROM)
        assertEquals(Told(BackupEnd.NOT_SAVED, 2, 1), open.told(), "the vault that opens next tells both")
        assertEquals(listOf(LockCutKind.ITEM_DELETE), cuts(open), "and the work cut short")
    }

    /** The numbers are taken with no vault open too, as after a lock: at rest at once, and told by the next start alone. */
    @Test
    fun theNumbersAreTakenWithNoVaultOpen() {
        val d = Device()
        d.stores.onlyInMemory(FROM, d.r.userId, 3, 0)
        assertEquals(bare(",\"onlyInMemory\":[3,0]"), assertNotNull(d.atRest(FROM), "a record is there"), "at rest as the call returns")
        assertEquals(Told(), d.told(FROM), "this run still holds them, so nothing is told")
        d.startsAgain()
        assertEquals(Told(null, 3, 0), d.told(FROM), "the next start of the app tells them")
    }

    private companion object {
        const val FROM = "https://vault.example.com"
        const val TO = "https://moved.example.com"
        const val OTHER_USER = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"

        /** The two as [kept] leaves them at rest. */
        const val BOTH = ",\"backup\":2,\"onlyInMemory\":[2,1]"
    }
}
