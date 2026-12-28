package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Forget this server" from the server's card, for an account that signed out with something its note still had to
 * tell, its vault not opened since: the question asks, and the plain call forgets nothing. With nothing noted, nothing
 * more is asked, and the plain call forgets. These cases read only whether the question asks and what the plain call
 * answers; what the question says is [ForgetFromTheCardSaysTheNoteLinesTest]'s.
 */
class ForgetFromTheCardSaysTheNoteTest {
    private val crypto = createCryptoProvider()

    /**
     * The account's vault is open with a copy at rest; where note is true, a lock closes it and the editor's Save then
     * reaches the closed content, so the account's note keeps that Save as not saved (a sign-out keeps that note, while it
     * drops an editor's end); then the account signs out, and its vault is not opened again. Gives the account's server
     * and id.
     */
    private suspend fun signedOut(e: RestoredStopRig.Env, note: Boolean): Pair<String, String> {
        e.copyAtRest()
        val (origin, userId) = e.account()
        if (note) {
            val c = assertNotNull(e.app.content, "rig: the vault is open")
            e.app.lock()
            assertEquals(ActionResult.NotDone(null), c.saveLogin(null, login("Shop"), null), "rig: the Save reaches the content the lock closed")
        }
        assertEquals(note, e.app.stores.holdsUnsaved(origin, userId), "rig: the note holds the Save the lock overtook, or nothing")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(assertNotNull(e.app.signOutCheck(), "rig: a sign-out is offered")), "rig: signed out")
        assertEquals(note, e.app.stores.holdsUnsaved(origin, userId), "rig: the note outlasts the sign-out")
        return origin to userId
    }

    /** The server's card on the first screens, reached the way a person reaches it there: a sign-in by password at the rig's server. */
    private suspend fun cardOnShow(e: RestoredStopRig.Env) {
        val a = e.app
        if (a.snapshot.instance != null) return
        a.entry.openSignIn(a.at())
        a.entry.openPasswordSignIn(a.at())
        assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), e.instance.origin), "rig: the server is chosen")
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it), "rig: the server is trusted") }
    }

    /** The check of the server on show, with nothing else there that would make it ask. */
    private suspend fun shownCheck(e: RestoredStopRig.Env): ForgetServerCheck {
        cardOnShow(e)
        val instance = assertNotNull(e.app.snapshot.instance, "rig: the server's card is on show")
        val check = assertNotNull(e.app.instance.forgetServerCheck(instance), "rig: the check")
        assertFalse(check.restoredStop, "rig: no copy is stopped there")
        assertEquals(0, check.unsentChanges, "rig: no copy is held there, so no change waits")
        assertEquals(0, check.heldCopies, "rig: no vault is kept there")
        assertEquals(0, check.caughtLogins, "rig: no login from autofill waits")
        assertEquals(0, check.queuedPasskeys, "rig: no passkey from autofill waits")
        return check
    }

    @Test fun theQuestionAsksWhileTheNoteOfAnAccountThereStillHasSomethingToTell() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        signedOut(e, note = true)
        assertTrue(shownCheck(e).needsConfirmation, "the question asks while the note of an account there still has something to tell")
    }

    @Test fun thePlainForgettingForgetsNothingWhileTheNoteStillHasSomethingToTell() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val (origin, userId) = signedOut(e, note = true)
        shownCheck(e)
        val instance = assertNotNull(e.app.snapshot.instance, "rig: the server's card is on show")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(instance), "the plain forgetting asks first")
        assertTrue(e.app.stores.holdsUnsaved(origin, userId), "the note is still there to tell")
    }

    @Test fun nothingNoted_nothingMoreIsAskedAndThePlainForgettingForgets() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        signedOut(e, note = false)
        assertFalse(shownCheck(e).needsConfirmation, "nothing waits and nothing is noted: the forgetting asks nothing")
        val instance = assertNotNull(e.app.snapshot.instance, "rig: the server's card is on show")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServer(instance), "and the plain forgetting forgets")
    }
}
