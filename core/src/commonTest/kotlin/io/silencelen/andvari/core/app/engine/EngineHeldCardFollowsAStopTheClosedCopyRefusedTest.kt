package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cursor
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A phone holds an account as its server's operator while a pull of that account is on its way, and the hold closes the
 * account's copy under that pull. Where the pull then meets a jump of the server's change counter, its mark of the stop
 * cannot land: a closed copy takes no write, as a closed SQLite file takes none. The copy is marked at rest all the same, by
 * the road the policy's run takes, and the card on show follows: it names the stop and no longer says that every change has
 * synced. While a wipe holds the lock that every wipe takes, the copy is not marked: it is marked once the wipe lets go.
 * Where the pull meets no jump, nothing is marked, and the card on show stays the one made at the hold. The cases use
 * only calls that existed before the app marked such a copy.
 */
class EngineHeldCardFollowsAStopTheClosedCopyRefusedTest {
    private val crypto = createCryptoProvider()

    /** The card the first screen on show draws; null where it draws none. */
    private fun RestoredStopRig.Env.cardOnShow(): HeldOperatorAccount? =
        assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "rig: on ${app.snapshot.entry}").heldAsOperator

    /**
     * The rig's copy at rest ([RestoredStopRig.copyAtRest]), except that each opening of the account's file is a new one
     * over the same rows, which takes no write once it is closed ([Opening]). Answers the writes refused after a close, in
     * the order they came.
     */
    private suspend fun RestoredStopRig.Env.copyAtRestWhoseOpeningsClose(): List<String> {
        signUp()
        app.lock()
        val name = cacheName()
        // The file's rows: those the sign-up made where it made the file, else new ones, made as the rig makes them.
        val rows: VaultCache = files.caches[name] ?: object : VaultCache by InMemoryVaultCache() {
            override val durable: Boolean get() = true
            override fun cursorRead(): Long? = cursor()
        }
        val refused = ArrayList<String>()
        // From now on, each opening of the file is a new one over the same rows, as a device opens its file anew.
        files.duringOpen = {
            if (name !in files.deleted) files.caches[name] = Opening(rows, refused)
        }
        unlock()
        assertTrue(assertNotNull(app.vault, "rig: the vault is open").keptAtRest, "rig: the copy is kept at rest")
        val c = assertNotNull(app.content, "rig: the vault is open")
        assertEquals(ActionResult.Ok, c.saveLogin(null, RestoredStopRig.login("Bank"), null), "rig: a login is saved")
        assertEquals(ActionResult.Ok, c.syncQuietly(), "rig: and synced")
        assertTrue(cursor() > 0, "rig: the copy has a cursor")
        return refused
    }

    /**
     * The hold: a pull is on its way over the account's copy at rest when this phone checks a newer card that names the
     * account as its server's operator, and the hold closes the copy under that pull. With [jump], the server's change
     * counter has jumped since this copy last synced; without it, the server is only one change ahead of the copy.
     * [whileOnItsWay] runs while the pull is on its way, before this phone checks the newer card.
     */
    private suspend fun RestoredStopRig.Env.heldWhileAPullIsOnItsWay(jump: Boolean, whileOnItsWay: suspend () -> Unit = {}): Held {
        val refused = copyAtRestWhoseOpeningsClose()
        val opening = assertIs<Opening>(files.caches[cacheName()], "rig: the vault holds an opening of the file")
        val (_, userId) = account()
        val signing = assertNotNull(app.keeper.established, "rig: the vault is open").account.signing.publicKey
        val content = assertNotNull(app.content, "rig: the vault is open")
        if (jump) {
            server.rev += RestoredStopRig.JUMP
            server.lastJumpRev = server.rev
        } else {
            server.rev++
        }
        var atHold: HeldOperatorAccount? = null
        var closedAtHold = false
        server.during[WireRoute.SYNC] = {
            whileOnItsWay()
            withTimeout(10_000) {
                val s = instance
                s.cards += InstanceCard.sign(
                    crypto, s.operatorSign,
                    CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                        userId, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
                )
                app.instancePart.refresh()
            }
            atHold = cardOnShow()
            closedAtHold = opening.shut
        }
        runCatching { content.syncQuietly() }
        server.during.remove(WireRoute.SYNC)
        assertEquals(AppPhase.ENTRY, app.snapshot.phase, "rig: the account is held")
        return Held(assertNotNull(atHold, "rig: the card was on show while the pull was on its way"), closedAtHold, refused)
    }

    @Test fun aStopAPullMeetsAfterTheHoldClosedItsCopyIsOnTheCardOnShow() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val held = e.heldWhileAPullIsOnItsWay(jump = true)
        val (origin, userId) = e.account()
        assertFalse(held.card.stopped, "rig: the card at the hold was made before the pull met the jump")
        assertTrue(held.closedAtHold, "rig: the hold closed the copy while the pull was on its way")
        assertTrue(ItemStore.RESTORED_STOP in held.refused, "rig: the pull met the jump, and the closed copy refused its mark")
        val card = assertNotNull(e.cardOnShow(), "rig: the account is still held")
        assertNotEquals(
            CopyKey.OPERATOR_HELD_REMOVE_ALL_SENT_KEPT, card.removeLine.key,
            "the card on show never says that every change has synced once this phone has learned of the stop",
        )
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_STOPPED_COPY, card.stoppedLine?.key, "the card on show names the stop")
        assertEquals(true, e.app.copyStopRead(origin, userId), "the copy at rest reads as stopped")
        assertNotNull(e.files.caches[e.cacheName()]?.clientState(ItemStore.RESTORED_STOP), "the copy at rest carries the mark")
        assertSame(e.app.heldAsOperator(), card, "the card on show is the one the engine makes now, so a yes given to it is not refused as stale")
    }

    @Test fun withNoJumpTheClosedCopyIsNotMarkedAndTheCardOnShowStays() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val held = e.heldWhileAPullIsOnItsWay(jump = false)
        val (origin, userId) = e.account()
        assertTrue(held.closedAtHold, "rig: the hold closed the copy while the pull was on its way")
        assertNotNull(e.files.caches[e.cacheName()], "rig: the copy stays at rest")
        assertNull(e.files.caches[e.cacheName()]?.clientState(ItemStore.RESTORED_STOP), "a pull that met no jump marks nothing at rest")
        assertEquals(false, e.app.copyStopRead(origin, userId), "the copy at rest does not read as stopped")
        val card = assertNotNull(e.cardOnShow(), "rig: the account is still held")
        assertSame(held.card, card, "with no jump met, the card on show stays the one made at the hold")
        assertNull(card.stoppedLine, "it names no stop")
        assertSame(card, e.app.heldAsOperator(), "and it is the one the engine makes now")
    }

    @Test fun aStopAPullMeetsWhileAWipeHoldsTheLockIsMarkedOnceTheWipeLetsGo() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val gate = CompletableDeferred<Unit>()
        var holder: Job? = null
        // The lock that every wipe takes is taken here, as a wipe under way has it: before the account is held, and until the
        // gate opens. The holder starts at once, inside the pull, so that it has the lock before the server answers.
        val held = e.heldWhileAPullIsOnItsWay(jump = true) {
            holder = this@runBlocking.launch(start = CoroutineStart.UNDISPATCHED) { e.app.policyWipe.lock.hold { gate.await() } }
        }
        val (origin, userId) = e.account()
        val holding = assertNotNull(holder, "rig: the lock was taken while the pull was on its way")
        assertTrue(holding.isActive && e.app.policyWipe.lock.held, "rig: the lock is still held")
        assertFalse(held.card.stopped, "rig: the card at the hold was made before the pull met the jump")
        assertTrue(held.closedAtHold, "rig: the hold closed the copy while the pull was on its way")
        assertTrue(ItemStore.RESTORED_STOP in held.refused, "rig: the pull met the jump, and the closed copy refused its mark")
        assertNull(e.files.caches[e.cacheName()]?.clientState(ItemStore.RESTORED_STOP), "while a wipe holds the lock, the copy at rest is not marked")
        assertEquals(false, e.app.copyStopRead(origin, userId), "the copy at rest does not read as stopped while the lock is held")
        assertSame(held.card, e.cardOnShow(), "the card on show stays the one made at the hold while the lock is held")

        gate.complete(Unit)
        holding.join()
        assertFalse(e.app.policyWipe.lock.held, "rig: the lock was let go")
        assertNotNull(e.files.caches[e.cacheName()]?.clientState(ItemStore.RESTORED_STOP), "once the wipe lets go of the lock, the copy at rest carries the mark")
        assertEquals(true, e.app.copyStopRead(origin, userId), "the copy at rest reads as stopped")
        val card = assertNotNull(e.cardOnShow(), "rig: the account is still held")
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_STOPPED_COPY, card.stoppedLine?.key, "the card on show names the stop")
        assertSame(e.app.heldAsOperator(), card, "the card on show is the one the engine makes now, so a yes given to it is not refused as stale")
    }

    /**
     * What a hold left: the card on show at the hold, whether the vault's opening was closed by then, and the writes refused
     * after a close.
     */
    private class Held(val card: HeldOperatorAccount, val closedAtHold: Boolean, val refused: List<String>)

    /**
     * One opening of a file that the rig keeps in memory by name. All openings of that file share its rows ([rows]), and a read
     * reaches the rows at any time, as the rig reads a file at rest without opening it. Once this opening is closed, the writes
     * listed below are named in [refused] and refused, as a closed SQLite file refuses them. They are the writes the cache
     * declares, the default ones too. Left to the rows: the reads, a transaction (each of these writes in it is refused here)
     * and the eviction of decrypted items, which a SQLite file holds in memory only. One read can still write:
     * [consumedNonces] brings an older record up to date through the rows themselves. No claim of these cases rests on it.
     */
    private class Opening(private val rows: VaultCache, private val refused: MutableList<String>) : VaultCache by rows {
        /** Whether this opening was closed. */
        var shut = false
            private set

        override fun close() {
            shut = true
        }

        /** A write through this opening goes on while it is open. Once it is closed, the write is named and refused. */
        private fun writing(what: String) {
            if (!shut) return
            refused += what
            throw IllegalStateException("this opening of the file is closed: $what is refused")
        }

        override fun setCursor(rev: Long) { writing("setCursor"); rows.setCursor(rev) }
        override fun upsertItem(wire: WireItem, item: VaultItem?) { writing("upsertItem"); rows.upsertItem(wire, item) }
        override fun deleteItem(itemId: String) { writing("deleteItem"); rows.deleteItem(itemId) }
        override fun upsertGrant(grant: WireGrant) { writing("upsertGrant"); rows.upsertGrant(grant) }
        override fun upsertVault(vault: WireVault) { writing("upsertVault"); rows.upsertVault(vault) }
        override fun dropVault(vaultId: String) { writing("dropVault"); rows.dropVault(vaultId) }
        override fun clear() { writing("clear"); rows.clear() }
        override fun enqueue(mutation: Mutation) { writing("enqueue"); rows.enqueue(mutation) }
        override fun dequeue(mutationId: String) { writing("dequeue"); rows.dequeue(mutationId) }
        override fun dropPending(vaultId: String) { writing("dropPending"); rows.dropPending(vaultId) }
        override fun markStagedDenied(mutationId: String) { writing("markStagedDenied"); rows.markStagedDenied(mutationId) }
        override fun putHeld(held: HeldVaultRecord) { writing("putHeld"); rows.putHeld(held) }
        override fun removeHeld(vaultId: String) { writing("removeHeld"); rows.removeHeld(vaultId) }
        override fun dropParked(vaultId: String, mutationIds: Set<String>) { writing("dropParked"); rows.dropParked(vaultId, mutationIds) }
        override fun dropInPlaceItem(vaultId: String, itemId: String) { writing("dropInPlaceItem"); rows.dropInPlaceItem(vaultId, itemId) }
        override fun addConsumedDeleteId(deleteId: String) { writing("addConsumedDeleteId"); rows.addConsumedDeleteId(deleteId) }
        override fun setClientState(key: String, value: String?) { writing(key); rows.setClientState(key, value) }
        override fun clearClientStates(prefix: String) { writing("clearClientStates"); rows.clearClientStates(prefix) }
        override fun setLastVerifiedTransferSeq(vaultId: String, seq: Long) { writing("setLastVerifiedTransferSeq"); rows.setLastVerifiedTransferSeq(vaultId, seq) }
        override fun addConsumedNonce(vaultId: String, nonce: String, issuedAt: Long) { writing("addConsumedNonce"); rows.addConsumedNonce(vaultId, nonce, issuedAt) }
        override fun setLiveSince(vaultId: String, at: Long?) { writing("setLiveSince"); rows.setLiveSince(vaultId, at) }
        override fun setItemHome(itemId: String, vaultId: String) { writing("setItemHome"); rows.setItemHome(itemId, vaultId) }
        override fun setItemMark(itemId: String, value: String?) { writing("setItemMark"); rows.setItemMark(itemId, value) }
        override fun setItemAside(itemId: String, wire: WireItem?) { writing("setItemAside"); rows.setItemAside(itemId, wire) }
        override fun setItemKeptDeleted(itemId: String, wire: WireItem?) { writing("setItemKeptDeleted"); rows.setItemKeptDeleted(itemId, wire) }
        override fun setItemCopySource(itemId: String, wire: WireItem?) { writing("setItemCopySource"); rows.setItemCopySource(itemId, wire) }
        override fun keepItemCopySource(markId: String, wire: WireItem) { writing("keepItemCopySource"); rows.keepItemCopySource(markId, wire) }
        override fun dropItemCopySource(key: String) { writing("dropItemCopySource"); rows.dropItemCopySource(key) }
        override fun moveItemCopySources(markIdOf: (WireItem) -> String): Int { writing("moveItemCopySources"); return rows.moveItemCopySources(markIdOf) }
        override fun setItemUnjudged(itemId: String, wire: WireItem?) { writing("setItemUnjudged"); rows.setItemUnjudged(itemId, wire) }
        override fun dropItemsUnjudgedIn(vaultId: String) { writing("dropItemsUnjudgedIn"); rows.dropItemsUnjudgedIn(vaultId) }
        override fun setItemReplacedFlagged(itemId: String, wire: WireItem) { writing("setItemReplacedFlagged"); rows.setItemReplacedFlagged(itemId, wire) }
        override fun dropItemReplacedFlagged(itemId: String, rev: Long) { writing("dropItemReplacedFlagged"); rows.dropItemReplacedFlagged(itemId, rev) }
        override fun setHeldCopyLanding(copyId: String, itemId: String, version: String, state: String) { writing("setHeldCopyLanding"); rows.setHeldCopyLanding(copyId, itemId, version, state) }
        override fun setHeldCopyGivenUp(copyId: String, itemId: String, version: String) { writing("setHeldCopyGivenUp"); rows.setHeldCopyGivenUp(copyId, itemId, version) }
        override fun dropHeldCopyRecords(itemId: String, keep: Set<String>) { writing("dropHeldCopyRecords"); rows.dropHeldCopyRecords(itemId, keep) }
        override fun setNewItemCopySource(itemId: String, markId: String, wire: WireItem, keep: Set<String>) { writing("setNewItemCopySource"); rows.setNewItemCopySource(itemId, markId, wire, keep) }
        override fun setHeldCopyId(key: String, rev: Long, copyId: String) { writing("setHeldCopyId"); rows.setHeldCopyId(key, rev, copyId) }
        override fun dropHeldCopyId(key: String) { writing("dropHeldCopyId"); rows.dropHeldCopyId(key) }
        override fun quarantine(wire: WireItem) { writing("quarantine"); rows.quarantine(wire) }
    }
}
