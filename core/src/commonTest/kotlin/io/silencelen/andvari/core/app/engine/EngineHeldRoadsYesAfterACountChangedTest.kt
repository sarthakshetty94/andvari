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
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * A yes given to a question that deletes what this device keeps holds only for what the question said: where a count
 * changes between the question and the yes, the yes answers STALE and nothing is deleted. The forgetting after an
 * unanswered deletion, over a vault kept under Recently removed whose count goes from one to two; the removal of an
 * account held as its server's operator, over an unfinished "Move everything" kept after the card was shown. Read only
 * through calls that exist before these questions counted kept vaults and kept moves.
 */
class EngineHeldRoadsYesAfterACountChangedTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** A vault kept under Recently removed, with no change parked in it, so the count of changes stays as it was. */
    private fun kept(id: String) =
        HeldVaultRecord(WireVault(id, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, emptyList(), Long.MAX_VALUE)

    @Test fun theForgettingAfterAnUnansweredDeletionRefusesAYesGivenBeforeAnotherVaultWasKept() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val name = e.cacheName()
        val cache = assertNotNull(e.files.caches[name], "rig: the copy at rest")
        cache.putHeld(kept("kept-vault-1"))
        val (origin, userId) = e.account()
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(origin, userId, true)
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        assertEquals(0, check.unsentChanges, "rig: no change waits, and none is parked in the kept vaults")
        cache.putHeld(kept("kept-vault-2"))
        assertEquals(2, cache.heldVaults().size, "rig: a second vault kept after the question")
        assertEquals(PlainResult.STALE, e.app.forgetAfterUnknownDeletion(check), "the yes was for one kept vault, and two go now")
        assertFalse(name in e.files.deleted, "nothing is deleted: the copy stays")
        assertEquals(2, assertNotNull(e.files.caches[name], "the copy stays at rest").heldVaults().size, "both kept vaults stay")
        val now = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "the offer still stands")
        assertNotSame(check, now, "the question is asked again with what holds now")
        assertEquals(PlainResult.DONE, e.app.forgetAfterUnknownDeletion(now))
        assertTrue(name in e.files.deleted, "the yes to what holds deletes the copy with its kept vaults")
    }

    private class Phone(val server: FakeInstance, val state: MemoryDeviceState, val app: EngineAppApi)

    /** A phone with no cache files, as the operator hold's own rig builds it. */
    private fun phone(): Phone {
        val server = FakeInstance(crypto)
        val state = MemoryDeviceState()
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), state, MemoryDeviceState(), crypto, { server.now },
                baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also {
            it.linkPollMs = Long.MAX_VALUE
            it.start()
        }
        return Phone(server, state, app)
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

    /** The newest card names the open account as the operator, and this phone checks it now: the hold. */
    private suspend fun holdNow(p: Phone) {
        val me = assertNotNull(p.app.keeper.established).userId
        val signing = assertNotNull(p.app.keeper.established).account.signing.publicKey
        val s = p.server
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                me, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        p.app.instancePart.refresh()
    }

    private fun EngineAppApi.held(): HeldOperatorAccount = assertNotNull(at<EntryScreen.FirstRun>().heldAsOperator, "the account is held")

    private fun movesKept(p: Phone, me: String): Int? = EngineSharedVaults.unfinishedMovesCounted(p.state, p.server.origin, me)

    @Test fun theHeldOperatorAccountsRemovalRefusesAYesGivenBeforeAMoveWasKept() = runBlocking<Unit> {
        val p = phone()
        open(p.app)
        val me = assertNotNull(p.app.keeper.established).userId
        holdNow(p)
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "rig: the account is held")
        val held = p.app.held()
        assertEquals(0, held.unsentChanges, "rig: nothing waits when the card is shown")
        p.state.set(
            "${EngineSharedVaults.MOVE_PREFIX}${p.server.origin}|$me|old-vault-1",
            kotlinx.serialization.json.Json.encodeToString(MoveRecord.serializer(), MoveRecord("planned-1", newVaultId = "new-vault-1")),
        )
        assertEquals(1, movesKept(p, me), "rig: an unfinished move kept after the card was shown")
        assertEquals(PlainResult.STALE, p.app.entry.removeHeldOperatorAccount(held), "the yes was for no change lost, and one goes now")
        assertEquals(1, movesKept(p, me), "nothing is deleted: the move stays")
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "the account is still held here")
        assertNotNull(p.app.at<EntryScreen.FirstRun>().heldAsOperator, "its card still stands")
    }
}
