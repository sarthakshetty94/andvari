package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a forgetting that the app's own stop cut part-way takes of the logins the phone caught, when the next start
 * finishes it, is what its question counted: the forgetting of one account after a deletion whose outcome is not known
 * takes that account's only; "Forget this server" takes every account's at that server. And the question of "Forget this
 * server" counts every account's there, as its yes takes them.
 */
class EngineForgetCaughtLoginsWhatItCountedTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))
    private val otherUser = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"

    private fun Env.capture(password: String): SaveQueued = ContentCapture.queue(queue, crypto, site, "caught@example.com", password, instance.now)

    private fun Env.entryOf(origin: String, userId: String) {
        val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA"))
        assertTrue(queue.add(SaveQueue.newId(crypto), bytes))
    }

    private fun Env.queuedFor(): List<Pair<String, String>> =
        queue.entries().values.map { assertNotNull(QueueEntries.decode(it)) }.map { it.origin to it.userId }.sortedBy { "${it.first}|${it.second}" }

    /** A login caught for the account signed in, and one of another account at the same server: both wait there. */
    private fun Env.twoAccountsCaughtHere(): String {
        val (o, u) = account()
        assertEquals(SaveQueued.QUEUED, capture("caught-pass"))
        entryOf(o, otherUser)
        val c = OriginCanon.canonicalOrigin(o)
        assertEquals(listOf(c to u, c to otherUser).sortedBy { "${it.first}|${it.second}" }, queuedFor(), "two accounts' logins wait at one server")
        return c
    }

    @Test fun aCutForgettingAfterAnUnansweredDeletionTakesOnlyThatAccountsCaughtLogins() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val c = e.twoAccountsCaughtHere()
        val name = e.cacheName()
        val kept = assertNotNull(e.app.keeper.session)
        e.app.lock()
        // The cut: the keeper's part of the forgetting ran (its end is recorded), the deletion of the copy did not.
        assertNotNull(e.app.keeper.forgetAfterUnknownDeletion(kept.origin, kept.userId))
        e.app.close()
        val next = RestoredStopRig.env(crypto, from = e)
        assertEquals(listOf(c to otherUser), next.queuedFor(), "the other account's login stays")
        assertNull(next.files.caches[name], "the forgotten account's copy goes")
    }

    @Test fun twin_aCutForgettingOfTheServerTakesEveryAccountsCaughtLoginsThere() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.twoAccountsCaughtHere()
        e.app.lock()
        e.app.keeper.forget(forgetIdentity = false)
        e.app.close()
        val next = RestoredStopRig.env(crypto, from = e)
        assertEquals(emptyList(), next.queuedFor(), "the server's own end takes every account's there")
    }

    @Test fun theQuestionOfForgetThisServerCountsEveryAccountsCaughtLoginsThere() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.twoAccountsCaughtHere()
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(2, check.caughtLoginsWaiting(e.queue), "both accounts' logins, as its yes takes both")
    }
}
