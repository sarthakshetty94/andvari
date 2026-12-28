package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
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
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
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
 * A rule against copies is read while a pull of the account's copy at rest is on its way, and the rule's run starts at once:
 * it holds the lock that every wipe takes. Right before its count, at its read of the server's card, this phone checks a newer
 * card that names the account as its server's operator, and the hold closes the copy under that pull. The pull then meets a
 * jump of the server's change counter that the rules' answer does not carry (a server that serves that number on its pulls
 * only). The closed copy refuses the pull's mark, and the late mark waits for the lock. But the jump is noted at once, and
 * the run reads the note before its count: the copy stops and stays, the card on show names the stop, and nothing is
 * counted or said as not sent. Where the pull meets no jump, the run removes the copy, as the rule says. The cases use only
 * calls that existed before such a jump was noted.
 *
 * Two more roads. Where the run counted the copy but could not delete its file, a jump that the pull meets afterwards stops
 * the copy when its removal is taken up again, before anything is deleted. Where the vault stays open over the copy, its
 * own pull marks the copy while the run holds the lock; the run leaves the copy stopped, and nothing is counted or removed.
 */
class EnginePolicyWipeJumpMetUnderTheLockTest {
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
     * The run of a rule against copies, with a pull of the copy on its way: the rules are read and forbid the copy, and
     * their answer carries no number of a jump; the run starts and holds the lock. At its read of the server's card right
     * before its count, the newer card that names the account as its server's operator is checked, and the hold closes
     * the copy; the run then waits there until [gate] opens. With [jump], the server's change counter jumps before the pull
     * is answered; without it, the server is only one change ahead of the copy.
     */
    private suspend fun RestoredStopRig.Env.heldUnderARuleRun(jump: Boolean, gate: CompletableDeferred<Unit>): Run {
        val refused = copyAtRestWhoseOpeningsClose()
        val (origin, userId) = account()
        val signing = assertNotNull(app.keeper.established, "rig: the vault is open").account.signing.publicKey
        val content = assertNotNull(app.content, "rig: the vault is open")
        server.rulesCarryJump = false
        var atHold: HeldOperatorAccount? = null
        var heldInTheRun = false
        val readsBefore = server.seen.count { it == WireRoute.CLIENT_POLICY }
        // The read of the card at the run's count: the first one while the run holds the lock after its own read of the rules.
        fun atTheCount() {
            server.during[WireRoute.INSTANCE] = {
                if (!app.policyWipe.lock.held || server.seen.count { it == WireRoute.CLIENT_POLICY } < readsBefore + 2) {
                    atTheCount()
                } else {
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
                    heldInTheRun = app.policyWipe.lock.held && app.snapshot.phase == AppPhase.ENTRY
                    gate.await()
                }
            }
        }
        server.during[WireRoute.SYNC] = {
            atTheCount()
            server.offlineCache = false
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
        server.during.remove(WireRoute.INSTANCE)
        assertTrue(heldInTheRun, "rig: the account was held at the run's read of the card before its count, while the run held the lock")
        assertEquals(AppPhase.ENTRY, app.snapshot.phase, "rig: the account is held")
        assertTrue(app.policyWipe.lock.held && app.policyWipe.running?.isActive == true, "rig: the rule's run still holds the lock")
        assertEquals(false, app.policies.get(origin)?.offlineCacheAllowed, "rig: the rules forbid the copy")
        assertNull(app.policies.get(origin)?.lastJumpRev, "rig: the rules' answer carries no number of a jump")
        return Run(assertNotNull(atHold, "rig: the card was on show at the hold"), refused)
    }

    @Test fun aJumpAPullMetWhileARuleRunHeldTheLockStopsTheCopyBeforeTheCount() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val gate = CompletableDeferred<Unit>()
        val run = e.heldUnderARuleRun(jump = true, gate)
        val (origin, userId) = e.account()
        val name = e.cacheName()
        assertFalse(run.card.stopped, "rig: the card at the hold was made before the pull met the jump")
        assertTrue(ItemStore.RESTORED_STOP in run.refused, "rig: the pull met the jump, and the closed copy refused its mark")
        assertNull(e.mark(), "rig: while the rule's run holds the lock, the copy at rest carries no mark")

        gate.complete(Unit)
        e.app.policyWipe.running?.join()
        assertFalse(e.app.policyWipe.lock.held, "rig: the run let go of the lock")
        assertFalse(name in e.files.deleted, "a copy whose pull met a jump is not deleted by the rule's run that held the lock meanwhile")
        assertNotNull(e.files.caches[name], "the copy stays at rest")
        assertNotNull(e.mark(), "the copy at rest carries the mark of the stop")
        assertEquals(true, e.app.copyStopRead(origin, userId), "the copy at rest reads as stopped")
        val card = assertNotNull(e.cardOnShow(), "rig: the account is still held")
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_STOPPED_COPY, card.stoppedLine?.key, "the card on show names the stop")
        assertNotEquals(
            CopyKey.OPERATOR_HELD_REMOVE_ALL_SENT_KEPT, card.removeLine.key,
            "the card on show never says that every change has synced once this phone has learned of the stop",
        )
        assertSame(e.app.heldAsOperator(), card, "the card on show is the one the engine makes now")
        assertNull(PolicyWipeMarks(e.state).mark(origin, userId), "nothing is owed or counted of the stopped copy")
        assertNull(e.app.snapshot.policyWipe, "no notice says that the copy was removed, or that a change was not sent")
    }

    @Test fun withNoJumpMetTheRuleRunRemovesTheCopyAsTheRuleSays() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val gate = CompletableDeferred<Unit>()
        val run = e.heldUnderARuleRun(jump = false, gate)
        val (origin, userId) = e.account()
        val name = e.cacheName()
        assertFalse(ItemStore.RESTORED_STOP in run.refused, "rig: the pull met no jump, so it wrote no mark")
        assertNull(e.mark(), "rig: the copy at rest carries no mark")

        gate.complete(Unit)
        e.app.policyWipe.running?.join()
        assertFalse(e.app.policyWipe.lock.held, "rig: the run let go of the lock")
        assertTrue(name in e.files.deleted, "with no jump met, the rule's run removes the copy, as the rule forbids keeping it")
        assertNull(e.files.caches[name], "no copy stays at rest")
        assertEquals(false, e.app.copyStopRead(origin, userId), "nothing reads as stopped")
        val notice = assertNotNull(e.app.snapshot.policyWipe, "the removal has its notice")
        assertEquals(0, notice.notSent, "nothing was waiting, so nothing is counted as not sent")
    }

    /**
     * The whole run of a rule against copies, made while a pull of the copy is on its way, but with a file that cannot be
     * deleted then: the rules are read and forbid the copy, and their answer carries no number of a jump; the run counts
     * the copy, which stays at rest with its count. Then the copy's mark cannot be read for a while, and with [jump], the
     * server's change counter jumps before the pull is answered, so that pull's late mark marks nothing; without it, the
     * server is only one change ahead of the copy. Answers the writes refused after a close.
     */
    private suspend fun RestoredStopRig.Env.countedUnderARuleRun(jump: Boolean): List<String> {
        val refused = copyAtRestWhoseOpeningsClose()
        val (origin, userId) = account()
        val name = cacheName()
        val content = assertNotNull(app.content, "rig: the vault is open")
        server.rulesCarryJump = false
        var countedInTheRun = false
        server.during[WireRoute.SYNC] = {
            server.offlineCache = false
            files.failDelete = true
            withTimeout(10_000) {
                app.policies.fetch(app.clientFor(origin), instance.now)
                app.policyWipe.running?.join()
            }
            countedInTheRun = !app.policyWipe.lock.held && PolicyWipeMarks(state).mark(origin, userId)?.count != null
            files.failDelete = false
            files.markUnreadable += name
            if (jump) {
                server.rev += RestoredStopRig.JUMP
                server.lastJumpRev = server.rev
            } else {
                server.rev++
            }
        }
        runCatching { content.syncQuietly() }
        server.during.remove(WireRoute.SYNC)
        files.markUnreadable -= name
        assertTrue(countedInTheRun, "rig: the rule's run counted the copy and let go of the lock before the pull was answered")
        assertFalse(name in files.deleted, "rig: the copy's file could not be deleted, so the copy stays at rest")
        assertNotNull(PolicyWipeMarks(state).mark(origin, userId)?.count, "rig: the counted copy's removal waits")
        assertEquals(false, app.policies.get(origin)?.offlineCacheAllowed, "rig: the rules forbid the copy")
        assertNull(app.policies.get(origin)?.lastJumpRev, "rig: the rules' answer carries no number of a jump")
        return refused
    }

    @Test fun aJumpThePullMetAfterTheCountStopsTheCountedCopyBeforeItsRemoval() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val refused = e.countedUnderARuleRun(jump = true)
        val (origin, userId) = e.account()
        val name = e.cacheName()
        assertTrue(ItemStore.RESTORED_STOP in refused, "rig: the pull met the jump, and the closed copy refused its mark")
        assertNull(e.mark(), "rig: the late mark of that pull could not read the copy's mark, so the copy at rest carries none")

        e.app.policyWipe.atStart()
        e.app.policyWipe.counting?.join()
        assertFalse(name in e.files.deleted, "a counted copy whose pull met a jump is not deleted when its removal is taken up again")
        assertNotNull(e.files.caches[name], "the copy stays at rest")
        assertNotNull(e.mark(), "the copy at rest carries the mark of the stop")
        assertEquals(true, e.app.copyStopRead(origin, userId), "the copy at rest reads as stopped")
        assertNull(PolicyWipeMarks(e.state).mark(origin, userId), "nothing is owed or counted of the stopped copy")
        assertNull(e.app.snapshot.policyWipe, "no notice says that the copy was removed, or that a change was not sent")
    }

    @Test fun withNoJumpMetTheCountedCopyIsRemovedWhenItsRemovalIsTakenUpAgain() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val refused = e.countedUnderARuleRun(jump = false)
        val (origin, userId) = e.account()
        val name = e.cacheName()
        assertFalse(ItemStore.RESTORED_STOP in refused, "rig: the pull met no jump, so it wrote no mark")
        assertNull(e.mark(), "rig: the copy at rest carries no mark")

        e.app.policyWipe.atStart()
        e.app.policyWipe.counting?.join()
        assertTrue(name in e.files.deleted, "with no jump met, the counted copy is removed when its removal is taken up again, as the rule forbids keeping it")
        assertNull(e.files.caches[name], "no copy stays at rest")
        assertEquals(false, e.app.copyStopRead(origin, userId), "nothing reads as stopped")
        val notice = assertNotNull(e.app.snapshot.policyWipe, "the removal has its notice")
        assertEquals(0, notice.notSent, "nothing was waiting, so nothing is counted as not sent")
    }

    /**
     * The run of a rule against copies, with a pull of the copy on its way, as [heldUnderARuleRun] makes it but with no
     * hold: the vault stays open over the copy. The run waits at its read of the server's card right before its count
     * until [gate] opens; meanwhile the server's change counter jumps before the pull is answered, and the pull marks the
     * open copy. Answers the writes refused after a close.
     */
    private suspend fun RestoredStopRig.Env.openUnderARuleRun(gate: CompletableDeferred<Unit>): List<String> {
        val refused = copyAtRestWhoseOpeningsClose()
        val (origin, _) = account()
        val content = assertNotNull(app.content, "rig: the vault is open")
        server.rulesCarryJump = false
        var waitedInTheRun = false
        val readsBefore = server.seen.count { it == WireRoute.CLIENT_POLICY }
        // The read of the card at the run's count, as in [heldUnderARuleRun]; here it only waits.
        fun atTheCount() {
            server.during[WireRoute.INSTANCE] = {
                if (!app.policyWipe.lock.held || server.seen.count { it == WireRoute.CLIENT_POLICY } < readsBefore + 2) {
                    atTheCount()
                } else {
                    waitedInTheRun = true
                    gate.await()
                }
            }
        }
        server.during[WireRoute.SYNC] = {
            atTheCount()
            server.offlineCache = false
            withTimeout(10_000) { app.policies.fetch(app.clientFor(origin), instance.now) }
            server.rev += RestoredStopRig.JUMP
            server.lastJumpRev = server.rev
        }
        runCatching { content.syncQuietly() }
        server.during.remove(WireRoute.SYNC)
        server.during.remove(WireRoute.INSTANCE)
        assertTrue(waitedInTheRun, "rig: the run waits at its read of the card before its count, while it holds the lock")
        assertTrue(app.policyWipe.lock.held && app.policyWipe.running?.isActive == true, "rig: the rule's run still holds the lock")
        assertEquals(false, app.policies.get(origin)?.offlineCacheAllowed, "rig: the rules forbid the copy")
        assertNull(app.policies.get(origin)?.lastJumpRev, "rig: the rules' answer carries no number of a jump")
        return refused
    }

    @Test fun anOpenCopyWhosePullMetAJumpWhileTheRunHeldTheLockStaysStoppedWithNothingCounted() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val gate = CompletableDeferred<Unit>()
        val refused = e.openUnderARuleRun(gate)
        val (origin, userId) = e.account()
        val name = e.cacheName()
        val v = assertNotNull(e.app.vault, "rig: the vault is open")
        assertTrue(!v.closed && v.keptAtRest, "rig: the vault over the copy at rest is still open")
        assertFalse(ItemStore.RESTORED_STOP in refused, "rig: the open copy took the mark of its pull")
        assertNotNull(e.mark(), "rig: the pull met the jump, and the copy at rest carries the mark of the stop")
        assertNull(PolicyWipeMarks(e.state).mark(origin, userId)?.count, "rig: while the rule's run holds the lock, nothing is counted")

        gate.complete(Unit)
        e.app.policyWipe.running?.join()
        assertFalse(e.app.policyWipe.lock.held, "rig: the run let go of the lock")
        assertFalse(v.closed, "the vault open over a copy whose own pull met a jump while the rule's run held the lock is not closed")
        assertSame(v, e.app.vault, "the same vault stays open over the copy")
        assertTrue(v.items.stoppedAtJump, "the copy stays stopped")
        assertNull(PolicyWipeMarks(e.state).mark(origin, userId), "nothing is owed or counted of the stopped copy")
        assertFalse(name in e.files.deleted, "the copy is not deleted")
        assertEquals(true, e.app.copyStopRead(origin, userId), "the copy at rest reads as stopped")
        assertNull(e.app.snapshot.policyWipe, "no notice says that the copy was removed, or that a change was not sent")
    }

    /** What the rig left: the card on show at the hold, and the writes refused after a close. */
    private class Run(val card: HeldOperatorAccount, val refused: List<String>)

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
