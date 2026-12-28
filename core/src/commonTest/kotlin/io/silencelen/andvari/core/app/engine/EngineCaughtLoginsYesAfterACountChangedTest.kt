package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * A yes to a question that deletes the logins the phone caught holds only for the count that question said: a login
 * caught between the question and the yes makes the yes refuse, nothing is deleted, and the question is put again. The
 * forgetting after a deletion whose outcome is not known answers STALE; the forgetting of the earlier account answers
 * NOT_CONFIRMED and shows its confirmation again; the removal of an account held as its server's operator answers STALE,
 * and the first screen shows its card again. Read only through calls that exist before these questions counted caught
 * logins.
 */
class EngineCaughtLoginsYesAfterACountChangedTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))

    /** An entry of the extensions' queue filed for [userId] at [origin], as the AutoFill extension files one. */
    private fun SaveQueueStore.entryOf(origin: String, userId: String) {
        val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA"))
        assertTrue(add(SaveQueue.newId(crypto), bytes))
    }

    /** Whose entries wait in the queue, as (origin, user id). */
    private fun SaveQueueStore.queuedFor(): List<Pair<String, String>> =
        entries().values.map { assertNotNull(QueueEntries.decode(it)) }.map { it.origin to it.userId }

    @Test fun aLoginCaughtBetweenTheQuestionOfTheForgettingAfterAnUnansweredDeletionAndItsYesStopsTheYes() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val name = e.cacheName()
        val (o, u) = e.account()
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(o, u, true)
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        // Caught after the question was read, before the yes reached the engine.
        assertEquals(SaveQueued.QUEUED, ContentCapture.queue(e.queue, crypto, site, "caught@example.com", "caught-pass", e.instance.now))
        assertEquals(PlainResult.STALE, e.app.forgetAfterUnknownDeletion(check), "the yes did not hear of the login: refused")
        assertFalse(name in e.files.deleted, "nothing deleted: the copy stays")
        assertEquals(listOf(OriginCanon.canonicalOrigin(o) to u), e.queue.queuedFor(), "nothing deleted: the login still waits")
        assertNotNull(e.app.keeper.session, "the account is not forgotten")
        val again = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "the offer still stands")
        assertNotSame(check, again, "the question is put again, with the new count")
        assertEquals(PlainResult.DONE, e.app.forgetAfterUnknownDeletion(again), "the yes to that question forgets the account")
        assertTrue(e.queue.queuedFor().isEmpty(), "and takes the login it counted")
    }

    /** From the first screen to the password screen of a sign-in at the rig's server. */
    private suspend fun Env.signInScreen(): EntryScreen.SignIn {
        val a = app
        a.entry.openSignIn(a.at())
        a.entry.openPasswordSignIn(a.at())
        assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), instance.origin))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        return a.at()
    }

    /**
     * The account was made here and signed out; then it was deleted and made again under the same address on another
     * device. The sign-in is refused with the offer, and its second step is on show. The earlier account as (origin, user
     * id).
     */
    private suspend fun Env.confirmingTheEarlierAccount(): Pair<String, String> {
        signUp()
        val (origin, earlier) = account()
        assertEquals(PlainResult.DONE, app.signOut(), "rig: signed out")
        instance.accounts.remove(RestoredStopRig.EMAIL)
        RestoredStopRig.env(crypto, from = this, otherDevice = true).signUp()
        assertEquals(SignInAnswer.IDENTITY_FAULT, app.entry.submitSignIn(signInScreen(), RestoredStopRig.EMAIL, RestoredStopRig.STRONG))
        assertTrue(app.entry.askToForgetEarlierAccount(assertNotNull(app.snapshot.earlierAccount, "rig: the offer stands")))
        assertTrue(assertNotNull(app.snapshot.earlierAccount).confirming, "rig: the second step is on show")
        return origin to earlier
    }

    @Test fun aLoginCaughtBetweenTheConfirmationOfForgettingTheEarlierAccountAndItsYesForgetsNothing() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val (o, earlier) = e.confirmingTheEarlierAccount()
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        // Filed for the earlier account at its server after the confirmation was shown, before the yes reached the engine.
        e.queue.entryOf(o, earlier)
        assertEquals(
            ForgetEarlierResult.NOT_CONFIRMED, e.app.entry.forgetEarlierAccount(confirm),
            "the yes did not hear of the login: nothing is forgotten",
        )
        assertEquals(listOf(OriginCanon.canonicalOrigin(o) to earlier), e.queue.queuedFor(), "the login still waits")
        val again = assertNotNull(e.app.snapshot.earlierAccount, "the confirmation is shown again")
        assertNotSame(confirm, again, "with the new count")
        assertTrue(again.confirming)
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(again), "the yes to that confirmation forgets")
        assertTrue(e.queue.queuedFor().isEmpty(), "and takes the login it counted")
    }

    private class Phone(val server: FakeInstance, val queue: InMemorySaveQueue, val app: EngineAppApi)

    /** A phone with no cache files, as the operator hold's own rig builds it, with the extensions' queue. */
    private fun phone(): Phone {
        val server = FakeInstance(crypto)
        val queue = InMemorySaveQueue()
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), MemoryDeviceState(), MemoryDeviceState(), crypto, { server.now },
                baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                contentStores = ContentStores(crypto, null, queue)),
        ).also {
            it.linkPollMs = Long.MAX_VALUE
            it.start()
        }
        return Phone(server, queue, app)
    }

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

    @Test fun aLoginCaughtBetweenTheHeldOperatorAccountsCardAndItsRemovalStopsTheRemoval() = runBlocking<Unit> {
        val p = phone()
        open(p.app)
        val me = assertNotNull(p.app.keeper.established).userId
        holdNow(p)
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "rig: the account is held")
        val held = p.app.held()
        // Filed for the held account at its server after its card was shown, before the yes reached the engine.
        p.queue.entryOf(p.server.origin, me)
        assertEquals(PlainResult.STALE, p.app.entry.removeHeldOperatorAccount(held), "the yes did not hear of the login: refused")
        assertEquals(listOf(OriginCanon.canonicalOrigin(p.server.origin) to me), p.queue.queuedFor(), "nothing deleted: the login still waits")
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "the account is still held here")
        val again = p.app.held()
        assertNotSame(held, again, "the first screen shows the card again, with the new count")
        assertEquals(PlainResult.DONE, p.app.entry.removeHeldOperatorAccount(again), "the yes to that card removes the account")
        assertTrue(p.queue.queuedFor().isEmpty(), "and takes the login it counted")
    }
}
