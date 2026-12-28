package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * A phone that holds an account as its server's operator counts, at the hold, every change the account's removal
 * deletes, as a sign-out counts them, not only the queue: an unfinished "Move everything" with nothing queued is a change
 * the removal deletes, so the confirmation never says that none is lost. Read only through calls that exist before the
 * hold counted more than the queue; the line key is named as text.
 */
class EngineOperatorHeldCountsWhatGoesTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class Env(val server: FakeInstance, val state: MemoryDeviceState, val app: EngineAppApi)

    /** A phone with no cache files, as the operator hold's own rig builds it. */
    private fun env(): Env {
        val server = FakeInstance(crypto)
        val transport = BearerTransport(mapOf(server.origin to server))
        val state = MemoryDeviceState()
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", transport, state, MemoryDeviceState(), crypto, { server.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            it.linkPollMs = Long.MAX_VALUE
            it.start()
        }
        return Env(server, state, app)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** A new account at the server, its vault open. */
    private suspend fun open(a: EngineAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups.get(it - 1) }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    /** The newest card names the open account as the operator, and this phone checks it now: the hold, its vault open. */
    private suspend fun holdNow(e: Env) {
        val me = assertNotNull(e.app.keeper.session).userId
        val signing = assertNotNull(e.app.keeper.established).account.signing.publicKey
        val s = e.server
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                me, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        e.app.instancePart.refresh()
    }

    private fun EngineAppApi.held(): HeldOperatorAccount = assertNotNull(at<EntryScreen.FirstRun>().heldAsOperator, "the account is held")

    private fun movesKept(e: Env, me: String): Int? = EngineSharedVaults.unfinishedMovesCounted(e.state, e.server.origin, me)

    /** An unfinished "Move everything" of the account, as a run cut short keeps it, with nothing in the queue. */
    @Test fun anUnfinishedMoveWithNothingQueuedIsCountedAtTheHold() = runBlocking<Unit> {
        val e = env()
        open(e.app)
        val me = assertNotNull(e.app.keeper.session).userId
        e.state.set(
            "${EngineSharedVaults.MOVE_PREFIX}${e.server.origin}|$me|old-vault-1",
            kotlinx.serialization.json.Json.encodeToString(MoveRecord.serializer(), MoveRecord("planned-1", newVaultId = "new-vault-1")),
        )
        assertEquals(1, movesKept(e, me), "rig: one unfinished move is kept")
        holdNow(e)
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase, "rig: the account is held")
        assertEquals(1, movesKept(e, me), "rig: the hold deletes nothing")
        val held = e.app.held()
        // The queue alone counts 0 here, and the confirmation then says that 0 changes are lost.
        assertNotEquals(0, held.unsentChanges, "the unfinished move is a change the removal deletes")
        assertFalse(
            held.removeLine.key.name == "OPERATOR_HELD_REMOVE_LOSES" && held.removeLine.values.lastOrNull() == "0",
            "never \"0 changes\" over it: ${held.removeLine.key} ${held.removeLine.values}",
        )
        assertEquals(1, held.unsentChanges, "counted as a sign-out counts it: one")
        // The removal deletes the move, as the confirmation says.
        assertEquals(PlainResult.DONE, e.app.entry.removeHeldOperatorAccount(held))
        assertEquals(0, movesKept(e, me), "the removal deletes the unfinished move")
    }

    /** Nothing queued and nothing kept: none, and the confirmation's words as before. */
    @Test fun twin_nothingQueuedAndNothingKeptCountsNone() = runBlocking<Unit> {
        val e = env()
        open(e.app)
        val me = assertNotNull(e.app.keeper.session).userId
        assertEquals(0, movesKept(e, me), "rig: no move kept")
        holdNow(e)
        val held = e.app.held()
        assertEquals(0, held.unsentChanges)
        assertEquals("OPERATOR_HELD_REMOVE_LOSES", held.removeLine.key.name)
        assertEquals("0", held.removeLine.values.lastOrNull())
    }
}
