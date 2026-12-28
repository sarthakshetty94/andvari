package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.KeptCopyDamagedFileRig
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * "Copy its items to your personal vault" on a kept vault ([ContentController.saveVaultItemsToPersonal]), where the press
 * fails after it copied a login without one of its files: that press's failure says the file, and a later press that
 * fails too does not say it again. So a file left out is told also where the last logins fail at every press and no press
 * ever ends well. Only names an older engine has too are read here, so this file compiles on it as well.
 */
class KeptCopyFailedNoticeTest {
    private val k = KeptCopyDamagedFileRig

    @Test
    fun aFailedPress_saysAFileLeftOutOfALoginItCopied_once() = runBlocking<Unit> {
        // Bank's file the server no longer hands over (403); Mail's download answering 500 at every press. The two fixed ids
        // swapped, so in one run Bank comes first and in the other Mail does.
        val fileLine = CopyKey.FILES_NOT_HANDED_OVER_ONE.fill(emptyList())
        for (swap in listOf(false, true)) {
            val r = ItemRig()
            val ids = if (swap) k.FIXED_IDS.take(2).reversed() else k.FIXED_IDS.take(2)
            val mail = k.storedFile(r, "mail.txt", 2)
            val gone = AttachmentRef(r.id(), "bank.txt", 10, Bytes.toB64(r.crypto.randomBytes(32)))
            k.keep(r, k.bankThenMail(ids, gone, mail))
            r.server.refuseDownload = { id -> if (id == mail.id) 500 to "internal" else null }
            val c = KeptCopyNoticeRig.content(r)
            val notices = (1..3).map { (c.saveVaultItemsToPersonal(r.shared) as? ActionResult.Failed)?.message.orEmpty() }
            assertEquals(1, notices.count { it.contains(fileLine) }, "the failed press that copied Bank says its file, and no later one ($swap): $notices")
            assertEquals(3, notices.count { it.isNotEmpty() }, "every press failed, told ($swap): $notices")
        }
    }
}

/** A content over the engine's own source ([EngineContentSource]), for the kept-vault notice cases. */
internal object KeptCopyNoticeRig {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    /**
     * The content over [r]'s engine, after one sync. With [holder], what a lock cut short stays there across openings,
     * and the sync is the quiet one that an opening runs ([ContentController.syncQuietly]). It does not say "Synced.",
     * so a lock's notice stands, unless the sync sets a line itself. Without a holder, it is the sync that the person
     * asks for ([ContentController.refresh]): it says "Synced." if it ended well and no other line came meanwhile.
     */
    suspend fun content(r: ItemRig, holder: UnsavedAtLock? = null): ContentController =
        ContentController(EngineContentSource(r.engine), r.crypto, Host(r), null, holder).also {
            if (holder == null) it.refresh() else it.syncQuietly()
        }
}
