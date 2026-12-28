package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.KeptCopyNoticeRig
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Copying a kept vault out to the personal vault, where an answer is not the server's own word that a file is gone: a
 * download refused with any other code stops the press, and the login it stopped at is copied last at the next press,
 * with its file; and a press in which the vault comes back, and that then fails, still says the file a login it copied
 * left out. Only names an older engine has too are read here, so this file compiles on it as well.
 */
class KeptCopyRefusalAndReturnTest {
    private val k = KeptCopyDamagedFileRig

    @Test
    fun aDownloadRefusedWithAnotherCode_stopsThePress_andItsLoginIsCopiedLastWithItsFile() = runBlocking<Unit> {
        val r = ItemRig()
        val logins = k.fixed(r, 0)
        k.keep(r, logins)
        val bankFile = logins.first().files.single()
        // Refused 403 with a code that is not the server's own for a grant or a file that is gone, as something in front of
        // the server can answer.
        r.server.refuseDownload = { id -> if (id == bankFile.id) 403 to "forbidden" else null }
        val first = r.engine.rescueHeldToPersonal(r.shared)
        r.server.refuseDownload = null
        val second = r.engine.rescueHeldToPersonal(r.shared)
        assertTrue(first is ItemResult.Failed, "the press stops at Bank, and Bank's file is never left out: $first")
        assertEquals(listOf("bank.txt"), k.copiesSent(r)["Bank"], "the next press copies Bank with its file: $second")
        assertEquals("Bank", copiesInOrder(r).last(), "Bank, at which the first press stopped, is copied last")
        assertEquals(0, second.ok().filesLeftOut, "and no file is said as left out")
    }

    @Test
    fun aPressInWhichTheKeptVaultComesBack_andThatThenFails_stillSaysTheFile() = runBlocking<Unit> {
        val fileLine = CopyKey.FILES_NOT_HANDED_OVER_ONE.fill(emptyList())
        // Router, Bank and Mail take every order in turn (the three fixed ids in every order).
        for (order in k.ORDERS) {
            val r = ItemRig(DurableCache())
            val ids = order.map { k.FIXED_IDS[it] }
            val mail = k.storedFile(r, "mail.txt", 2)
            val gone = AttachmentRef(r.id(), "bank.txt", 10, Bytes.toB64(r.crypto.randomBytes(32)))
            KeptCopyEndingRig.keptPastItsDate(
                r,
                listOf(KeptCopyDamagedFileRig.Login(ids[1], "Bank", listOf(gone)), KeptCopyDamagedFileRig.Login(ids[2], "Mail", listOf(mail))),
                router = ids[0],
            )
            // Mail's download answers 503 at every press. The first time it is asked for once Router and Bank are copied, the
            // person is a member of the vault again, and a sync serves it again first, as one in the background can.
            var served = false
            var opened: Result<Unit>? = null
            r.server.refuseDownload = { id ->
                if (id == mail.id && !served && k.copiesSent(r).keys.containsAll(setOf("Router (edited)", "Bank"))) {
                    served = true
                    opened = runCatching { r.openShared() }
                }
                if (id == mail.id) 503 to "unavailable" else null
            }
            val c = KeptCopyNoticeRig.content(r)
            val notices = ArrayList<String>()
            while (!served && notices.size < 2) {
                notices += (c.saveVaultItemsToPersonal(r.shared) as? ActionResult.Failed)?.message.orEmpty()
            }
            assertTrue(served, "bed: the vault was served again in the middle of a press ($order)")
            assertTrue(opened?.isSuccess == true, "bed: the sync that served it again ended well ($order): $opened")
            assertTrue(r.engine.heldVaults().isEmpty(), "bed: the kept copy went when the vault came back ($order)")
            assertEquals(1, notices.count { it.contains(fileLine) }, "one failed press says Bank's file, the press in which the vault came back too ($order): $notices")
        }
    }

    /** The names of the copies the personal vault was sent, in the order they were sent. */
    private fun copiesInOrder(r: ItemRig): List<String> =
        r.server.pushes.flatten().filter { it.op == MutationOp.PUT && it.vaultId == r.personal }.map { r.pushedDoc(it).name }
}
