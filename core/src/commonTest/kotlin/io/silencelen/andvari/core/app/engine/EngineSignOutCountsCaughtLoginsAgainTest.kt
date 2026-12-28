package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The engine's sign-out counts the logins the phone caught again right before it deletes them. A login caught after the
 * person's yes, while the sign-out waits for the policy's run, stops it: nothing is deleted, and the question is put again
 * with the new count; the yes to that question signs out. A sign-out that asks nothing is refused while a caught login
 * waits. With nothing caught in the wait, the same yes signs out.
 */
class EngineSignOutCountsCaughtLoginsAgainTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))

    /** A login caught for the account signed in, through the queue the extensions write (another process, any moment). */
    private fun Env.capture(password: String): SaveQueued = ContentCapture.queue(queue, crypto, site, "caught@example.com", password, instance.now)

    private fun Env.caught(origin: String, userId: String): Int {
        val here = OriginCanon.canonicalOrigin(origin)
        return queue.entries().values.count { b -> QueueEntries.decode(b)?.let { it.origin == here && it.userId == userId } == true }
    }

    @Test fun aLoginCaughtWhileTheYesWaitsForThePolicysRunStopsTheSignOutAndTheQuestionComesBack() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        val gate = CompletableDeferred<Unit>()
        val holder = launch { e.app.policyWipe.lock.hold { gate.await() } }
        yield()
        assertTrue(e.app.policyWipe.lock.held, "the policy's run holds its lock")
        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(0, e.caught(o, u), "nothing caught when the question is put")
        val yes = async { e.app.signOutConfirmed(check) }
        yield()
        assertFalse(yes.isCompleted, "the yes waits for the run")
        assertEquals(SaveQueued.QUEUED, e.capture("caught-in-the-wait"))
        gate.complete(Unit)
        holder.join()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, yes.await(), "the yes did not hear of the login: refused")
        assertEquals(1, e.caught(o, u), "nothing deleted: the login still waits")
        assertNotNull(e.app.keeper.session, "still signed in")
        val again = assertNotNull(e.app.signOutCheck())
        assertNotSame(check, again, "the question is put again")
        assertTrue(again.needsConfirmation)
        assertEquals(1, again.caughtLoginsWaiting(e.queue), "with the new count")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(again), "the yes to that question signs out")
        assertEquals(0, e.caught(o, u))
        assertNull(e.app.keeper.session)
    }

    @Test fun aLoginWaitingRefusesTheSignOutThatAsksNothing() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        assertEquals(SaveQueued.QUEUED, e.capture("caught"))
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut(), "never without a yes to a check that counted it")
        assertEquals(1, e.caught(o, u), "nothing deleted")
        assertNotNull(e.app.keeper.session, "still signed in")
        val check = assertNotNull(e.app.signOutCheck())
        assertTrue(check.needsConfirmation)
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertEquals(0, e.caught(o, u))
    }

    @Test fun twin_nothingCaughtInTheWaitTheSameYesSignsOut() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val gate = CompletableDeferred<Unit>()
        val holder = launch { e.app.policyWipe.lock.hold { gate.await() } }
        yield()
        assertTrue(e.app.policyWipe.lock.held, "the policy's run holds its lock")
        val check = assertNotNull(e.app.signOutCheck())
        val yes = async { e.app.signOutConfirmed(check) }
        yield()
        assertFalse(yes.isCompleted, "the yes waits for the run")
        gate.complete(Unit)
        holder.join()
        assertEquals(PlainResult.DONE, yes.await())
        assertNull(e.app.keeper.session)
    }
}
