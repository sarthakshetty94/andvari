package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A kept vault past its date, kept only for a change of the person's that a copy out of it carries: the kept copy stays
 * until what the copy left is done. A failure that may pass keeps every login not copied yet, and a lock in the copy's
 * own closing sync keeps the file it left out, for the next press to say. Only names an older engine has too are
 * read here, so this file compiles on it as well.
 */
class KeptCopyStaysUntilToldTest {
    private val k = KeptCopyDamagedFileRig

    @Test
    fun aFailureThatMayPass_pastItsDate_keepsTheKeptCopyWithEveryLoginNotCopiedYet() = runBlocking<Unit> {
        // Router, Mail and Shop take every order in turn (the three fixed ids in every order), so in some the press
        // carries Router's change before Mail's one 503 stops it.
        for (order in k.ORDERS) {
            val r = ItemRig(DurableCache())
            val ids = order.map { k.FIXED_IDS[it] }
            val mail = k.storedFile(r, "mail.txt", 2)
            KeptCopyEndingRig.keptPastItsDate(
                r,
                listOf(KeptCopyDamagedFileRig.Login(ids[1], "Mail", listOf(mail)), KeptCopyDamagedFileRig.Login(ids[2], "Shop", emptyList())),
                router = ids[0],
            )
            var answers = 0
            r.server.refuseDownload = { id -> if (id == mail.id && answers++ == 0) 503 to "unavailable" else null }
            val first = r.engine.rescueHeldToPersonal(r.shared)
            r.engine.sync()
            val notCopied = setOf("Router (edited)", "Mail", "Shop") - k.copiesSent(r).keys
            assertEquals(notCopied.size, r.engine.heldVaults().singleOrNull()?.itemCount, "a sync after the press keeps the kept copy, with every login it did not copy, past its date too ($order)")
            assertTrue(first is ItemResult.Failed, "bed: Mail's 503 stopped the press ($order): $first")
            assertEquals(notCopied.size, r.engine.rescueHeldToPersonal(r.shared).ok().copied, "the next press copies them ($order)")
            assertEquals(listOf("mail.txt"), k.copiesSent(r)["Mail"], "Mail with its file ($order)")
            assertTrue(r.engine.heldVaults().isEmpty(), "and once nothing is left, the date ends the kept copy ($order)")
        }
    }

    @Test
    fun aLockInTheCopysClosingSync_keepsTheFileLeftOut_forTheNextPressToSay() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val gone = AttachmentRef(r.id(), "bank.txt", 10, Bytes.toB64(r.crypto.randomBytes(32)))
        KeptCopyEndingRig.keptPastItsDate(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Bank", listOf(gone))))
        // A save into the personal vault waits with no answer, so the copy's closing sync sends it; the account locks while
        // the server takes it: after that sync's first step, the one that ends kept copies whose date has passed.
        r.server.offline = true
        assertEquals(Written.QUEUED, r.engine.save(null, r.doc.copy(name = "Note"), vaultId = r.personal).ok().outcome, "bed: the save waits")
        r.server.offline = false
        r.server.denyIf = { m ->
            if (m.vaultId == r.personal && m.op == MutationOp.PUT && r.pushedDoc(m).name == "Note") r.keys.locked = true
            false
        }
        val cut = runCatching { r.engine.rescueHeldToPersonal(r.shared) }
        r.server.denyIf = null
        r.keys.locked = false
        r.engine.sync()
        val next = r.engine.rescueHeldToPersonal(r.shared)
        assertEquals(1, (next as? ItemResult.Ok)?.value?.filesLeftOut, "the next press, after the unlock and a sync, says Bank's file: $next")
        assertIs<KeysGoneException>(cut.exceptionOrNull(), "bed: the lock cut the copy in its closing sync: $cut")
    }
}
