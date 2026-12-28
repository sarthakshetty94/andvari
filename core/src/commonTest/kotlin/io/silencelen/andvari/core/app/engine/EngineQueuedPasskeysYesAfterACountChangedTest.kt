package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * Passkeys the iPhone's AutoFill extension made while andvari was locked wait in their own store, the only copy of their
 * private half. The deletion of the account, the forgetting after a deletion whose outcome is not known, and the removal
 * of an account held as its server's operator count the account's own by their outsides: a passkey made between the
 * question and the yes makes the yes refuse, nothing is sent or deleted, and the question is put again. The forgetting and
 * the removal keep them. A passkey that is not the account's (another server's, another account's, an entry whose outside
 * does not read) leaves the yes as it was. Read only through calls that exist before these questions counted passkeys.
 */
class EngineQueuedPasskeysYesAfterACountChangedTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val email = "alice@example.com"
    private val otherUser = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    private val elsewhere = "https://elsewhere.example"

    /** A passkey waiting for [userId] at [origin], as its outside reads; a count never opens the seal. */
    private fun InMemorySaveQueue.plant(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertNotNull(PasskeyQueue.outside(bytes), "rig: the outside reads")
        assertTrue(add(PasskeyQueue.newId(crypto), bytes), "rig: the passkey waits")
    }

    /** An entry whose outside does not read as one. */
    private fun InMemorySaveQueue.plantBroken() {
        assertTrue(add(PasskeyQueue.newId(crypto), "not an entry".encodeToByteArray()), "rig: the entry waits")
    }

    /** Whose passkeys wait, as (origin, user id), sorted. */
    private fun InMemorySaveQueue.waiting(): List<Pair<String, String>> =
        entries().values.map { assertNotNull(PasskeyQueue.outside(it)) }.map { it.origin to it.userId }.sortedBy { "${it.first}|${it.second}" }

    /** As [RestoredStopRig.env] makes a first process, its content handed [passkeys] as the extension's passkey store. */
    private fun envOver(passkeys: InMemorySaveQueue): Env {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, records, queue, passkeys = passkeys), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return Env(instance, server, files, state, secure, records, queue, consent, app, stop)
    }

    /** A session with its copy at rest whose deletion got no answer: the offer to forget the account stands. */
    private suspend fun unansweredDeletion(passkeys: InMemorySaveQueue): Pair<Env, Pair<String, String>> {
        val e = envOver(passkeys)
        e.copyAtRest()
        val (o, u) = e.account()
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(o, u, true)
        return e to (o to u)
    }

    @Test fun aPasskeyMadeBetweenTheQuestionOfTheForgettingAfterAnUnansweredDeletionAndItsYesMakesTheYesStale() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val (e, account) = unansweredDeletion(passkeys)
        val (o, u) = account
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        // Made after the question was read, before the yes reached the engine.
        passkeys.plant(o, u)
        assertEquals(PlainResult.STALE, e.app.forgetAfterUnknownDeletion(check), "the yes did not count the passkey: refused")
        assertNotNull(e.app.keeper.session, "the account is not forgotten")
        val again = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "the offer still stands")
        assertNotSame(check, again, "the question is put again, with the new count")
        assertEquals(PlainResult.DONE, e.app.forgetAfterUnknownDeletion(again), "the yes to that question forgets the account")
        assertEquals(listOf(OriginCanon.canonicalOrigin(o) to u), passkeys.waiting(), "and keeps the passkey")
    }

    @Test fun aPasskeyNotTheAccountsMadeAfterTheQuestionOfTheForgettingLeavesItsYesAsItWas() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val (e, account) = unansweredDeletion(passkeys)
        val (o, u) = account
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        passkeys.plant(elsewhere, u)
        passkeys.plant(o, otherUser)
        passkeys.plantBroken()
        assertEquals(PlainResult.DONE, e.app.forgetAfterUnknownDeletion(check), "nothing of the account's: the yes holds")
        assertEquals(3, passkeys.entries().size, "what waits stays")
    }

    private class Phone(val server: FakeInstance, val passkeys: InMemorySaveQueue, val app: EngineAppApi)

    /** A phone with no cache files, as the operator hold's own rig builds it, its content handed a passkey store of its own. */
    private fun phone(): Phone {
        val server = FakeInstance(crypto)
        val passkeys = InMemorySaveQueue()
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), MemoryDeviceState(), MemoryDeviceState(), crypto, { server.now },
                baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                contentStores = ContentStores(crypto, null, InMemorySaveQueue(), passkeys = passkeys)),
        ).also {
            it.linkPollMs = Long.MAX_VALUE
            it.start()
        }
        return Phone(server, passkeys, app)
    }

    /** A new account at the server, its vault open. */
    private suspend fun open(a: EngineAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups.get(it - 1) }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    /** A phone with its vault open and the deletion's question on show, and the account's id. */
    private suspend fun deletionOnShow(): Pair<Phone, String> {
        val p = phone()
        open(p.app)
        val me = assertNotNull(p.app.keeper.established).userId
        // The stand-in server keeps no deletion preview of its own: it answers this one (nothing blocks, no vault is left).
        p.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":[],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        assertEquals(PlainResult.DONE, p.app.settings.openDeletion(), "rig: the question opens")
        return p to me
    }

    @Test fun aPasskeyMadeBetweenTheDeletionsQuestionAndItsYesMakesTheYesStaleAndNothingIsSent() = runBlocking<Unit> {
        val (p, me) = deletionOnShow()
        val screen = assertNotNull(p.app.snapshot.account?.deletion, "rig: the question is on show")
        // Made for the account after the question was read, before the yes reached the engine.
        p.passkeys.plant(p.server.origin, me)
        // An empty password stops a yes that the count lets through, before anything is sent.
        assertEquals(DeletionResult.STALE, p.app.settings.deleteAccount(screen, email, "", null), "the yes did not count the passkey: refused")
        val again = assertNotNull(p.app.snapshot.account?.deletion, "the question is put again")
        assertNotSame(screen, again, "with the new count")
        assertEquals(DeletionResult.WRONG_PASSWORD, p.app.settings.deleteAccount(again, email, "", null), "the yes to that question goes past the count")
        assertNotNull(p.app.keeper.established, "nothing deleted: the account is still here")
        assertEquals(listOf(OriginCanon.canonicalOrigin(p.server.origin) to me), p.passkeys.waiting(), "the passkey still waits")
    }

    @Test fun aPasskeyNotTheAccountsMadeAfterTheDeletionsQuestionLeavesItsYesAsItWas() = runBlocking<Unit> {
        val (p, me) = deletionOnShow()
        val screen = assertNotNull(p.app.snapshot.account?.deletion, "rig: the question is on show")
        p.passkeys.plant(elsewhere, me)
        p.passkeys.plant(p.server.origin, otherUser)
        p.passkeys.plantBroken()
        assertEquals(DeletionResult.WRONG_PASSWORD, p.app.settings.deleteAccount(screen, email, "", null), "nothing of the account's: the yes goes past the count")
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

    /** A phone whose account is held as its server's operator, and that account's id. */
    private suspend fun heldPhone(): Pair<Phone, String> {
        val p = phone()
        open(p.app)
        val me = assertNotNull(p.app.keeper.established).userId
        holdNow(p)
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "rig: the account is held")
        return p to me
    }

    @Test fun aPasskeyMadeBetweenTheHeldOperatorAccountsCardAndItsRemovalStopsTheRemovalAndTheRemovalKeepsIt() = runBlocking<Unit> {
        val (p, me) = heldPhone()
        val held = p.app.held()
        // Made for the held account at its server after its card was shown, before the yes reached the engine.
        p.passkeys.plant(p.server.origin, me)
        assertEquals(PlainResult.STALE, p.app.entry.removeHeldOperatorAccount(held), "the yes did not count the passkey: refused")
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "the account is still held here")
        val again = p.app.held()
        assertNotSame(held, again, "the first screen shows the card again, with the new count")
        assertEquals(PlainResult.DONE, p.app.entry.removeHeldOperatorAccount(again), "the yes to that card removes the account")
        assertEquals(listOf(OriginCanon.canonicalOrigin(p.server.origin) to me), p.passkeys.waiting(), "and keeps the passkey")
    }

    @Test fun aPasskeyNotTheAccountsMadeAfterTheHeldOperatorAccountsCardLeavesItsRemovalAsItWas() = runBlocking<Unit> {
        val (p, me) = heldPhone()
        val held = p.app.held()
        p.passkeys.plant(elsewhere, me)
        p.passkeys.plant(p.server.origin, otherUser)
        p.passkeys.plantBroken()
        assertEquals(PlainResult.DONE, p.app.entry.removeHeldOperatorAccount(held), "nothing of the account's: the yes holds")
        assertEquals(3, p.passkeys.entries().size, "what waits stays")
    }
}
