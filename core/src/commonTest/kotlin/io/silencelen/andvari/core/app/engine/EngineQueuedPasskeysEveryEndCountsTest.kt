package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.StrictSaveQueueStore
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Passkeys the iPhone's AutoFill extension made while andvari was locked wait in their own store, the only copy of their
 * private half. The sign-out and "Forget this server" (at its address, and at a moved server's new address) count them by
 * their outsides and ask before they go on: the plain calls refuse, and a yes holds only for the count its question said.
 * Both ends keep them. A store whose listing cannot be read makes both ask, never count none. Where nothing of theirs
 * waits (another server's, or an entry whose outside does not read), nothing more is asked. Read only through calls that
 * exist before these questions counted passkeys.
 */
class EngineQueuedPasskeysEveryEndCountsTest {
    private val crypto = createCryptoProvider()
    private val otherUser = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    private val elsewhere = "https://elsewhere.example"
    private val moved = "https://moved.example"
    private val there = "0d0d0d0d-0000-4000-8000-000000000004"

    /** The extension's passkey store, whose listing throws while [failing]. */
    private class Passkeys(val inner: InMemorySaveQueue = InMemorySaveQueue()) : SaveQueueStore by inner, StrictSaveQueueStore {
        var failing = false
        override fun entriesOrThrow(): Map<String, ByteArray> {
            if (failing) throw IllegalStateException("the store cannot be listed now")
            return inner.entries()
        }
    }

    private class Phone(val e: Env, val passkeys: Passkeys)

    /** As [RestoredStopRig.env] makes a first process, its content handed [passkeys] as the extension's passkey store. */
    private fun envOver(passkeys: Passkeys): Env {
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

    /** A session with its copy at rest and everything synced, over a passkey store of its own. */
    private suspend fun ready(): Phone {
        val passkeys = Passkeys()
        val e = envOver(passkeys)
        e.copyAtRest()
        return Phone(e, passkeys)
    }

    /** A passkey waiting for [userId] at [origin], as its outside reads; a count never opens the seal. */
    private fun Phone.plant(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertNotNull(PasskeyQueue.outside(bytes), "rig: the outside reads")
        assertTrue(passkeys.add(PasskeyQueue.newId(crypto), bytes), "rig: the passkey waits")
    }

    /** An entry whose outside does not read as one. */
    private fun Phone.plantBroken() {
        assertTrue(passkeys.add(PasskeyQueue.newId(crypto), "not an entry".encodeToByteArray()), "rig: the entry waits")
    }

    /** Whose passkeys wait, as (origin, user id), sorted. */
    private fun Phone.waiting(): List<Pair<String, String>> =
        passkeys.inner.entries().values.map { assertNotNull(PasskeyQueue.outside(it)) }.map { it.origin to it.userId }.sortedBy { "${it.first}|${it.second}" }

    @Test fun aWaitingPasskeyMakesTheSignOutAskAndItsYesKeepsIt() = runBlocking<Unit> {
        val p = ready()
        val (o, u) = p.e.account()
        p.plant(o, u)
        val check = assertNotNull(p.e.app.signOutCheck())
        assertTrue(check.needsConfirmation, "a passkey waits for the account: the sign-out asks")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, p.e.app.signOut(), "never without a yes to a check that counted it")
        assertNotNull(p.e.app.keeper.session, "still signed in")
        assertEquals(PlainResult.DONE, p.e.app.signOutConfirmed(check), "the yes to the question that counted it signs out")
        assertNull(p.e.app.keeper.session, "signed out")
        assertEquals(listOf(OriginCanon.canonicalOrigin(o) to u), p.waiting(), "the sign-out keeps the passkey")
    }

    @Test fun aPasskeyMadeAfterTheSignOutsQuestionRefusesItsYes() = runBlocking<Unit> {
        val p = ready()
        val (o, u) = p.e.account()
        p.plant(o, u)
        val check = assertNotNull(p.e.app.signOutCheck())
        // Made after the question was read, before the yes reached the engine.
        p.plant(o, u)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, p.e.app.signOutConfirmed(check), "the yes did not count the second passkey: refused")
        assertNotNull(p.e.app.keeper.session, "still signed in")
        val again = assertNotNull(p.e.app.signOutCheck())
        assertNotSame(check, again, "the question is put again, with the new count")
        assertEquals(PlainResult.DONE, p.e.app.signOutConfirmed(again), "the yes to that question signs out")
        assertEquals(2, p.waiting().size, "and keeps both")
    }

    @Test fun forgetThisServerCountsEveryAccountsPasskeysThereAndKeepsThem() = runBlocking<Unit> {
        val p = ready()
        val (o, u) = p.e.account()
        p.plant(o, u)
        p.plant(o, otherUser)
        p.plant(elsewhere, u)
        val instance = assertNotNull(p.e.app.snapshot.instance)
        val check = assertNotNull(p.e.app.instance.forgetServerCheck(instance))
        assertTrue(check.needsConfirmation, "passkeys wait for accounts of this server: the forgetting asks")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, p.e.app.instance.forgetServer(instance), "never without a yes to a check that counted them")
        assertNotNull(p.e.app.keeper.session, "the server is not forgotten")
        assertEquals(PlainResult.DONE, p.e.app.instance.forgetServerConfirmed(check), "the yes to the question that counted them forgets")
        val c = OriginCanon.canonicalOrigin(o)
        val all = listOf(c to u, c to otherUser, OriginCanon.canonicalOrigin(elsewhere) to u).sortedBy { "${it.first}|${it.second}" }
        assertEquals(all, p.waiting(), "the forgetting keeps every one")
    }

    @Test fun aPasskeyMadeBetweenTheQuestionOfForgetThisServerAndItsYesMakesTheYesStale() = runBlocking<Unit> {
        val p = ready()
        val (o, _) = p.e.account()
        val check = assertNotNull(p.e.app.instance.forgetServerCheck(assertNotNull(p.e.app.snapshot.instance)))
        // Made for another account of this server after the question was read, before the yes reached the engine.
        p.plant(o, otherUser)
        assertEquals(PlainResult.STALE, p.e.app.instance.forgetServerConfirmed(check), "the yes did not hear of the passkey: refused")
        assertNotNull(p.e.app.keeper.session, "the server is not forgotten")
        val again = assertNotNull(p.e.app.instance.forgetServerCheck(assertNotNull(p.e.app.snapshot.instance)))
        assertNotSame(check, again, "the question is put again")
        assertTrue(again.needsConfirmation, "with the new count")
        assertEquals(PlainResult.DONE, p.e.app.instance.forgetServerConfirmed(again), "the yes to that question forgets")
        assertEquals(listOf(OriginCanon.canonicalOrigin(o) to otherUser), p.waiting(), "and keeps the passkey")
    }

    /** The operator signs the next card of [s]'s chain, at [origin]. */
    private fun nextCard(s: FakeInstance, origin: String) {
        s.cards += io.silencelen.andvari.core.trust.InstanceCard.sign(
            crypto, s.operatorSign,
            io.silencelen.andvari.core.trust.CardFields(
                s.instanceId, s.cards.size.toLong(), io.silencelen.andvari.core.trust.SignedFrame.hash(crypto, s.cards.last()), origin, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", io.silencelen.andvari.core.crypto.Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp,
                s.now - 10_000 + s.cards.size * 1_000L,
            ),
        )
    }

    /**
     * This device pins a server at [moved] and holds another account's copy there, with nothing waiting in it; the session's
     * server signs a move there. The card on show, refreshed and a follow tried: refused because this device pins the new
     * address already.
     */
    private suspend fun Phone.pinnedThere(): InstanceCardState.Moved {
        val store = PinStore(e.state)
        store.put(assertNotNull(store.get(e.server.origin)).copy(origin = moved, instanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"))
        e.files.open(EngineVault.cacheName(e.app, moved, there), there).close()
        e.app.noteHeld(moved, there)
        nextCard(e.server.instance, moved)
        (e.app.instance as EngineInstance).refresh()
        val first = assertIs<InstanceCardState.Moved>(e.app.snapshot.instance!!.card)
        assertEquals(MoveResult.ALREADY_PINNED_THERE, e.app.instance.followMove(first))
        return onShow()
    }

    private fun Phone.onShow(): InstanceCardState.Moved {
        val card = assertIs<InstanceCardState.Moved>(e.app.snapshot.instance!!.card)
        assertTrue(card.alreadyPinnedThere)
        assertEquals(moved, card.toOrigin)
        return card
    }

    @Test fun aPasskeyMadeBetweenTheQuestionAtTheNewAddressAndItsYesMakesTheYesStale() = runBlocking<Unit> {
        val p = ready()
        val card = p.pinnedThere()
        p.plant(moved, there)
        val check = assertNotNull(p.e.app.instance.forgetServerAtNewAddressCheck(card))
        // Made for another account there after the question was read, before the yes reached the engine.
        p.plant(moved, otherUser)
        assertEquals(PlainResult.STALE, p.e.app.instance.forgetServerAtNewAddressConfirmed(check), "the yes did not hear of the second passkey: refused")
        val again = assertNotNull(p.e.app.instance.forgetServerAtNewAddressCheck(p.onShow()), "the server there is not forgotten")
        assertNotSame(check, again, "the question is put again")
        assertEquals(PlainResult.DONE, p.e.app.instance.forgetServerAtNewAddressConfirmed(again), "the yes to that question forgets the server there")
        assertEquals(2, p.waiting().size, "and keeps both passkeys")
    }

    @Test fun aPasskeyStoreThatCannotBeListedMakesBothEndsAskNeverCountsNone() = runBlocking<Unit> {
        val p = ready()
        p.passkeys.failing = true
        assertTrue(assertNotNull(p.e.app.signOutCheck()).needsConfirmation, "the sign-out cannot tell: it asks")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, p.e.app.signOut(), "and the sign-out that asks nothing refuses")
        val instance = assertNotNull(p.e.app.snapshot.instance)
        assertTrue(assertNotNull(p.e.app.instance.forgetServerCheck(instance)).needsConfirmation, "nor can the forgetting tell: it asks")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, p.e.app.instance.forgetServer(instance), "and the forgetting that asks nothing refuses")
        assertNotNull(p.e.app.keeper.session, "nothing ended")
    }

    @Test fun nothingOfTheAccountsWaitingTheSignOutAsksNothingMoreAndWhatWaitsStays() = runBlocking<Unit> {
        val p = ready()
        val (_, u) = p.e.account()
        // Another server's passkey for the same id, and an entry whose outside does not read: neither is counted.
        p.plant(elsewhere, u)
        p.plantBroken()
        assertFalse(assertNotNull(p.e.app.signOutCheck()).needsConfirmation, "nothing of the account's waits: nothing more to ask")
        assertEquals(PlainResult.DONE, p.e.app.signOut(), "one step")
        assertEquals(2, p.passkeys.inner.entries().size, "what waits stays")
    }

    @Test fun nothingWaitingAtTheServerTheForgettingAsksNothingMoreAndWhatWaitsStays() = runBlocking<Unit> {
        val p = ready()
        val (_, u) = p.e.account()
        p.plant(elsewhere, u)
        p.plantBroken()
        val instance = assertNotNull(p.e.app.snapshot.instance)
        assertFalse(assertNotNull(p.e.app.instance.forgetServerCheck(instance)).needsConfirmation, "nothing waits at this server: nothing more to ask")
        assertEquals(PlainResult.DONE, p.e.app.instance.forgetServer(instance), "one step")
        assertEquals(2, p.passkeys.inner.entries().size, "what waits stays")
    }
}
