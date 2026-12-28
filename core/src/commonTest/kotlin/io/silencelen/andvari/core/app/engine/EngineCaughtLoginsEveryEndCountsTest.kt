package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.ForgetEarlier
import io.silencelen.andvari.core.crypto.createCryptoProvider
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
 * Every question that deletes the logins the phone caught counts what its end deletes, and its yes deletes nothing it did
 * not count. The forgetting of the earlier account that a stop cut takes only that account's at the next start. A login
 * left under a former address of the account (where a followed move's carry could not file it again) is counted by the
 * sign-out's question, whose end takes it there. A login caught between the question of "Forget this server", or of the
 * server at a moved server's new address, and its yes makes the yes refuse, with nothing deleted.
 */
class EngineCaughtLoginsEveryEndCountsTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))
    private val otherUser = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    private val former = OriginCanon.canonicalOrigin("https://former.example")
    private val moved = "https://moved.example"
    private val there = "0d0d0d0d-0000-4000-8000-000000000004"

    private fun Env.capture(password: String): SaveQueued = ContentCapture.queue(queue, crypto, site, "caught@example.com", password, instance.now)

    private fun Env.entryOf(origin: String, userId: String) {
        val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA"))
        assertTrue(queue.add(SaveQueue.newId(crypto), bytes))
    }

    private fun Env.queuedFor(): List<Pair<String, String>> =
        queue.entries().values.map { assertNotNull(QueueEntries.decode(it)) }.map { it.origin to it.userId }.sortedBy { "${it.first}|${it.second}" }

    @Test fun aCutForgettingOfTheEarlierAccountTakesOnlyThatAccountsCaughtLogins() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        assertEquals(SaveQueued.QUEUED, e.capture("caught-pass"))
        e.entryOf(o, otherUser)
        val c = OriginCanon.canonicalOrigin(o)
        assertEquals(listOf(c to u, c to otherUser).sortedBy { "${it.first}|${it.second}" }, e.queuedFor(), "two accounts' logins wait at one server")
        val kept = assertNotNull(e.app.keeper.session)
        e.app.lock()
        // The cut: the keeper's part of the forgetting ran (its end is recorded), the deletion that follows it did not.
        assertIs<ForgetEarlier.Forgotten>(e.app.keeper.forgetEarlierAccount(kept.origin, kept.emailNorm, kept.userId))
        e.app.close()
        val next = RestoredStopRig.env(crypto, from = e)
        assertEquals(listOf(c to otherUser), next.queuedFor(), "the other account's login stays")
    }

    @Test fun aLoginLeftUnderAFormerAddressIsCountedAndTheSignOutThatAsksNothingRefuses() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (_, u) = e.account()
        // What a followed move leaves where its carry could not file an entry again: the account still held at the old
        // address, which keeps no pin, and the entry under that address.
        e.app.noteHeld(former, u)
        e.entryOf(former, u)
        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(1, check.caughtLoginsWaiting(e.queue), "the question counts the login under the former address")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut(), "never without a yes to a check that counted it")
        assertEquals(listOf(former to u), e.queuedFor(), "nothing deleted unsaid")
        assertNotNull(e.app.keeper.session, "still signed in")
        val again = assertNotNull(e.app.signOutCheck())
        assertTrue(again.needsConfirmation)
        e.app.signOutConfirmed(again)
        assertNull(e.app.keeper.session, "the yes to the question that counted it signs out")
        assertEquals(emptyList(), e.queuedFor(), "and its end takes the login there, as the count said")
    }

    @Test fun aLoginCaughtBetweenTheQuestionOfForgetThisServerAndItsYesStopsTheYes() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        // Caught after the question was read, before the yes reached the engine.
        assertEquals(SaveQueued.QUEUED, e.capture("caught-pass"))
        assertEquals(PlainResult.STALE, e.app.instance.forgetServerConfirmed(check), "the yes did not hear of the login: refused")
        assertEquals(listOf(OriginCanon.canonicalOrigin(o) to u), e.queuedFor(), "nothing deleted: the login still waits")
        assertNotNull(e.app.keeper.session, "the server is not forgotten")
        val again = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertNotSame(check, again, "the question is put again")
        assertTrue(again.needsConfirmation, "with the new count")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(again), "the yes to that question forgets")
        assertEquals(emptyList(), e.queuedFor(), "and takes the login it counted")
    }

    @Test fun aLoginWaitingRefusesTheForgetThisServerThatAsksNothing() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        val before = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertFalse(before.needsConfirmation, "nothing else to ask about")
        assertEquals(SaveQueued.QUEUED, e.capture("caught-pass"))
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)), "never without a yes to a check that counted it")
        assertEquals(listOf(OriginCanon.canonicalOrigin(o) to u), e.queuedFor(), "nothing deleted")
        assertNotNull(e.app.keeper.session, "the server is not forgotten")
    }

    private class Bed(val e: Env, val store: PinStore)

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
     * A session with its copy at rest; this device pins a server at [moved] and holds another account's copy there, with
     * nothing waiting in it; the session's server signs a move there.
     */
    private fun bed(): Bed = runBlocking {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val store = PinStore(e.state)
        store.put(assertNotNull(store.get(e.server.origin)).copy(origin = moved, instanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"))
        e.files.open(EngineVault.cacheName(e.app, moved, there), there).close()
        e.app.noteHeld(moved, there)
        nextCard(e.server.instance, moved)
        Bed(e, store)
    }

    /** The card on show, refreshed and a follow tried: refused because this device pins the new address already. */
    private suspend fun Bed.pinnedThere(): InstanceCardState.Moved {
        (e.app.instance as EngineInstance).refresh()
        val first = assertIs<InstanceCardState.Moved>(e.app.snapshot.instance!!.card)
        assertEquals(MoveResult.ALREADY_PINNED_THERE, e.app.instance.followMove(first))
        return onShow()
    }

    private fun Bed.onShow(): InstanceCardState.Moved {
        val card = assertIs<InstanceCardState.Moved>(e.app.snapshot.instance!!.card)
        assertTrue(card.alreadyPinnedThere)
        assertEquals(moved, card.toOrigin)
        return card
    }

    @Test fun aLoginCaughtBetweenTheQuestionAtTheNewAddressAndItsYesStopsTheYes() = runBlocking<Unit> {
        val b = bed()
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.pinnedThere()))
        // Caught for the account held there, after the question was read and before the yes reached the engine.
        b.e.entryOf(moved, there)
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerAtNewAddressConfirmed(check), "the yes did not hear of the login: refused")
        assertEquals(listOf(OriginCanon.canonicalOrigin(moved) to there), b.e.queuedFor(), "nothing deleted: the login still waits")
        assertNotNull(b.store.get(moved), "the server there is not forgotten")
        val again = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.onShow()))
        assertNotSame(check, again, "the question is put again")
        assertEquals(PlainResult.DONE, b.e.app.instance.forgetServerAtNewAddressConfirmed(again), "the yes to that question forgets the server there")
        assertEquals(emptyList(), b.e.queuedFor(), "and takes the login it counted")
    }
}
