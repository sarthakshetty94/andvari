package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The engine's confirmation of forgetting the earlier account counts the passkeys the iPhone's AutoFill extension made
 * for that account that wait, by their outsides only, and no other's; it says them right before its last line and never
 * says then that every change was synced. Shown again after a yes that came too late, it says the new count.
 */
class EngineEarlierAccountPasskeysCountedTest {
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

    @Test fun theConfirmationCountsTheEarlierAccountsOwnPasskeysAndSaysThemRightBeforeItsLastLine() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys)
        val (o, earlier) = e.remadeElsewhere()
        passkeys.plant(o, earlier)
        passkeys.plant(elsewhere, earlier)
        passkeys.plantBroken()
        val confirm = e.confirming()
        assertEquals(1, confirm.queuedPasskeys, "the earlier account's own at its server, by their outsides")
        val keys = confirm.confirmLinesWith(0).map { it.key }
        assertEquals(CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS, keys.last(), "the line that it cannot be undone stays last")
        assertEquals(CopyKey.REMADE_ACCOUNT_PASSKEYS_KEPT_ONE, keys[keys.size - 2], "the passkeys' line right before it")
        assertFalse(
            CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT in keys || CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT_KEPT in keys,
            "never that every change was synced while one waits",
        )
        // Made for the account the server serves now: not the earlier account's, so the count the confirmation said holds.
        passkeys.plant(o, confirm.servedUserId)
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm), "the yes forgets")
        assertEquals(4, passkeys.entries().size, "and keeps every one")
    }

    @Test fun theConfirmationShownAgainSaysThePasskeyMadeBeforeTheYes() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys)
        val (o, earlier) = e.remadeElsewhere()
        val confirm = e.confirming()
        assertEquals(0, confirm.queuedPasskeys)
        assertNull(confirm.passkeysLine, "none waits: no line")
        passkeys.plant(o, earlier)
        assertEquals(ForgetEarlierResult.NOT_CONFIRMED, e.app.entry.forgetEarlierAccount(confirm), "the yes did not hear of the passkey")
        val again = assertNotNull(e.app.snapshot.earlierAccount, "the confirmation is shown again")
        assertEquals(1, again.queuedPasskeys, "with the new count")
        assertEquals(CopyKey.REMADE_ACCOUNT_PASSKEYS_KEPT_ONE, again.passkeysLine?.key)
        assertEquals(CopyKey.REMADE_ACCOUNT_PASSKEYS_KEPT_ONE, again.confirmLinesWith(0).let { it[it.size - 2].key }, "right before its last line")
    }
}
