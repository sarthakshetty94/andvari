package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * Passkeys the iPhone's AutoFill extension made while andvari was locked wait in their own store, the only copy of their
 * private half. The forgetting of the earlier account counts that account's own by their outsides: one made between the
 * confirmation and the yes makes the yes forget nothing, and the confirmation is shown again. The forgetting keeps them.
 * A passkey that is not that account's (the account the server serves now, another server's, an entry whose outside does
 * not read) leaves the yes as it was. Read only through calls that exist before the forgetting counted passkeys.
 */
class EngineEarlierAccountPasskeysYesTest {
    private val crypto = createCryptoProvider()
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

    /** Whose passkeys wait, as (origin, user id), sorted; an entry whose outside does not read is left out. */
    private fun InMemorySaveQueue.waiting(): List<Pair<String, String>> =
        entries().values.mapNotNull { PasskeyQueue.outside(it) }.map { it.origin to it.userId }.sortedBy { "${it.first}|${it.second}" }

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
     * device. The earlier account as (origin, user id).
     */
    private suspend fun Env.remadeElsewhere(): Pair<String, String> {
        signUp()
        val earlier = account()
        assertEquals(PlainResult.DONE, app.signOut(), "rig: signed out")
        instance.accounts.remove(RestoredStopRig.EMAIL)
        RestoredStopRig.env(crypto, from = this, otherDevice = true).signUp()
        return earlier
    }

    /** The sign-in is refused with the offer, and its second step is on show: that step. */
    private suspend fun Env.confirming(): EarlierAccountKnown {
        assertEquals(SignInAnswer.IDENTITY_FAULT, app.entry.submitSignIn(signInScreen(), RestoredStopRig.EMAIL, RestoredStopRig.STRONG))
        assertTrue(app.entry.askToForgetEarlierAccount(assertNotNull(app.snapshot.earlierAccount, "rig: the offer stands")))
        val confirm = assertNotNull(app.snapshot.earlierAccount)
        assertTrue(confirm.confirming, "rig: the second step is on show")
        return confirm
    }

    @Test fun aPasskeyMadeBetweenTheConfirmationOfForgettingTheEarlierAccountAndItsYesForgetsNothing() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys)
        val (o, earlier) = e.remadeElsewhere()
        val confirm = e.confirming()
        // Made for the earlier account at its server after the confirmation was shown, before the yes reached the engine.
        passkeys.plant(o, earlier)
        assertEquals(
            ForgetEarlierResult.NOT_CONFIRMED, e.app.entry.forgetEarlierAccount(confirm),
            "the yes did not hear of the passkey: nothing is forgotten",
        )
        val again = assertNotNull(e.app.snapshot.earlierAccount, "the confirmation is shown again")
        assertNotSame(confirm, again, "with the new count")
        assertTrue(again.confirming)
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(again), "the yes to that confirmation forgets")
        assertEquals(listOf(OriginCanon.canonicalOrigin(o) to earlier), passkeys.waiting(), "and keeps the passkey")
    }

    @Test fun aSecondPasskeyMadeBetweenTheConfirmationAndItsYesForgetsNothing() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys)
        val (o, earlier) = e.remadeElsewhere()
        passkeys.plant(o, earlier)
        val confirm = e.confirming()
        passkeys.plant(o, earlier)
        assertEquals(
            ForgetEarlierResult.NOT_CONFIRMED, e.app.entry.forgetEarlierAccount(confirm),
            "the confirmation was shown with one, two wait now: nothing is forgotten",
        )
        val again = assertNotNull(e.app.snapshot.earlierAccount, "the confirmation is shown again")
        assertNotSame(confirm, again, "with the new count")
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(again), "the yes to that confirmation forgets")
        assertEquals(2, passkeys.waiting().size, "and keeps both")
    }

    @Test fun aPasskeyThatWaitedBeforeTheConfirmationWasShownLeavesTheYesAsItWas() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys)
        val (o, earlier) = e.remadeElsewhere()
        passkeys.plant(o, earlier)
        val confirm = e.confirming()
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm), "the count the confirmation was shown with holds: the yes forgets")
        assertEquals(listOf(OriginCanon.canonicalOrigin(o) to earlier), passkeys.waiting(), "the forgetting keeps the passkey")
    }

    @Test fun aPasskeyThatIsNotTheEarlierAccountsLeavesTheYesAsItWas() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys)
        val (o, earlier) = e.remadeElsewhere()
        val confirm = e.confirming()
        // The account the server serves now under the address, the earlier account at another server, and an entry whose
        // outside does not read: none of them is the earlier account's at this server.
        passkeys.plant(o, confirm.servedUserId)
        passkeys.plant(elsewhere, earlier)
        passkeys.plantBroken()
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm), "none of them is counted: the yes forgets")
        assertEquals(3, passkeys.entries().size, "and keeps every one")
    }
}
