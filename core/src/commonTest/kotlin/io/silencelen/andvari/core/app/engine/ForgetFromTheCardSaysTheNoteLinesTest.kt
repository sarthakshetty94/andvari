package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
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
 * What "Forget this server" from the server's card says of an account that signed out with something its note still
 * had to tell, its vault not opened since: one line per kind, then the closing line, with no name and no number. With
 * nothing noted, no such line. The cases read the question's own list of these lines ([ForgetServerCheck.notedLines]);
 * that the question asks is [ForgetFromTheCardSaysTheNoteTest]'s.
 */
class ForgetFromTheCardSaysTheNoteLinesTest {
    private val crypto = createCryptoProvider()

    /** As in ForgetFromTheCardSaysTheNoteTest: signed out after a copy at rest, with the Save a lock overtook in the note where note is true. */
    private suspend fun signedOut(e: RestoredStopRig.Env, note: Boolean) {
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
    }

    /** As in ForgetFromTheCardSaysTheNoteTest: the server's card on the first screens, reached the way a person reaches it there. */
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

    @Test fun theQuestionSaysWhatTheNoteHoldsWithNoNameAndNoNumber() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        signedOut(e, note = true)
        val lines = shownCheck(e).notedLines
        assertEquals(listOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_GOES), lines.map { it.key }, "the question says what the note still has to tell")
        assertTrue(lines.all { it.values.isEmpty() }, "with no name and no number")
    }

    @Test fun nothingNoted_theQuestionSaysNothingMore() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        signedOut(e, note = false)
        assertEquals(emptyList(), shownCheck(e).notedLines, "nothing is noted: the question says nothing more")
    }
}
