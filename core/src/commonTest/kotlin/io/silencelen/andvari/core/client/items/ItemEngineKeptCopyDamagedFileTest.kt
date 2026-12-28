package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Copying a kept vault out to the personal vault: one login never keeps the others from being copied. A file that
 * can't be opened is left out of its copy, after three fetches where its body fails its checks; a file that comes cut
 * once is fetched again; a login the server won't take as it is (its file's upload or its row) stays behind alone, and
 * stays in what the progress counts to; a failure that may pass never drops a file, and the login it stopped at goes
 * last at every later press, after a restart too, the one that stopped last at the very end; a file left out of a copy
 * is said at the next press that ends, even where a later login stopped the run; and a failure for the whole account
 * still ends the run. Only names an older engine has too are read here, so this file compiles on it as well; the counts
 * and words added since are read by [KeptCopyToldCountsTest].
 */
class ItemEngineKeptCopyDamagedFileTest {
    private val k = KeptCopyDamagedFileRig

    @Test
    fun aDamagedFile_isLeftOut_andTheLoginsAfterItAreCopied() = runBlocking<Unit> {
        val r = ItemRig()
        k.keep(r, k.damagedFirst(r))
        val result = r.engine.rescueHeldToPersonal(r.shared)
        assertTrue(result is ItemResult.Ok, "one damaged file does not stop the copy: $result")
        val report = result.ok()
        assertEquals(3, report.copied, "every login is copied, the damaged file's login too")
        assertEquals(0, report.filesLeftOut, "the damaged file is never said as one the server no longer sends")
        assertEquals(mapOf("Bank" to emptyList<String>(), "Mail" to listOf("mail.txt"), "Shop" to emptyList<String>()), k.copiesSent(r))
        assertEquals(0, r.engine.heldVaults().single().itemCount, "nothing is left to copy")
    }

    @Test
    fun aFileThatComesCutOnce_isFetchedAgain_andItsCopyHoldsIt() = runBlocking<Unit> {
        val r = ItemRig()
        val lease = k.storedFile(r, "lease.pdf", 3)
        var answers = 0
        r.server.refuseDownload = { id -> if (id == lease.id && answers++ == 0) 0 to ItemTransport.ATTACHMENT_SIZE_MISMATCH else null }
        k.keep(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Lease", listOf(lease)), KeptCopyDamagedFileRig.Login(r.id(), "Mail", emptyList())))
        val result = r.engine.rescueHeldToPersonal(r.shared)
        assertTrue(result is ItemResult.Ok, "a body cut once is fetched again, never a stop: $result")
        assertEquals(2, result.ok().copied, "both logins are copied")
        assertEquals(listOf("lease.pdf"), k.copiesSent(r)["Lease"], "and the copy holds the file")
        assertEquals(2, answers, "fetched once more, and only once")
    }

    @Test
    fun aLoginTheServerWontTakeAsItIs_staysBehindAlone_andTheOthersAreCopied() = runBlocking<Unit> {
        val r = ItemRig()
        k.keep(r, k.fileFirst(r))
        r.server.uploadRefuseWith = 413 to "attachment_too_large"
        val result = r.engine.rescueHeldToPersonal(r.shared)
        assertTrue(result is ItemResult.Ok, "a file refused for good holds back only its own login: $result")
        assertEquals(2, result.ok().copied, "the two other logins are copied")
        assertEquals(setOf("Mail", "Shop"), k.copiesSent(r).keys, "and no copy is made without the file")
        assertEquals(1, r.engine.heldVaults().single().itemCount, "the login held back is not saved, and still to copy")
        r.server.uploadRefuseWith = null
        assertEquals(1, r.engine.rescueHeldToPersonal(r.shared).ok().copied, "a later press copies it")
        assertEquals(listOf("bank.txt"), k.copiesSent(r)["Bank"], "whole")
    }

    @Test
    fun aFullPersonalVault_stillEndsTheRun_andNothingCountsAsSaved() = runBlocking<Unit> {
        val r = ItemRig()
        k.keep(r, k.allWithFiles(r))
        r.server.uploadRefuseWith = 413 to ConflictCopyFiles.QUOTA_EXCEEDED
        val why = r.engine.rescueHeldToPersonal(r.shared).failure()
        assertTrue(why is ItemFailure.Refused && why.code == ConflictCopyFiles.QUOTA_EXCEEDED, "a full personal vault ends the run, told: $why")
        assertTrue(k.copiesSent(r).isEmpty(), "nothing is copied")
        assertEquals(3, r.engine.heldVaults().single().itemCount, "and nothing counts as saved")
        r.server.uploadRefuseWith = null
        assertEquals(3, r.engine.rescueHeldToPersonal(r.shared).ok().copied, "once there is room, every login is copied")
    }

    @Test
    fun aFailureThatMayPass_neverDropsTheFile_andTheNextPressCopiesTheOthers_afterARestartToo() = runBlocking<Unit> {
        // The login whose file fails takes each of the three places in turn: whatever order the copy takes, one is first.
        for (place in 0..2) {
            val r = ItemRig()
            val logins = k.fixed(r, place)
            k.keep(r, logins)
            val failing = logins[place]
            val file = failing.files.single()
            r.server.refuseDownload = { id -> if (id == file.id) 503 to "unavailable" else null }
            val first = r.engine.rescueHeldToPersonal(r.shared)
            assertTrue(first is ItemResult.Failed, "a 503 on one file stops the run, told, and never leaves the file out ($place): $first")
            val later = r.restarted()
            assertTrue(later.rescueHeldToPersonal(r.shared) is ItemResult.Failed, "the next press, after a restart, is told again ($place)")
            assertEquals(logins.map { it.name }.toSet() - failing.name, k.copiesSent(r).keys, "the others are copied by the next press at the latest, after a restart too ($place)")
            assertEquals(1, later.heldVaults().single().itemCount, "the login whose file did not come is still to copy ($place)")
            r.server.refuseDownload = null
            assertEquals(1, later.rescueHeldToPersonal(r.shared).ok().copied, "copied once its file comes ($place)")
            assertEquals(listOf(file.name), k.copiesSent(r)[failing.name], "and its copy holds the file ($place)")
        }
    }

    @Test
    fun aBodyThatFailsItsChecksOnEveryFetch_isFetchedThreeTimes_thenLeftOut_andEveryLoginIsCopied() = runBlocking<Unit> {
        val r = ItemRig()
        val logins = k.fileFirst(r)
        k.keep(r, logins)
        val bankFile = logins.first().files.single()
        var answers = 0
        r.server.refuseDownload = { id -> if (id == bankFile.id) { answers++; 0 to ItemTransport.ATTACHMENT_SIZE_MISMATCH } else null }
        val result = r.engine.rescueHeldToPersonal(r.shared)
        assertTrue(result is ItemResult.Ok, "a body that fails its checks three times is left out, never a stop: $result")
        assertEquals(3, result.ok().copied, "every login is copied, the one whose file did not open too")
        assertEquals(mapOf("Bank" to emptyList<String>(), "Mail" to emptyList<String>(), "Shop" to emptyList<String>()), k.copiesSent(r), "Bank's copy without its file")
        assertEquals(3, answers, "fetched three times, and only three")
        assertEquals(0, r.engine.heldVaults().single().itemCount, "nothing is left to copy")
    }

    @Test
    fun aFileUnderAWrongKey_isFetchedThreeTimes_thenLeftOut_andEveryLoginIsCopied() = runBlocking<Unit> {
        val r = ItemRig()
        val whole = k.storedFile(r, "bank.txt", 1)
        val wrong = AttachmentRef(whole.id, whole.name, whole.size, Bytes.toB64(r.crypto.randomBytes(32)))
        var answers = 0
        r.server.refuseDownload = { id ->
            if (id == whole.id) answers++
            null
        }
        k.keep(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Bank", listOf(wrong)), KeptCopyDamagedFileRig.Login(r.id(), "Mail", emptyList())))
        val result = r.engine.rescueHeldToPersonal(r.shared)
        assertTrue(result is ItemResult.Ok, "a file whose bytes never open is left out after three fetches, never a stop: $result")
        assertEquals(2, result.ok().copied, "both logins are copied")
        assertEquals(emptyList<String>(), k.copiesSent(r)["Bank"], "Bank's copy without the file")
        assertEquals(3, answers, "fetched three times, and only three")
    }

    @Test
    fun aLoginWhoseCopyRowTheServerRejectsForGood_staysBehindAlone_andTheOthersAreCopied() = runBlocking<Unit> {
        val r = ItemRig()
        k.keep(r, k.fileFirst(r))
        r.server.rejectIf = { m -> if (k.isCopyOf(r, m, "Bank")) "item_too_large" else null }
        val result = r.engine.rescueHeldToPersonal(r.shared)
        assertTrue(result is ItemResult.Ok, "a row the server will never take holds back only its own login: $result")
        assertEquals(2, result.ok().copied, "the two other logins are copied in the same press")
        assertTrue(k.copiesSent(r).keys.containsAll(setOf("Mail", "Shop")), "Mail and Shop are sent")
        assertEquals(1, r.engine.heldVaults().single().itemCount, "the login held back is not saved, and still to copy")
    }

    @Test
    fun aRowThatNamesAFileTheServerDoesNotHold_isSentOnceMore_withItsFile_underAFreshPlan() = runBlocking<Unit> {
        val r = ItemRig()
        k.keep(r, k.fileFirst(r))
        var rejected = false
        r.server.rejectIf = { m ->
            if (!rejected && k.isCopyOf(r, m, "Bank")) {
                rejected = true
                "unknown_attachment"
            } else {
                null
            }
        }
        val result = r.engine.rescueHeldToPersonal(r.shared)
        assertTrue(result is ItemResult.Ok, "sent once more, every file with it, and copied in the same press: $result")
        assertEquals(3, result.ok().copied, "every login is copied")
        assertEquals(listOf("bank.txt"), k.copiesSent(r)["Bank"], "Bank's copy holds its file")
        // Under a fresh plan: the row sent again names another file id than the row the server rejected.
        val bankRows = r.server.pushes.flatten().filter { k.isCopyOf(r, it, "Bank") }
        assertEquals(2, bankRows.size, "Bank's row is sent twice, the rejected one and the one sent again")
        val fileIds = bankRows.map { m -> r.pushedDoc(m).attachments.single().id }
        assertTrue(fileIds[0] != fileIds[1], "the second under a fresh plan, with a new file id: $fileIds")
    }

    @Test
    fun aFileLeftOutOfACopy_isSaidAtTheNextPressThatEnds_evenWhereALaterLoginStoppedTheRun() = runBlocking<Unit> {
        // Bank's file the server no longer hands over (403), Mail's download answering 503; the two fixed ids swapped, so
        // in one of the two runs Bank comes first.
        for (swap in listOf(false, true)) {
            val r = ItemRig()
            val ids = if (swap) k.FIXED_IDS.take(2).reversed() else k.FIXED_IDS.take(2)
            val mail = k.storedFile(r, "mail.txt", 2)
            val gone = AttachmentRef(r.id(), "bank.txt", 10, Bytes.toB64(r.crypto.randomBytes(32)))
            k.keep(r, k.bankThenMail(ids, gone, mail))
            r.server.refuseDownload = { id -> if (id == mail.id) 503 to "unavailable" else null }
            val first = r.engine.rescueHeldToPersonal(r.shared)
            val later = r.restarted()
            val second = later.rescueHeldToPersonal(r.shared)
            r.server.refuseDownload = null
            val report = later.rescueHeldToPersonal(r.shared).ok()
            // The claim first, then its beds: where no press is ever stopped, this case fails at the claim.
            assertEquals(1 to 1, report.copied to report.filesLeftOut, "the press that ends copies Mail and says Bank's file, left out by an earlier press ($swap)")
            assertTrue(first is ItemResult.Failed, "bed: Mail's 503 stopped the first press, and its file was never left out ($swap)")
            assertTrue(second is ItemResult.Failed, "bed: and the next press, after a restart ($swap)")
            assertEquals(listOf("mail.txt"), k.copiesSent(r)["Mail"], "Mail's copy holds its file ($swap)")
        }
    }

    @Test
    fun aDownloadRefusedWithAnotherCode_stopsTheRun_andIsNeverTakenForTheCopysOwnRefusal() = runBlocking<Unit> {
        val r = ItemRig()
        val logins = k.fileFirst(r)
        k.keep(r, logins)
        val bankFile = logins.first().files.single()
        r.server.refuseDownload = { id -> if (id == bankFile.id) 413 to "attachment_too_large" else null }
        val first = r.engine.rescueHeldToPersonal(r.shared)
        assertTrue(first is ItemResult.Failed, "a download refused 413 is a stop, never a login held back or a file left out: $first")
        assertTrue(r.engine.rescueHeldToPersonal(r.shared) is ItemResult.Failed, "the next press is told again")
        assertEquals(setOf("Mail", "Shop"), k.copiesSent(r).keys, "the other logins are copied by the next press at the latest")
        assertEquals(1, r.engine.heldVaults().single().itemCount, "Bank is still to copy")
    }

    @Test
    fun aLoginHeldBack_staysInWhatTheProgressCountsTo() = runBlocking<Unit> {
        val r = ItemRig()
        k.keep(r, k.fileFirst(r))
        r.server.uploadRefuseWith = 413 to "attachment_too_large"
        var last = -1 to -1
        val result = r.engine.rescueHeldToPersonal(r.shared) { done, total -> last = done to total }
        // One claim, so a press that never holds a login back fails here, whatever order the logins take.
        assertEquals(Triple(2, 3, true), Triple(last.first, last.second, result is ItemResult.Ok), "two of three copied and the press ends: the login held back, neither copied nor named by a lock's notice, stays in what the bar counts to ($result)")
    }

    @Test
    fun aLoginThatStopsAgain_goesLastAgain_soAnotherTriedLastIsTriedAgain() = runBlocking<Unit> {
        // A's file answers 500 at every press, B's answers 503 once; the two fixed ids swapped, so in one run A comes first.
        for (swap in listOf(false, true)) {
            val r = ItemRig()
            val ids = if (swap) k.FIXED_IDS.take(2).reversed() else k.FIXED_IDS.take(2)
            val aFile = k.storedFile(r, "a.txt", 1)
            val bFile = k.storedFile(r, "b.txt", 2)
            k.keep(r, listOf(KeptCopyDamagedFileRig.Login(ids[0], "A", listOf(aFile)), KeptCopyDamagedFileRig.Login(ids[1], "B", listOf(bFile))))
            var bAnswers = 0
            r.server.refuseDownload = { id ->
                when {
                    id == aFile.id -> 500 to "internal"
                    id == bFile.id && bAnswers++ == 0 -> 503 to "unavailable"
                    else -> null
                }
            }
            repeat(4) { r.engine.rescueHeldToPersonal(r.shared) }
            assertEquals(listOf("b.txt"), k.copiesSent(r)["B"], "B, tried last after its one failure, is tried again and copied with its file by press 4 ($swap)")
            assertEquals(1, r.engine.heldVaults().single().itemCount, "A, whose file never comes, is still to copy ($swap)")
        }
    }
}

/** The kept vault the copy cases above and [KeptCopyToldCountsTest] start from. */
internal object KeptCopyDamagedFileRig {
    /** One login of the kept vault, by name, with its files. */
    class Login(val id: String, val name: String, val files: List<AttachmentRef>)

    /** Fixed ids, so a copy takes the logins in the same order at every press and in every run of these cases. */
    val FIXED_IDS = listOf("11111111-1111-4111-8111-111111111111", "22222222-2222-4222-8222-222222222222", "33333333-3333-4333-8333-333333333333")

    /** Every order of the three [FIXED_IDS], as their places: a case that gives them to three logins meets every order a copy can take. */
    val ORDERS = listOf(listOf(0, 1, 2), listOf(0, 2, 1), listOf(1, 0, 2), listOf(1, 2, 0), listOf(2, 0, 1), listOf(2, 1, 0))

    /** A file the test server holds whole, sealed under its own key. */
    fun storedFile(r: ItemRig, name: String, fill: Int): AttachmentRef {
        val key = r.crypto.randomBytes(32)
        val enc = Attachments.encrypt(r.crypto, key, ByteArray(10) { fill.toByte() })
        val fileId = r.id()
        r.server.attachments[fileId] = enc.header + enc.ciphertext
        return AttachmentRef(fileId, name, 10, Bytes.toB64(key))
    }

    /** Bank's one file has a key that is not one: seven bytes, not thirty-two. */
    fun damagedFirst(r: ItemRig): List<Login> = listOf(
        Login(r.id(), "Bank", listOf(AttachmentRef(r.id(), "bank.txt", 10, Bytes.toB64(ByteArray(7) { 1 })))),
        Login(r.id(), "Mail", listOf(storedFile(r, "mail.txt", 2))),
        Login(r.id(), "Shop", emptyList()),
    )

    /** Bank has one whole file; Mail and Shop have none. */
    fun fileFirst(r: ItemRig): List<Login> =
        listOf(Login(r.id(), "Bank", listOf(storedFile(r, "bank.txt", 1))), Login(r.id(), "Mail", emptyList()), Login(r.id(), "Shop", emptyList()))

    /** Each login has one whole file. */
    fun allWithFiles(r: ItemRig): List<Login> =
        listOf("Bank", "Mail", "Shop").mapIndexed { n, name -> Login(r.id(), name, listOf(storedFile(r, name.lowercase() + ".txt", n + 1))) }

    /** Bank, Mail and Shop under [FIXED_IDS]; only the one at [place] has a file, whole. */
    fun fixed(r: ItemRig, place: Int): List<Login> = listOf("Bank", "Mail", "Shop").mapIndexed { n, name ->
        Login(FIXED_IDS[n], name, if (n == place) listOf(storedFile(r, name.lowercase() + ".txt", n + 1)) else emptyList())
    }

    /** Bank with [bankFile] and Mail with [mail], under the two ids of [ids], in that order. */
    fun bankThenMail(ids: List<String>, bankFile: AttachmentRef, mail: AttachmentRef): List<Login> =
        listOf(Login(ids[0], "Bank", listOf(bankFile)), Login(ids[1], "Mail", listOf(mail)))

    /** Whether [m] is the copy row of the login named [name] the personal vault is sent. */
    fun isCopyOf(r: ItemRig, m: io.silencelen.andvari.core.model.wire.Mutation, name: String): Boolean =
        m.op == MutationOp.PUT && m.vaultId == r.personal && r.pushedDoc(m).name == name

    /** A shared vault holding [logins], then deleted by its owner: kept here, readable, nothing of it copied yet. */
    fun keep(r: ItemRig, logins: List<Login>) {
        r.openShared(items = logins.map { r.itemRow(it.id, r.shared, r.sharedKey, r.doc.copy(name = it.name, attachments = it.files)) })
        r.keys.onServed = { report -> if (r.shared in report.lostAccess) r.keys.depart(r.shared, VaultDeparture.DELETED, true) }
        r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(r.shared)))
        runBlocking { r.engine.sync().ok() }
        assertEquals(logins.size, r.engine.heldVaults().single().itemCount, "every login is kept, readable and still to copy")
    }

    /** The copies the personal vault was sent, by name, each with its files' names. */
    fun copiesSent(r: ItemRig) =
        r.server.pushes.flatten().filter { it.op == MutationOp.PUT && it.vaultId == r.personal }
            .associate { m -> r.pushedDoc(m).let { d -> d.name to d.attachments.map { a -> a.name } } }
}
