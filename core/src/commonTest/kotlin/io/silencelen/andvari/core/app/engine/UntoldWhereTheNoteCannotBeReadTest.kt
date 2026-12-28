package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.StrictRecordStore
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The lines a question draws of what an account's note still has to tell ([UnsavedAtLock.UntoldKind.lines] over
 * [ContentStores.untoldNamed], as every question that deletes a note draws them) where no holder of the note is in memory
 * and the note's own record is there but cannot be read, or holds bytes that do not read as a note: the question says
 * that andvari can't tell, then its closing line, never nothing. A host's plain read answers null for a file it could not
 * read, so only the strict read tells such a record from none. A record that is not there says nothing, and one that
 * reads is said by its kinds.
 */
class UntoldWhereTheNoteCannotBeReadTest {
    private val crypto = createCryptoProvider()

    /** The key of the line that says andvari can't tell what the note holds. */
    private val cantTell: CopyKey? = CopyKey.entries.firstOrNull { it.name == "UNTOLD_UNKNOWN" }

    /**
     * The note's own record. Where [unreadable], it is there but cannot be read: its plain read answers null, as every
     * host's does for such a file, and its strict read throws. Otherwise both reads answer [bytes] (null: not there).
     */
    private class NoteRecord(private val unreadable: Boolean, private val bytes: ByteArray? = null) : FillSnapshotStore, StrictRecordStore {
        override fun write(bytes: ByteArray): Boolean = false
        override fun read(): ByteArray? = if (unreadable) null else bytes
        override fun readOrThrow(): ByteArray? = if (unreadable) throw IllegalStateException("there, but it cannot be read") else bytes
        override fun delete() {}
    }

    /** The rig's storage, with [note] in place of every note's own record. */
    private class Storage(private val note: NoteRecord, private val inner: KeptStorage = RestoredStopRig.Records()) : KeptStorage by inner {
        override fun record(name: String): FillSnapshotStore = if (name.endsWith(ContentStores.UNSAVED)) note else inner.record(name)
    }

    /** The keys of the lines a question draws for the note named "held-account", of which no holder is in memory. */
    private fun linesOver(note: NoteRecord): List<CopyKey> =
        UnsavedAtLock.UntoldKind.lines(ContentStores(crypto, Storage(note)).untoldNamed("held-account")).map { it.key }

    @Test fun aNoteThatIsThereButCannotBeReadIsSaidAsCantTell() {
        val note = NoteRecord(unreadable = true)
        assertNull(note.read(), "rig: the plain read answers null")
        assertFailsWith<IllegalStateException>("rig: the strict read fails") { note.readOrThrow() }
        val lines = linesOver(note)
        assertEquals(CopyKey.UNTOLD_GOES, lines.lastOrNull(), "a note that is there and can't be read is never nothing: the question still says its lines")
        val key = assertNotNull(cantTell, "a line says that andvari can't tell what the note holds")
        assertEquals(listOf(key, CopyKey.UNTOLD_GOES), lines, "the line that andvari can't tell, then the closing line")
    }

    @Test fun aNoteWhoseBytesDoNotReadAsANoteIsSaidAsCantTell() {
        val bytes = "not a note".encodeToByteArray()
        val note = NoteRecord(unreadable = false, bytes = bytes)
        assertNotNull(note.readOrThrow(), "rig: the record is there and its bytes are read")
        assertNull(UnsavedAtLock.decode(bytes), "rig: they do not read as a note")
        val lines = linesOver(note)
        assertEquals(CopyKey.UNTOLD_GOES, lines.lastOrNull(), "a note whose bytes don't read is never nothing: the question still says its lines")
        val key = assertNotNull(cantTell, "a line says that andvari can't tell what the note holds")
        assertEquals(listOf(key, CopyKey.UNTOLD_GOES), lines, "the line that andvari can't tell, then the closing line")
    }

    @Test fun aNoteThatReadsIsSaidByItsKinds() {
        val bytes = UnsavedAtLock.encode(UnsavedAtLock.AtRest(1, 0, 0, emptyList()))
        assertEquals(
            listOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_GOES), linesOver(NoteRecord(unreadable = false, bytes = bytes)),
            "a note that holds a save not kept says that changes weren't saved, then the closing line",
        )
    }

    @Test fun aNoteThatIsNotThereSaysNothing() {
        assertEquals(emptyList(), linesOver(NoteRecord(unreadable = false)), "no record and nothing noted: the question says nothing more")
    }
}
