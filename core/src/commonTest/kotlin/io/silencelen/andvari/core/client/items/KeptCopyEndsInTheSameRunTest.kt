package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A copy out of a kept vault that ends that kept copy itself (past its date, kept only for a change of
 * the person's that this copy now carries): the files left out of its copies are said by that same run's answer, though
 * the held copy goes in that run. Only names an older engine has too are read here: it compiles on that engine as
 * well, and it holds there too, where the run counted its files in the run itself.
 */
class KeptCopyEndsInTheSameRunTest {
    @Test
    fun aCopyThatEndsItsKeptVault_stillSaysTheFileLeftOut() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val gone = AttachmentRef(r.id(), "bank.txt", 10, Bytes.toB64(r.crypto.randomBytes(32)))
        KeptCopyEndingRig.keptPastItsDate(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Bank", listOf(gone))))
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertTrue(r.engine.heldVaults().isEmpty(), "bed: the run ended the kept copy itself, once nothing kept it past its date")
        assertEquals(2 to 1, report.copied to report.filesLeftOut, "Router and Bank copied, and Bank's file, which the server no longer hands over, said by this run")
    }
}

/**
 * The bed of [KeptCopyEndsInTheSameRunTest] (HeldCopyExpiryKeepsUnsavedTest's): a kept vault past its date, kept only for
 * a change of the person's parked with it.
 */
internal object KeptCopyEndingRig {
    /**
     * A shared vault serving Router and [others]; one edit of Router waits with no answer, then its push is denied and the
     * same sync says the person was removed, so the edit is parked with the held copy; then the clock passes the date, and
     * the held copy stays only for that edit, with nothing of it copied yet. [router] is Router's id, so a case can fix
     * the order a copy takes the logins in.
     */
    fun keptPastItsDate(r: ItemRig, others: List<KeptCopyDamagedFileRig.Login>, router: String = r.id()) = runBlocking {
        val rows = listOf(r.itemRow(router, r.shared, r.sharedKey, r.doc.copy(name = "Router"))) +
            others.map { r.itemRow(it.id, r.shared, r.sharedKey, r.doc.copy(name = it.name, attachments = it.files)) }
        r.openShared(items = rows)
        r.server.offline = true
        assertEquals(Written.QUEUED, r.engine.save(router, r.doc.copy(name = "Router (edited)"), vaultId = r.shared).ok().outcome)
        r.server.offline = false
        r.server.denyVaults.add(r.shared)
        r.keys.onServed = { report -> if (r.shared in report.lostAccess) r.keys.depart(r.shared, VaultDeparture.REMOVED, keepKey = true) }
        r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(r.shared)))
        r.engine.sync()
        assertEquals(1, r.engine.heldVaults().single().parkedCount, "bed: the edit is parked with the held copy")
        r.now += ItemEngine.HOLDING_MS + 1
        r.engine.sync()
        assertEquals(1 + others.size, r.engine.heldVaults().single().itemCount, "bed: past its date, kept for the parked edit, nothing copied yet")
    }
}
