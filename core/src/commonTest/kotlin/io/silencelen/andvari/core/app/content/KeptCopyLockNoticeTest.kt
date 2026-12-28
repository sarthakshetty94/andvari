package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.KeptCopyDamagedFileRig
import io.silencelen.andvari.core.client.items.KeptCopyEndingRig
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The file a copy out of a kept vault left out, said by the content's notices: a lock's notice that nobody saw says it
 * again at the next opening, and once that notice is seen no later notice says it; and a press that fails after a sync
 * ran in its middle still says it, though the kept copy was past its date. Only names an older engine has too are
 * read here, so this file compiles on it as well.
 */
class KeptCopyLockNoticeTest {
    private val k = KeptCopyDamagedFileRig
    private val fileLine = CopyKey.FILES_NOT_HANDED_OVER_ONE.fill(emptyList())

    @Test
    fun aLockNoticeNobodySaw_saysTheFileAgain_andOnceSeen_noLaterNoticeDoes() = runBlocking<Unit> {
        val r = ItemRig()
        val mail = k.storedFile(r, "mail.txt", 2)
        val gone = AttachmentRef(r.id(), "bank.txt", 10, Bytes.toB64(r.crypto.randomBytes(32)))
        k.keep(r, k.bankThenMail(k.FIXED_IDS.take(2), gone, mail))
        r.server.refuseDownload = { id -> if (id == mail.id) 500 to "internal" else null }
        // Two presses on the engine itself: Bank is copied without its file whichever login comes first, and no notice
        // says it.
        repeat(2) { r.engine.rescueHeldToPersonal(r.shared) }
        // A press a lock cut short, as the account holds it for the next opening to say.
        val holder = UnsavedAtLock()
        holder.cut(LockCutKind.PERSONAL_COPY, "Shared", "Personal", 1, 2)
        val unseen = KeptCopyNoticeRig.content(r, holder)
        val first = unseen.state.notice.orEmpty()
        unseen.giveBackUnseen()
        unseen.close()
        val again = KeptCopyNoticeRig.content(r, holder)
        val second = again.state.notice.orEmpty()
        assertTrue(second.contains(fileLine), "the lock's notice, given back unseen, says Bank's file again at the next opening: $second")
        assertTrue(first.contains(fileLine), "bed: the first opening's notice said it: $first")
        again.noticeShown(again.state.noticeToken ?: -1L)
        again.giveBackUnseen()
        again.close()
        val failed = (KeptCopyNoticeRig.content(r).saveVaultItemsToPersonal(r.shared) as? ActionResult.Failed)?.message.orEmpty()
        assertTrue(failed.isNotEmpty(), "bed: the later press fails at Mail")
        assertFalse(failed.contains(fileLine), "once the lock's notice was seen, a later notice does not say the file again: $failed")
    }

    @Test
    fun aPressThatFailsAfterASyncInItsMiddle_stillSaysTheFile_pastItsDateToo() = runBlocking<Unit> {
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
            // Mail's download answers 503 at every press. The first time it is asked for once Router and Bank are copied, a
            // sync of the engine runs first, as one in the background can.
            var synced = false
            r.server.refuseDownload = { id ->
                if (id == mail.id && !synced && k.copiesSent(r).keys.containsAll(setOf("Router (edited)", "Bank"))) {
                    synced = true
                    runBlocking { r.engine.sync() }
                }
                if (id == mail.id) 503 to "unavailable" else null
            }
            val c = KeptCopyNoticeRig.content(r)
            val notices = (1..3).map { (c.saveVaultItemsToPersonal(r.shared) as? ActionResult.Failed)?.message.orEmpty() }
            assertEquals(1, notices.count { it.contains(fileLine) }, "one failed press says Bank's file ($order): $notices")
            assertTrue(synced, "bed: a sync ran in the middle of a press ($order)")
        }
    }
}
