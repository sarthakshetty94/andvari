package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.KeptCopyNoticeRig
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What a copy out of a kept vault says, by the counts it keeps ([HeldRescue.filesUnopenable], [HeldRescue.heldBack],
 * [HeldRescue.ended]) and their lines. It compiles only where these names exist: an older engine lacks them.
 */
class KeptCopyToldCountsTest {
    private val k = KeptCopyDamagedFileRig

    private fun line(report: HeldRescue) =
        ContentCopy.copiedOutOfHeld(report.copied, report.filesLeftOut, report.filesUnopenable, report.heldBack, report.ended)

    @Test
    fun aDamagedFile_isCountedByItself_andSaidAsOneThatCouldntBeOpened() = runBlocking<Unit> {
        val r = ItemRig()
        k.keep(r, k.damagedFirst(r))
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(1 to 0, report.filesUnopenable to report.filesLeftOut, "counted as one that couldn't be opened, never as one not sent")
        val line = line(report)
        assertTrue(line.contains(CopyKey.FILES_UNOPENABLE_ONE.fill(emptyList())), "told: $line")
        assertFalse(line.contains(CopyKey.FILES_NOT_HANDED_OVER_ONE.fill(emptyList())), "never as the server's refusal: $line")
    }

    @Test
    fun aFileThatComesCutOnce_isNeverSaidAsDamaged() = runBlocking<Unit> {
        val r = ItemRig()
        val lease = k.storedFile(r, "lease.pdf", 3)
        var answers = 0
        r.server.refuseDownload = { id -> if (id == lease.id && answers++ == 0) 0 to ItemTransport.ATTACHMENT_SIZE_MISMATCH else null }
        k.keep(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Lease", listOf(lease))))
        assertEquals(0, r.engine.rescueHeldToPersonal(r.shared).ok().filesUnopenable, "nothing is said as damaged")
    }

    @Test
    fun aLoginHeldBack_isSaidByItsName_atEveryPress() = runBlocking<Unit> {
        val r = ItemRig()
        k.keep(r, k.fileFirst(r))
        r.server.uploadRefuseWith = 413 to "attachment_too_large"
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(listOf("Bank"), report.heldBack, "held back, by its name")
        val line = line(report)
        assertTrue(line.contains("Bank"), "told by its name: $line")
        assertEquals(listOf("Bank"), r.engine.rescueHeldToPersonal(r.shared).ok().heldBack, "and again at the next press")
    }

    @Test
    fun aDamagedFile_isSaidAtTheNextPressThatEnds_evenWhereALaterLoginStoppedTheRun() = runBlocking<Unit> {
        // Bank's damaged file, then Mail's download answering 503; the two fixed ids swapped, so in one run Bank is first.
        for (swap in listOf(false, true)) {
            val r = ItemRig()
            val ids = if (swap) k.FIXED_IDS.take(2).reversed() else k.FIXED_IDS.take(2)
            val mail = k.storedFile(r, "mail.txt", 2)
            val broken = AttachmentRef(r.id(), "bank.txt", 10, Bytes.toB64(ByteArray(7) { 1 }))
            k.keep(r, k.bankThenMail(ids, broken, mail))
            r.server.refuseDownload = { id -> if (id == mail.id) 503 to "unavailable" else null }
            assertTrue(r.engine.rescueHeldToPersonal(r.shared) is ItemResult.Failed, "Mail's 503 stops the run ($swap)")
            val later = r.restarted()
            assertTrue(later.rescueHeldToPersonal(r.shared) is ItemResult.Failed, "and the next press, after a restart ($swap)")
            r.server.refuseDownload = null
            val report = later.rescueHeldToPersonal(r.shared).ok()
            assertEquals(1 to 1, report.copied to report.filesUnopenable, "Bank's damaged file, left out by an earlier press, is said now ($swap)")
            val line = line(report)
            assertTrue(line.contains(CopyKey.FILES_UNOPENABLE_ONE.fill(emptyList())), "told as one that couldn't be opened ($swap): $line")
            assertEquals(0, later.rescueHeldToPersonal(r.shared).ok().filesUnopenable, "and said once ($swap)")
        }
    }

    @Test
    fun aBodyThatFailsItsChecksOnEveryFetch_isCountedAsOneThatCouldntBeOpened() = runBlocking<Unit> {
        val r = ItemRig()
        val logins = k.fileFirst(r)
        k.keep(r, logins)
        val bankFile = logins.first().files.single()
        r.server.refuseDownload = { id -> if (id == bankFile.id) 0 to ItemTransport.ATTACHMENT_SIZE_MISMATCH else null }
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(1 to 0, report.filesUnopenable to report.filesLeftOut, "counted as one that couldn't be opened, after three fetches")
    }

    @Test
    fun everyLoginHeldBack_isSaidByItsName() = runBlocking<Unit> {
        val r = ItemRig()
        val bank = k.storedFile(r, "bank.txt", 1)
        val mail = k.storedFile(r, "mail.txt", 2)
        k.keep(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Bank", listOf(bank)), KeptCopyDamagedFileRig.Login(r.id(), "Mail", listOf(mail)), KeptCopyDamagedFileRig.Login(r.id(), "Shop", emptyList())))
        r.server.uploadRefuseWith = 413 to "attachment_too_large"
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(setOf("Bank", "Mail"), report.heldBack.toSet(), "both held back, by name")
        val line = line(report)
        assertTrue(line.contains("Bank") && line.contains("Mail"), "each said by its name: $line")
        assertTrue(line.startsWith(CopyKey.COPIED_OUT_OF_HELD_ONE.fill(emptyList())), "after the one login copied: $line")
    }

    @Test
    fun whenEveryLoginLeftIsHeldBack_noCountOfNoneLeadsTheLine() = runBlocking<Unit> {
        val r = ItemRig()
        k.keep(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Bank", listOf(k.storedFile(r, "bank.txt", 1)))))
        r.server.uploadRefuseWith = 413 to "attachment_too_large"
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertEquals(0, report.copied, "nothing copied")
        val line = line(report)
        assertFalse(line.contains(CopyKey.COPIED_OUT_OF_HELD_MANY.fill(listOf("0"))), "no count of none leads: $line")
        assertTrue(line.contains("Bank"), "the login held back is named: $line")
    }

    @Test
    fun aLoginHeldBackWithNoName_readsAsOneWithNoName() = runBlocking<Unit> {
        val r = ItemRig()
        k.keep(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "", listOf(k.storedFile(r, "a.txt", 1))), KeptCopyDamagedFileRig.Login(r.id(), "Mail", emptyList())))
        r.server.uploadRefuseWith = 413 to "attachment_too_large"
        val line = line(r.engine.rescueHeldToPersonal(r.shared).ok())
        assertTrue(line.contains("an item with no name"), "a blank name reads as one with no name: $line")
        assertFalse(line.contains(Char(0x201C).toString() + Char(0x201D)), "never as empty quotes: $line")
    }

    @Test
    fun aLoginWhoseRowIsRejectedForGood_isSaidByItsName() = runBlocking<Unit> {
        val r = ItemRig()
        k.keep(r, k.fileFirst(r))
        r.server.rejectIf = { m -> if (k.isCopyOf(r, m, "Bank")) "item_too_large" else null }
        assertEquals(listOf("Bank"), r.engine.rescueHeldToPersonal(r.shared).ok().heldBack, "held back, by its name")
    }

    @Test
    fun aFailedPress_saysAFileThatCouldntBeOpened_once() = runBlocking<Unit> {
        // Bank's broken key, then Mail's download answering 413 at every press; the two fixed ids swapped, so both orders.
        val fileLine = CopyKey.FILES_UNOPENABLE_ONE.fill(emptyList())
        for (swap in listOf(false, true)) {
            val r = ItemRig()
            val ids = if (swap) k.FIXED_IDS.take(2).reversed() else k.FIXED_IDS.take(2)
            val mail = k.storedFile(r, "mail.txt", 2)
            val broken = AttachmentRef(r.id(), "bank.txt", 10, Bytes.toB64(ByteArray(7) { 1 }))
            k.keep(r, k.bankThenMail(ids, broken, mail))
            r.server.refuseDownload = { id -> if (id == mail.id) 413 to "attachment_too_large" else null }
            val c = KeptCopyNoticeRig.content(r)
            val notices = (1..3).map { (c.saveVaultItemsToPersonal(r.shared) as? ActionResult.Failed)?.message.orEmpty() }
            assertEquals(1, notices.count { it.contains(fileLine) }, "the failed press that copied Bank says its file couldn't be opened, and no later one ($swap): $notices")
        }
    }

    @Test
    fun aLoginHeldBack_whenItsKeptCopyEndsInTheSameRun_isSaidAsNoLongerKept() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val gone = AttachmentRef(r.id(), "bank.txt", 10, Bytes.toB64(r.crypto.randomBytes(32)))
        val shop = k.storedFile(r, "shop.txt", 3)
        KeptCopyEndingRig.keptPastItsDate(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Bank", listOf(gone)), KeptCopyDamagedFileRig.Login(r.id(), "Shop", listOf(shop))))
        r.server.uploadRefuseWith = 413 to "attachment_too_large"
        val report = r.engine.rescueHeldToPersonal(r.shared).ok()
        assertTrue(r.engine.heldVaults().isEmpty(), "bed: the run ended the kept copy itself, once nothing kept it past its date")
        assertEquals(Triple(listOf("Shop"), true, 1), Triple(report.heldBack, report.ended, report.filesLeftOut), "Shop held back as its kept copy ended, and Bank's file said")
        val quoted = Char(0x201C).toString() + "Shop" + Char(0x201D)
        val line = line(report)
        assertTrue(line.contains(CopyKey.HELD_BACK_ENDED_ONE.fill(listOf(quoted))), "said as no longer kept on this device: $line")
    }
}
