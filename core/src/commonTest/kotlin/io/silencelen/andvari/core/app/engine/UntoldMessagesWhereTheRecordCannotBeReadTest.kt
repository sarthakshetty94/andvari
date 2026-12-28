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
import kotlin.test.assertNull

/**
 * The lines a question draws of what an account's note still has to tell ([UnsavedAtLock.UntoldKind.lines] over
 * [ContentStores.untoldNamed], as every question that deletes a note draws them) carry the unseen messages' line where the
 * record of loss lines not yet seen is there but cannot be read: a host's plain read answers null for such a file, so
 * only its strict read tells it from no record. A record that is not there says nothing.
 */
class UntoldMessagesWhereTheRecordCannotBeReadTest {
    private val crypto = createCryptoProvider()

    /**
     * The record of loss lines not yet seen. Where [unreadable], it is there but cannot be read: its plain read answers
     * null, as every host's does for such a file, and its strict read throws. Otherwise it is not there.
     */
    private class LinesRecord(private val unreadable: Boolean) : FillSnapshotStore, StrictRecordStore {
        override fun write(bytes: ByteArray): Boolean = false
        override fun read(): ByteArray? = null
        override fun readOrThrow(): ByteArray? = if (unreadable) throw IllegalStateException("there, but it cannot be read") else null
        override fun delete() {}
    }

    /** The rig's storage, with [lines] in place of every record of loss lines not yet seen. */
    private class Storage(private val lines: LinesRecord, private val inner: KeptStorage = RestoredStopRig.Records()) : KeptStorage by inner {
        override fun record(name: String): FillSnapshotStore = if (name.endsWith(ContentStores.UNSHOWN_LINES)) lines else inner.record(name)
    }

    /** The keys of the lines a question draws for the note named "held-account", over a record of loss lines as [unreadable] says. */
    private fun linesOf(unreadable: Boolean): List<CopyKey> {
        val record = LinesRecord(unreadable)
        assertNull(record.read(), "rig: the plain read answers null")
        if (unreadable) assertFailsWith<IllegalStateException>("rig: the strict read fails") { record.readOrThrow() }
        else assertNull(record.readOrThrow(), "rig: the strict read finds no record")
        val stores = ContentStores(crypto, Storage(record))
        return UnsavedAtLock.UntoldKind.lines(stores.untoldNamed("held-account")).map { it.key }
    }

    @Test fun aRecordThatIsThereButCannotBeReadIsStillSaid() {
        assertEquals(
            listOf(CopyKey.UNTOLD_MESSAGES, CopyKey.UNTOLD_GOES), linesOf(unreadable = true),
            "a record of loss lines not yet seen that can't be read counts as there, so the question still says that earlier messages may not have been seen",
        )
    }

    @Test fun aRecordThatIsNotThereSaysNothing() {
        assertEquals(emptyList(), linesOf(unreadable = false), "no record and nothing noted: the question says nothing more")
    }
}
