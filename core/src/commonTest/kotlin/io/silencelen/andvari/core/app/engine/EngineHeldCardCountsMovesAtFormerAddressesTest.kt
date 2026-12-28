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
import io.silencelen.andvari.core.client.OriginCanon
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The removal of an account held as its server's operator also deletes the unfinished "Move everything" runs kept for it, at
 * its server and at its former addresses, where a followed move left it held. The card counts them each time it is made. So
 * where a run is kept at a former address after the card was shown, a yes given to that card answers STALE, and nothing is
 * deleted. The same holds where a run's record there can't be read; the card then can't tell the number. A run kept at an
 * address that is not a former address of the account (another account is held there) is not the removal's: the card on show
 * stays the one the engine makes, and a yes given to it is taken. Each record is written straight into the device's state: the
 * ones that can be read in the form that "Move everything" keeps. They are stand-ins: no known road on a device leaves a run at
 * either address. The cases use only calls that existed before the card counted the runs at former addresses.
 */
class EngineHeldCardCountsMovesAtFormerAddressesTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** An address the account was held at before a followed move: this phone keeps no pin for it. */
    private val former = OriginCanon.canonicalOrigin("https://former.example")

    /** An address that is not the account's: another account, [someoneElse], is held there. */
    private val elsewhere = OriginCanon.canonicalOrigin("https://elsewhere.example")
    private val someoneElse = "11111111-2222-4333-8444-555555555555"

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

    /** The card the first screen on show draws. */
    private fun EngineAppApi.cardOnShow(): HeldOperatorAccount = assertNotNull(at<EntryScreen.FirstRun>().heldAsOperator, "the account is held")

    /** Writes the record of an unfinished "Move everything" of [userId] at [at] into the device's state, as the vault does. */
    private fun keepMove(p: Phone, at: String, userId: String) {
        p.state.set(
            "${EngineSharedVaults.MOVE_PREFIX}$at|$userId|old-vault-1",
            kotlinx.serialization.json.Json.encodeToString(MoveRecord.serializer(), MoveRecord("planned-1", newVaultId = "new-vault-1")),
        )
    }

    private fun movesKept(p: Phone, at: String, userId: String): Int? = EngineSharedVaults.unfinishedMovesCounted(p.state, at, userId)

    @Test fun theHeldOperatorAccountsRemovalRefusesAYesGivenBeforeAMoveWasKeptAtAFormerAddress() = runBlocking<Unit> {
        val p = phone()
        open(p.app)
        val me = assertNotNull(p.app.keeper.established).userId
        // The account is still held at the address it had before a followed move.
        p.app.noteHeld(former, me)
        holdNow(p)
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "rig: the account is held")
        val held = p.app.cardOnShow()
        assertEquals(listOf(former), held.formerOrigins, "rig: the card knows that the removal takes the former address too")
        assertEquals(0, held.unsentChanges, "rig: nothing waits when the card is shown")
        keepMove(p, former, me)
        assertEquals(1, movesKept(p, former, me), "rig: an unfinished move kept at the former address after the card was shown")
        assertEquals(0, movesKept(p, p.server.origin, me), "rig: and none at the account's server")
        assertEquals(PlainResult.STALE, p.app.entry.removeHeldOperatorAccount(held), "the yes was given when no change was counted, and the move at the former address would go too")
        assertEquals(1, movesKept(p, former, me), "nothing is deleted: the move stays")
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "the account is still held here")
        val card = p.app.cardOnShow()
        assertEquals(1, card.unsentChanges, "the card on show now counts the move")
        assertSame(card, p.app.heldAsOperator(), "and it is the one the engine makes now")
    }

    /**
     * The record of a run at a former address can't be read, and the removal would delete it too. So the card says that it can't
     * tell how much waits. It gives no number, because that could be smaller than what goes.
     */
    @Test fun aRecordAtAFormerAddressThatCannotBeReadLeavesTheCountUnknownAndRefusesAnOlderYes() = runBlocking<Unit> {
        val p = phone()
        open(p.app)
        val me = assertNotNull(p.app.keeper.established).userId
        p.app.noteHeld(former, me)
        holdNow(p)
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "rig: the account is held")
        val held = p.app.cardOnShow()
        assertEquals(listOf(former), held.formerOrigins, "rig: the card knows that the removal takes the former address too")
        assertEquals(0, held.unsentChanges, "rig: nothing waits when the card is shown")
        val key = "${EngineSharedVaults.MOVE_PREFIX}$former|$me|old-vault-1"
        p.state.set(key, "not a record")
        assertNull(movesKept(p, former, me), "rig: after the card was shown, a record that can't be read lies at the former address")
        assertEquals(0, movesKept(p, p.server.origin, me), "rig: and none at the account's server")
        assertEquals(PlainResult.STALE, p.app.entry.removeHeldOperatorAccount(held), "the yes was given when no change was counted, and what the record holds would go too")
        assertEquals("not a record", p.state.get(key), "nothing is deleted: the record stays")
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "the account is still held here")
        val card = p.app.cardOnShow()
        assertNull(card.unsentChanges, "the card on show now says that it can't tell")
        assertSame(card, p.app.heldAsOperator(), "and it is the one the engine makes now")
    }

    @Test fun aMoveKeptAtAnAddressThatIsNotAFormerAddressOfTheAccountLeavesTheCardOnShow() = runBlocking<Unit> {
        val p = phone()
        open(p.app)
        val me = assertNotNull(p.app.keeper.established).userId
        // Another account is held at an address this account never had.
        p.app.noteHeld(elsewhere, someoneElse)
        holdNow(p)
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "rig: the account is held")
        assertEquals(listOf(someoneElse), p.app.heldAt(elsewhere), "rig: another account is held at the other address")
        val held = p.app.cardOnShow()
        assertEquals(emptyList<String>(), held.formerOrigins, "rig: the other address is not a former address of the account")
        assertEquals(0, held.unsentChanges, "rig: nothing waits when the card is shown")
        keepMove(p, elsewhere, me)
        assertEquals(1, movesKept(p, elsewhere, me), "rig: an unfinished move under the account's id kept at the other address after the card was shown")
        assertSame(held, p.app.heldAsOperator(), "the card the engine makes now is the one on show: the move at the other address is not the removal's")
        assertEquals(PlainResult.DONE, p.app.entry.removeHeldOperatorAccount(held), "a yes given to the card on show is taken")
        assertEquals(1, movesKept(p, elsewhere, me), "the removal leaves the move at the other address")
    }
}
