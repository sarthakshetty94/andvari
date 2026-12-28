package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cursor
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A rule against copies is read while a pull of the account's copy at rest is on its way, after the vault that pull went
 * out from was closed under it and the account was opened again. The rule's run starts at once and holds the lock that
 * every wipe takes. It reads the server's rules anew, and while that read is out, the pull meets a jump of the server's
 * change counter that the rules' answer does not carry (a server that serves that number on its pulls only). The closed
 * copy refuses the pull's mark, and the late mark waits for the lock, so the copy itself does not say yet that it has to
 * stop. But the jump is noted at once, and the run reads the note before it sends any change: the change that waits is not
 * sent, the copy stays at rest, stopped, and nothing is counted or said as not sent. Where the pull meets no jump, the run
 * sends what waits and removes the copy, as the rule says. The cases use only calls that existed before a jump was noted.
 */
class EnginePolicyWipeJumpNotedBeforeItsFirstCheckTest {
    private val crypto = createCryptoProvider()

    /**
     * The rig's copy at rest, except that each opening of the account's file is a new one over the same rows, which takes
     * no write once it is closed (Opening, below). Answers the writes refused after a close, in the order they came.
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
     * The run of a rule against copies, started while a pull of the copy at rest is on its way. While the server holds
     * that pull, the account is locked and opened again: the vault the pull went out from is closed under it, and a new
     * one is open over the same copy. A login is saved in the new vault while every push gets no answer (the request
     * never left), so its change waits in the copy's queue. Then the rules are read: they forbid the copy, and their
     * answer carries no number of a jump. The run starts, holds the lock and asks for the rules anew; it waits there,
     * before that read is answered, until the gate opens. With a jump, the server's change counter jumps before the pull
     * is answered; without one, the server is only one change ahead of the copy. After that, a push is answered again.
     */
    private suspend fun RestoredStopRig.Env.pulledBeforeTheRunsRead(jump: Boolean, gate: CompletableDeferred<Unit>): Noted {
        val refused = copyAtRestWhoseOpeningsClose()
        val (origin, _) = account()
        val first = assertNotNull(app.vault, "rig: the vault is open")
        val content = assertNotNull(app.content, "rig: the vault is open")
        server.rulesCarryJump = false
        var again: EngineVault? = null
        var waiting: List<String>? = null
        var atTheRead = false
        var readsBefore = 0
        // The run's own read of the rules: the first read while the run holds the lock, after the read that recorded them.
        fun atTheRunsRead() {
            server.during[WireRoute.CLIENT_POLICY] = {
                if (!app.policyWipe.lock.held || server.seen.count { it == WireRoute.CLIENT_POLICY } < readsBefore + 2) {
                    atTheRunsRead()
                } else {
                    atTheRead = true
                    gate.await()
                }
            }
        }
        server.during[WireRoute.SYNC] = {
            app.lock()
            unlock()
            again = app.vault
            server.override[WireRoute.PUSH] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT, neverLeft = true)
            app.content?.saveLogin(null, RestoredStopRig.login("Mail"), null)
            waiting = cache()?.pending()?.map { it.mutationId }
            server.offlineCache = false
            readsBefore = server.seen.count { it == WireRoute.CLIENT_POLICY }
            atTheRunsRead()
            withTimeout(10_000) { app.policies.fetch(app.clientFor(origin), instance.now) }
            if (jump) {
                server.rev += RestoredStopRig.JUMP
                server.lastJumpRev = server.rev
            } else {
                server.rev++
            }
        }
        runCatching { content.syncQuietly() }
        server.during.remove(WireRoute.SYNC)
        server.during.remove(WireRoute.CLIENT_POLICY)
        val v = assertNotNull(again, "rig: the account was opened again while the pull was on its way")
        assertTrue(first.closed, "rig: the vault the pull went out from was closed under it")
        assertNotSame(first, v, "rig: a new vault is open over the copy")
        assertSame(v, app.vault, "rig: the new vault is the one open")
        assertTrue(!v.closed && v.keptAtRest, "rig: the new vault keeps the copy at rest")
        val id = assertNotNull(waiting?.singleOrNull(), "rig: the login saved in the new vault waits in the copy's queue, as one change")
        assertTrue(atTheRead, "rig: the run waits at its own read of the rules, while it holds the lock")
        assertTrue(app.policyWipe.lock.held && app.policyWipe.running?.isActive == true, "rig: the rule's run still holds the lock")
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "rig: the account is open")
        assertEquals(false, app.policies.get(origin)?.offlineCacheAllowed, "rig: the rules forbid the copy")
        assertNull(app.policies.get(origin)?.lastJumpRev, "rig: the rules' answer carries no number of a jump")
        assertFalse(id in server.pushedIds, "rig: no push of the change that waits has reached the server")
        server.override.remove(WireRoute.PUSH)
        return Noted(id, v, refused)
    }

    @Test fun aJumpAPullMetBeforeTheRunsFirstCheckStopsTheCopyBeforeAnythingIsSent() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val gate = CompletableDeferred<Unit>()
        val run = e.pulledBeforeTheRunsRead(jump = true, gate)
        val (origin, userId) = e.account()
        val name = e.cacheName()
        assertTrue(ItemStore.RESTORED_STOP in run.refused, "rig: the pull met the jump, and the closed copy refused its mark")
        assertNull(e.mark(), "rig: while the rule's run holds the lock, the copy at rest carries no mark")

        gate.complete(Unit)
        e.app.policyWipe.running?.join()
        assertFalse(e.app.policyWipe.lock.held, "rig: the run let go of the lock")
        // The run sends nothing.
        assertFalse(run.waiting in e.server.pushedIds, "a rule's run sends nothing once a pull of the copy met a jump before the run's first check: the change that waits is not pushed")
        assertEquals(listOf(run.waiting), assertNotNull(e.cache(), "the copy stays at rest").pending().map { it.mutationId }, "the change still waits in the copy's queue")
        // The copy is not deleted, and stays stopped.
        assertFalse(name in e.files.deleted, "the copy is not deleted")
        assertNotNull(e.mark(), "the copy at rest carries the mark of the stop")
        assertEquals(true, e.app.copyStopRead(origin, userId), "the copy at rest reads as stopped")
        assertSame(run.vault, e.app.vault, "the same vault stays open over the copy")
        assertTrue(!run.vault.closed && run.vault.items.stoppedAtJump, "the vault open over the copy stays open, and stopped")
        // Nothing is counted as not sent.
        assertNull(PolicyWipeMarks(e.state).mark(origin, userId), "nothing is owed or counted of the stopped copy")
        assertNull(e.app.snapshot.policyWipe, "no notice says that the copy was removed, or that a change was not sent")
    }

    @Test fun withNoJumpMetTheRunSendsTheChangeThatWaitsAndRemovesTheCopy() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val gate = CompletableDeferred<Unit>()
        val run = e.pulledBeforeTheRunsRead(jump = false, gate)
        val (origin, userId) = e.account()
        val name = e.cacheName()
        assertFalse(ItemStore.RESTORED_STOP in run.refused, "rig: the pull met no jump, so it wrote no mark")
        assertNull(e.mark(), "rig: the copy at rest carries no mark")

        gate.complete(Unit)
        e.app.policyWipe.running?.join()
        assertFalse(e.app.policyWipe.lock.held, "rig: the run let go of the lock")
        assertTrue(run.waiting in e.server.takenIds, "with no jump met, the rule's run sends the change that waits in the copy, and the server takes it")
        assertTrue(name in e.files.deleted, "the rule's run then removes the copy, as the rule forbids keeping it")
        assertNull(e.files.caches[name], "no copy stays at rest")
        assertEquals(false, e.app.copyStopRead(origin, userId), "nothing reads as stopped")
        val notice = assertNotNull(e.app.snapshot.policyWipe, "the removal has its notice")
        assertEquals(0, notice.notSent, "the change that waited was sent, so nothing is counted as not sent")
    }

    /** What the rig left: the id of the change that waits in the copy, the vault open over the copy, and the writes refused after a close. */
    private class Noted(val waiting: String, val vault: EngineVault, val refused: List<String>)

    /**
     * One opening of a file that the rig keeps in memory by name. All openings of that file share its rows, and a read
     * reaches the rows at any time, as the rig reads a file at rest without opening it. Once this opening is closed, the
     * writes listed below are named in the refused list and refused, as a closed SQLite file refuses them. They are the
     * writes the cache declares, the default ones too. Left to the rows: the reads, a transaction (each of these writes in
     * it is refused here) and the eviction of decrypted items, which a SQLite file holds in memory only. One read can still
     * write: the read of the consumed nonces brings an older record up to date through the rows themselves. No claim of
     * these cases rests on it.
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
