package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/**
 * The account's copy at rest stands stopped (the server's change counter had jumped), and its vault is open in memory beside
 * it. One change lies in both. A question counts it once, and its yes holds for the change as it lies in each of the two.
 */
class AChangeKeptTwiceIsOneChangeTest {
    @Test fun otherBytesInTheCopyMakeItAnotherChange() = runBlocking<Unit> {
        val crypto = createCryptoProvider()
        val before = RestoredStopRig.env(crypto)
        before.copyAtRest()
        before.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(before.app.content).saveLogin(null, login("Waits"), null), "rig: the login waits in the copy")
        before.app.lock()
        before.writeMark()
        before.server.down = false
        before.app.close()
        before.secure.set(SessionKeeper.KEY, null)
        before.consent.on = false
        val e = RestoredStopRig.env(crypto, from = before)
        e.files.memoryOnly = true
        assertEquals(SignInAnswer.DONE, e.signInAgain(), "rig: signed in")
        e.files.memoryOnly = false
        e.server.down = true
        val v = assertNotNull(e.app.vault)
        assertFalse(v.keptAtRest, "rig: the vault is open in memory")
        val (origin, userId) = e.account()
        val copy = assertNotNull(e.cache(), "rig: the copy stays beside it")
        val waits = copy.pending().single()
        v.takeCarry(QueuedCarry(origin, userId, listOf(waits), emptyList(), emptyList()))
        e.app.publish()

        val asked = assertNotNull(e.app.signOutCheck())
        assertEquals(1, asked.unsentChanges, "the question counts it once")
        copy.enqueue(waits.copy(item = assertNotNull(waits.item, "rig: it is a change of a login").copy(blob = "BBBB")))
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(asked), "the yes was given for another change")
        assertEquals(1, assertNotNull(e.app.signOutCheck()).unsentChanges, "the question that is put again counts it once")
    }
}
