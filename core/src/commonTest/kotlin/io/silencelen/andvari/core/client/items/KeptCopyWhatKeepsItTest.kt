package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.model.WireItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * What keeps a kept vault while its items are copied to the personal vault, and what a second press meets while a copy
 * runs, six ways. Two presses at once on a kept vault past its date: the second is refused, and a lock that cuts the
 * first with Shop not copied leaves the kept copy for Shop. A copy the server took that this device could not note,
 * which the person then deleted: the next press makes Mail again and never sends the deleted copy again. A lock once
 * every login is copied, then a press with nothing left to copy, then a copy the person deleted: the kept copy ends at
 * its own date. A copy the server took that this device could not write down, which the person then deleted: the next
 * press makes Mail again. A second press while the first sends Mail's copy: refused, so no press sends again a copy the
 * person deleted. A press that comes as another takes its mark off: refused, or, where it runs, the lock that cuts it
 * leaves the kept copy. Only names an older engine has too are read here, so this file compiles on it as well.
 */
class KeptCopyWhatKeepsItTest {
    private val k = KeptCopyDamagedFileRig

    @Test
    fun twoPressesAtOnce_theSecondIsRefused_andALockThatCutsTheFirstLeavesTheKeptCopy() = runBlocking<Unit> {
        val r = ItemRig(DurableCache(), trust = { LockRefusesDeparture(it.keys) })
        val ids = k.ORDERS.first().map { k.FIXED_IDS[it] }
        val mail = k.storedFile(r, "mail.txt", 2)
        KeptCopyEndingRig.keptPastItsDate(
            r,
            listOf(KeptCopyDamagedFileRig.Login(ids[1], "Mail", listOf(mail)), KeptCopyDamagedFileRig.Login(ids[2], "Shop", emptyList())),
            router = ids[0],
        )
        var second: ItemResult<HeldRescue>? = null
        // The first press copies Router. Then a second press comes while the first still runs, with Mail's file answering
        // 503 if it is asked for. Then the first press copies Mail, and the account locks with Shop not started.
        val cut = runCatching {
            r.engine.rescueHeldToPersonal(r.shared) { done, _ ->
                if (done == 1) {
                    r.server.refuseDownload = { id -> if (id == mail.id) 503 to "unavailable" else null }
                    second = runBlocking { r.engine.rescueHeldToPersonal(r.shared) }
                    r.server.refuseDownload = null
                }
                if (done == 2) r.keys.locked = true
            }
        }
        r.keys.locked = false
        assertTrue(refusedWhileHeld(second), "a second press while the first still runs is refused, and sends nothing: $second")
        assertIs<KeysGoneException>(cut.exceptionOrNull(), "bed: the lock cut the first press with Shop not copied: $cut")
        assertEquals(listOf("mail.txt"), k.copiesSent(r)["Mail"], "bed: the first press copied Mail with its file")
        r.engine.sync()
        assertEquals(1, r.engine.heldVaults().size, "after the unlock, a sync keeps the kept copy, past its date too, for Shop, which no press copied")
        assertEquals(1, r.engine.rescueHeldToPersonal(r.shared).ok().copied, "the next press copies Shop")
        assertTrue(r.engine.heldVaults().isEmpty(), "and once nothing is left, the date ends the kept copy")
    }

    @Test
    fun aCopyNotNotedHere_thenDeleted_theNextPressMakesItAgain() = runBlocking<Unit> {
        val cache = NotingCopiesFails()
        val r = ItemRig(cache)
        k.keep(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Mail", emptyList())))
        r.server.journal = true
        // The server takes Mail's copy, and this device then fails to note it, as a full disk fails a write.
        cache.failNextCopiesRecord = true
        val first = runCatching { r.engine.rescueHeldToPersonal(r.shared) }
        assertTrue(first.isFailure, "bed: noting Mail's copy failed, so the press failed: $first")
        assertEquals(1, standing(r, "Mail").size, "bed: the server holds Mail's copy")
        // The person deletes that copy.
        assertEquals(Written.APPLIED, r.engine.remove(standing(r, "Mail").single().itemId).ok())
        assertTrue(standing(r, "Mail").isEmpty(), "bed: the server holds no copy of Mail now")
        assertEquals(1, r.engine.rescueHeldToPersonal(r.shared).ok().copied, "bed: the next press says Mail was copied")
        assertEquals(1, standing(r, "Mail").size, "a press that says Mail was copied leaves a copy of it in the personal vault, and never sends again the copy the person deleted")
    }

    @Test
    fun aLockOnceEveryLoginIsCopied_thenADeletedCopy_theKeptCopyEndsAtItsDate() = runBlocking<Unit> {
        val r = ItemRig(DurableCache(), trust = { LockRefusesDeparture(it.keys) })
        k.keep(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Mail", emptyList()), KeptCopyDamagedFileRig.Login(r.id(), "Shop", emptyList())))
        val date = r.engine.heldVaults().single().expungeAt
        // The account locks once the last login is copied, while the press has not answered yet.
        val cut = runCatching { r.engine.rescueHeldToPersonal(r.shared) { done, total -> if (done == total) r.keys.locked = true } }
        r.keys.locked = false
        assertIs<KeysGoneException>(cut.exceptionOrNull(), "bed: the lock cut the press once both logins were copied: $cut")
        assertEquals(2, k.copiesSent(r).size, "bed: both logins were copied")
        assertEquals(0, r.engine.rescueHeldToPersonal(r.shared).ok().copied, "bed: a press with nothing left to copy")
        // The person deletes the copy of Mail.
        val mailCopy = r.server.pushes.flatten().single { k.isCopyOf(r, it, "Mail") }.itemId
        assertEquals(Written.APPLIED, r.engine.remove(mailCopy).ok())
        assertEquals(1, r.engine.heldVaults().single().itemCount, "bed: Mail, whose copy the person deleted, is to copy again")
        r.now = date
        r.engine.sync()
        assertTrue(r.engine.heldVaults().isEmpty(), "at its own date, a sync ends the kept copy: no press is under way, and the person deleted that copy")
    }

    @Test
    fun aCopyTheServerTookThatThisDeviceCouldNotWriteDown_thenDeleted_theNextPressMakesItAgain() = runBlocking<Unit> {
        val cache = WritesThatFail()
        val r = ItemRig(cache)
        k.keep(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Mail", emptyList())))
        r.server.journal = true
        // The server takes Mail's copy, and this device then fails to write the copy down, as a full disk fails a write.
        cache.failNextRowIn = r.personal
        val first = runCatching { r.engine.rescueHeldToPersonal(r.shared) }
        assertTrue(first.isFailure, "bed: writing Mail's copy down here failed, so the press failed: $first")
        assertEquals(1, standing(r, "Mail").size, "bed: the server holds Mail's copy")
        // The person deletes that copy on another device.
        deleteElsewhere(r, "Mail")
        assertTrue(standing(r, "Mail").isEmpty(), "bed: the server holds no copy of Mail now")
        assertEquals(1, r.engine.rescueHeldToPersonal(r.shared).ok().copied, "bed: the next press says Mail was copied")
        assertEquals(1, standing(r, "Mail").size, "a press that says Mail was copied leaves a copy of it in the personal vault, and never sends again a copy this device could not write down")
    }

    @Test
    fun aSecondPressWhileTheFirstSendsMailsCopy_isRefused_soNoPressSendsACopyThePersonDeleted() = runBlocking<Unit> {
        val cache = WritesThatFail()
        val r = ItemRig(cache)
        k.keep(r, listOf(KeptCopyDamagedFileRig.Login(r.id(), "Mail", emptyList())))
        r.server.journal = true
        var second: Result<ItemResult<HeldRescue>>? = null
        // As the first press sends Mail's copy, a second press comes. Where it runs, it sends the same copy, the server
        // takes it, and this device fails to write it down, as a full disk fails a write. Then the person deletes that
        // copy on another device, before the server answers the first press.
        r.server.hold = { route ->
            if (route == "push") {
                r.server.hold = null
                cache.failNextRowIn = r.personal
                second = runCatching { r.engine.rescueHeldToPersonal(r.shared) }
                cache.failNextRowIn = null
                deleteElsewhere(r, "Mail")
            }
        }
        val first = r.engine.rescueHeldToPersonal(r.shared)
        r.server.hold = null
        assertTrue(second != null && second?.getOrNull() !is ItemResult.Ok, "bed: a second press came while the first sent Mail's copy, and did not end: $second")
        assertEquals(1, first.ok().copied, "bed: the first press says Mail was copied")
        assertEquals(1, standing(r, "Mail").size, "a press that says Mail was copied leaves a copy of it in the personal vault, though a second press sent the same copy and the person deleted it: $second")
    }

    @Test
    fun aPressThatComesAsAnotherTakesItsMarkOff_isRefused_orTheLockThatCutsItLeavesTheKeptCopy() = runBlocking<Unit> {
        val cache = WritesThatFail()
        val r = ItemRig(cache, trust = { LockRefusesDeparture(it.keys) })
        val ids = k.ORDERS.first().map { k.FIXED_IDS[it] }
        KeptCopyEndingRig.keptPastItsDate(
            r,
            listOf(KeptCopyDamagedFileRig.Login(ids[1], "Mail", emptyList()), KeptCopyDamagedFileRig.Login(ids[2], "Shop", emptyList())),
            router = ids[0],
        )
        val removed = ArrayList<ItemResult<Written>>()
        var second: Result<ItemResult<HeldRescue>>? = null
        // The first press copies all three. Then the person deletes the copies of Mail and Shop, so both are to copy again.
        // As the first press then starts to take its mark off, a second press comes. Where it runs, it copies Mail, and the
        // account locks with Shop not copied.
        val first = r.engine.rescueHeldToPersonal(r.shared) { done, total ->
            if (done == total) {
                for (name in listOf("Mail", "Shop")) {
                    val copy = r.server.pushes.flatten().single { k.isCopyOf(r, it, name) }.itemId
                    removed.add(runBlocking { r.engine.remove(copy) })
                }
                cache.beforeNextWrite = {
                    second = runCatching { runBlocking { r.engine.rescueHeldToPersonal(r.shared) { copiedNow, _ -> if (copiedNow == 1) r.keys.locked = true } } }
                    r.keys.locked = false
                }
            }
        }
        assertEquals(listOf(Written.APPLIED, Written.APPLIED), removed.map { it.ok() }, "bed: the person deleted the copies of Mail and Shop")
        assertEquals(3, first.ok().copied, "bed: the first press copied all three")
        assertTrue(
            refusedWhileHeld(second?.getOrNull()) || r.engine.heldVaults().size == 1,
            "a press that comes as another takes its mark off is refused, or the lock that cuts it leaves the kept copy for Shop, which it did not copy: $second",
        )
    }

    /** The rows the server holds live in the personal vault for the login named [name]. */
    private fun standing(r: ItemRig, name: String) =
        r.server.itemRows.values.filter { it.vaultId == r.personal && !it.deleted && r.codec.open(r.personalKey, it).name == name }

    /** The person deletes, on another device, every copy of the login named [name] the server holds live. */
    private fun deleteElsewhere(r: ItemRig, name: String) =
        standing(r, name).forEach { r.server.itemRows[it.itemId] = it.copy(deleted = true, blob = null, attachmentIds = emptyList()) }

    /**
     * Whether [result] is a press refused because another press holds the kept copy. The refusal is read by its name,
     * which an older engine lacks, so this file compiles on it as well.
     */
    private fun refusedWhileHeld(result: ItemResult<*>?): Boolean =
        ((result as? ItemResult.Failed)?.why as? ItemFailure.NotAllowed)?.reason?.name == "HELD_RUN_UNDER_WAY"
}

/** [inner], whose departure is refused once the account locks, as a locked account's keys refuse every question. */
private class LockRefusesDeparture(private val inner: FakeKeys) : VaultKeySource by inner {
    override fun departure(vaultId: String): VaultDeparture? {
        if (inner.locked) throw KeysGoneException()
        return inner.departure(vaultId)
    }
}

/** A cache whose next write of a kept vault's record of copies fails, as a full disk fails it. */
private class NotingCopiesFails(private val d: VaultCache = DurableCache()) : VaultCache by d {
    var failNextCopiesRecord = false

    override fun setClientState(key: String, value: String?) {
        if (failNextCopiesRecord && key.startsWith("held.copied.")) {
            failNextCopiesRecord = false
            throw IllegalStateException("the disk is full")
        }
        d.setClientState(key, value)
    }
}

/**
 * A cache whose next write of an item row in the vault [failNextRowIn] fails, as a full disk fails it, and which runs
 * [beforeNextWrite] once, as its next transaction starts.
 */
private class WritesThatFail(private val d: VaultCache = DurableCache()) : VaultCache by d {
    var failNextRowIn: String? = null
    var beforeNextWrite: (() -> Unit)? = null

    override fun upsertItem(wire: WireItem, item: VaultItem?) {
        if (failNextRowIn != null && item?.vaultId == failNextRowIn) {
            failNextRowIn = null
            throw IllegalStateException("the disk is full")
        }
        d.upsertItem(wire, item)
    }

    override fun atomically(block: () -> Unit) {
        val before = beforeNextWrite
        beforeNextWrite = null
        before?.invoke()
        d.atomically(block)
    }
}
