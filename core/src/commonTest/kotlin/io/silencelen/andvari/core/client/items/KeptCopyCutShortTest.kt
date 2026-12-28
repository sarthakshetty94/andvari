package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A kept vault past its date, kept only for a change of the person's that a copy out of it carries, and a lock that cuts
 * that copy short, while a file comes down or between two logins: after the unlock, a sync keeps the kept copy with every
 * login not copied yet, and the next press copies them, the one the lock landed in last. The keys here answer no
 * departure once the account locks, as a locked account's keys answer nothing. And what a copy left keeps the kept copy
 * only to the date its row shows. Only names an older engine has too are read here, so this file compiles on it as well.
 */
class KeptCopyCutShortTest {
    private val k = KeptCopyDamagedFileRig

    @Test
    fun aLockWhileAFileComesDown_pastItsDate_keepsTheKeptCopy_andThatLoginIsCopiedLast() = runBlocking<Unit> {
        // Router, Mail and Shop take every order in turn (the three fixed ids in every order).
        for (order in k.ORDERS) {
            val r = lockingRig()
            val ids = order.map { k.FIXED_IDS[it] }
            val mail = k.storedFile(r, "mail.txt", 2)
            KeptCopyEndingRig.keptPastItsDate(
                r,
                listOf(KeptCopyDamagedFileRig.Login(ids[1], "Mail", listOf(mail)), KeptCopyDamagedFileRig.Login(ids[2], "Shop", emptyList())),
                router = ids[0],
            )
            // The account locks while Mail's file comes down, the first time it is asked for.
            var locks = 0
            r.server.refuseDownload = { id ->
                if (id == mail.id && locks++ == 0) r.keys.locked = true
                null
            }
            val cut = runCatching { r.engine.rescueHeldToPersonal(r.shared) }
            r.server.refuseDownload = null
            r.keys.locked = false
            assertIs<KeysGoneException>(cut.exceptionOrNull(), "bed: the lock cut the press while Mail's file came down ($order): $cut")
            r.engine.sync()
            assertEquals(1, r.engine.heldVaults().size, "after the unlock, a sync keeps the kept copy, past its date too, for the logins not copied yet ($order)")
            r.engine.rescueHeldToPersonal(r.shared).ok()
            assertEquals(listOf("mail.txt"), k.copiesSent(r)["Mail"], "the next press copies Mail with its file ($order)")
            assertEquals("Mail", copiesInOrder(r).last(), "Mail, in whose copy the lock landed, is copied last ($order)")
            assertTrue(r.engine.heldVaults().isEmpty(), "and once nothing is left, the date ends the kept copy ($order)")
        }
    }

    @Test
    fun aLockBetweenTwoLogins_pastItsDate_keepsTheKeptCopy() = runBlocking<Unit> {
        for (order in k.ORDERS) {
            val r = lockingRig()
            val ids = order.map { k.FIXED_IDS[it] }
            KeptCopyEndingRig.keptPastItsDate(
                r,
                listOf(KeptCopyDamagedFileRig.Login(ids[1], "Mail", emptyList()), KeptCopyDamagedFileRig.Login(ids[2], "Shop", emptyList())),
                router = ids[0],
            )
            // The account locks once the first login is copied, and the next one has not started.
            val cut = runCatching { r.engine.rescueHeldToPersonal(r.shared) { done, _ -> if (done == 1) r.keys.locked = true } }
            r.keys.locked = false
            assertIs<KeysGoneException>(cut.exceptionOrNull(), "bed: the lock cut the press between two logins ($order): $cut")
            assertEquals(1, k.copiesSent(r).size, "bed: one login was copied, then the account locked ($order)")
            r.engine.sync()
            assertEquals(1, r.engine.heldVaults().size, "after the unlock, a sync keeps the kept copy, past its date too, for the two logins not copied yet ($order)")
            assertEquals(2, r.engine.rescueHeldToPersonal(r.shared).ok().copied, "the next press copies them ($order)")
        }
    }

    @Test
    fun whatACopyLeft_keepsTheKeptCopy_onlyToTheDateItsRowShows() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val ids = k.ORDERS.first().map { k.FIXED_IDS[it] }
        val mail = k.storedFile(r, "mail.txt", 2)
        KeptCopyEndingRig.keptPastItsDate(
            r,
            listOf(KeptCopyDamagedFileRig.Login(ids[1], "Mail", listOf(mail)), KeptCopyDamagedFileRig.Login(ids[2], "Shop", emptyList())),
            router = ids[0],
        )
        // Mail's download answers 503, so the press copies Router, with its change, and stops at Mail: then only Mail, still
        // to copy, keeps the kept copy past its date.
        r.server.refuseDownload = { id -> if (id == mail.id) 503 to "unavailable" else null }
        val first = r.engine.rescueHeldToPersonal(r.shared)
        val start = r.now
        r.engine.sync()
        assertTrue(first is ItemResult.Failed, "bed: Mail's 503 stopped the press: $first")
        val row = assertNotNull(r.engine.heldVaults().singleOrNull(), "bed: the kept copy stays for Mail, still to copy")
        assertTrue(row.expungeAt > start, "its row shows the date it is kept to, later than its own, which has passed: ${row.expungeAt}")
        assertFalse(row.keepsUnsaved, "and not as a copy kept for unsaved changes, which has no end")
        r.now = row.expungeAt
        r.engine.sync()
        assertTrue(r.engine.heldVaults().isEmpty(), "at the date its row shows, a sync ends the kept copy, though Mail is still to copy")
    }

    /** A rig whose keys answer no departure once the account locks ([DepartureLockedKeys]). */
    private fun lockingRig() = ItemRig(DurableCache(), trust = { DepartureLockedKeys(it.keys) })

    /** The names of the copies the personal vault was sent, in the order they were sent. */
    private fun copiesInOrder(r: ItemRig): List<String> =
        r.server.pushes.flatten().filter { it.op == MutationOp.PUT && it.vaultId == r.personal }.map { r.pushedDoc(it).name }
}

/** [inner], whose departure is refused once the account locks, as a locked account's keys refuse every question. */
private class DepartureLockedKeys(private val inner: FakeKeys) : VaultKeySource by inner {
    override fun departure(vaultId: String): VaultDeparture? {
        if (inner.locked) throw KeysGoneException()
        return inner.departure(vaultId)
    }
}
