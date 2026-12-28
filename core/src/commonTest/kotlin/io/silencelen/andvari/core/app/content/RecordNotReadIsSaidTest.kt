package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * One of the account's own records on this device can't be read: here, the second half of it is missing. It is given up, and
 * one line says so: what may not have finished, and what to check. The line gives no number, since one record can hold
 * several saves or moves.
 */
class RecordNotReadIsSaidTest {
    private val line = "andvari couldn't read some of its own records on this device, so a save, a move or a copy may not have finished. " +
        "Check your vault for your latest changes, files included, and make any missing ones again."

    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
    }

    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    /** One unlock of the same account over [s], and its vault's content. */
    private fun open(r: ItemRig, s: Stores, restarted: Boolean): EngineVaultContent {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        val account = OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
        r.server.echo = true
        r.server.journal = true
        val engine = if (restarted) r.restarted() else r.engine
        return EngineVaultContent(engine, r.crypto, Host(r), ContentKeeping(account, s.moves, s.keptSaves, s.files, s.applied, s.queue)).also { it.gate = TestOnlyOpenGate }
    }

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    /** A save with a file is kept, since the server doesn't answer. Then its record can't be read: half of it is missing. */
    private suspend fun aSavesRecordCantBeRead(r: ItemRig, s: Stores) {
        val a = open(r, s, restarted = false)
        a.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, a.addAttachment("scan.pdf", "page one".encodeToByteArray()), "bed: the file is added")
        r.server.offline = true
        a.saveLogin(null, login("Passport"), null)
        val kept = assertNotNull(s.keptSaves.bytes, "bed: the save is kept")
        a.close()
        r.server.offline = false
        s.keptSaves.write(kept.copyOf(kept.size / 2))
    }

    @Test
    fun aSavesRecordThatCantBeReadIsGivenUpAndSaid() = runBlocking<Unit> {
        val r = ItemRig()
        val s = Stores()
        aSavesRecordCantBeRead(r, s)
        val b = open(r, s, restarted = true)
        b.syncQuietly()
        assertNull(s.keptSaves.bytes, "bed: the record is given up")
        assertEquals(line, b.state.notice, "the line, word for word")
    }

    @Test
    fun twoSuchRecordsAreSaidOnce() = runBlocking<Unit> {
        val r = ItemRig()
        val s = Stores()
        aSavesRecordCantBeRead(r, s)
        s.moves.write(ByteArray(80) { 3 })
        val b = open(r, s, restarted = true)
        b.syncQuietly()
        assertNull(s.keptSaves.bytes, "bed: the saves' record is given up")
        assertNull(s.moves.bytes, "bed: and so is the moves'")
        assertEquals(line, b.state.notice, "one line for both")
    }
}
