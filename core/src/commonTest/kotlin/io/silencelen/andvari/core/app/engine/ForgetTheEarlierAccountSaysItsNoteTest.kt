package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.content.CloseRoad
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * "Forget the earlier account on this device", for an earlier account that signed out here with something its note
 * still had to tell: the confirmation says it after every other line, with no name and no number, and a yes given
 * before the note changed forgets nothing: the confirmation is shown again. With nothing noted, nothing more is said
 * and the yes forgets. The cases read the lines that the apps draw ([EarlierAccountKnown.confirmLines]), by the names of
 * their keys.
 */
class ForgetTheEarlierAccountSaysItsNoteTest {
    private val crypto = createCryptoProvider()

    /** The keys of the confirmation's lines, by name, in order. */
    private fun keys(offer: EarlierAccountKnown): List<String> = offer.confirmLines.map { it.key.name }

    /** Of those, the lines that say what a note still has to tell. */
    private fun noted(offer: EarlierAccountKnown): List<String> = keys(offer).filter { it.startsWith("UNTOLD_") }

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
     * The account was made here and opened with a copy at rest; where note is true, a lock closed its vault and the
     * editor's Save then reached the closed content, so its note keeps that Save as not saved; it signed out (the note
     * outlasts that), and was then deleted and made again under the same address on another device. The sign-in here is
     * refused with the offer, and its second step is on show. The earlier account as (origin, user id).
     */
    private suspend fun Env.confirmingTheEarlierAccount(note: Boolean): Pair<String, String> {
        copyAtRest()
        val (origin, earlier) = account()
        if (note) {
            val c = assertNotNull(app.content, "rig: the vault is open")
            app.lock()
            assertEquals(ActionResult.NotDone(null), c.saveLogin(null, login("Shop"), null), "rig: the Save reaches the content the lock closed")
        }
        assertEquals(note, app.stores.holdsUnsaved(origin, earlier), "rig: the note holds the Save the lock overtook, or nothing")
        assertEquals(PlainResult.DONE, app.signOutConfirmed(assertNotNull(app.signOutCheck(), "rig: a sign-out is offered")), "rig: signed out")
        assertEquals(note, app.stores.holdsUnsaved(origin, earlier), "rig: the note outlasts the sign-out")
        instance.accounts.remove(RestoredStopRig.EMAIL)
        RestoredStopRig.env(crypto, from = this, otherDevice = true).signUp()
        assertEquals(SignInAnswer.IDENTITY_FAULT, app.entry.submitSignIn(signInScreen(), RestoredStopRig.EMAIL, RestoredStopRig.STRONG), "rig: the sign-in is refused")
        assertTrue(app.entry.askToForgetEarlierAccount(assertNotNull(app.snapshot.earlierAccount, "rig: the offer stands")), "rig: the second step is taken")
        assertTrue(assertNotNull(app.snapshot.earlierAccount).confirming, "rig: the second step is on show")
        return origin to earlier
    }

    @Test fun theConfirmationSaysWhatTheEarlierAccountsNoteStillHasToTellAfterEveryOtherLine() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.confirmingTheEarlierAccount(note = true)
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertEquals(listOf("UNTOLD_NOT_SAVED", "UNTOLD_GOES"), noted(confirm), "the confirmation says what the note still has to tell")
        assertEquals(listOf("UNTOLD_NOT_SAVED", "UNTOLD_GOES"), keys(confirm).takeLast(2), "after every other line")
        assertTrue(confirm.confirmLines.takeLast(2).all { it.values.isEmpty() }, "with no name and no number")
    }

    @Test fun aYesGivenBeforeTheNoteChangedForgetsNothingAndTheConfirmationIsShownAgain() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val (origin, earlier) = e.confirmingTheEarlierAccount(note = false)
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertEquals(emptyList(), noted(confirm), "rig: the confirmation on show says no note")
        // The earlier account's note takes something to tell after the confirmation was shown, before the yes.
        e.app.stores.editorEndAt(origin, earlier, CloseRoad.SERVER_END, null)
        assertTrue(e.app.stores.holdsUnsaved(origin, earlier), "rig: the note now holds the editor's end")
        assertEquals(ForgetEarlierResult.NOT_CONFIRMED, e.app.entry.forgetEarlierAccount(confirm), "the yes did not hear of the note: nothing is forgotten")
        assertTrue(e.app.stores.holdsUnsaved(origin, earlier), "the note is still there to tell")
        val again = assertNotNull(e.app.snapshot.earlierAccount, "the confirmation is shown again")
        assertNotSame(confirm, again, "with what holds now")
        assertTrue(again.confirming, "at its second step")
        assertEquals(listOf("UNTOLD_NOT_SAVED", "UNTOLD_GOES"), noted(again), "and it says what the note still has to tell")
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(again), "the yes to that confirmation forgets")
    }

    @Test fun nothingNoted_theConfirmationSaysNothingMoreAndItsYesForgets() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.confirmingTheEarlierAccount(note = false)
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertEquals(emptyList(), noted(confirm), "nothing is noted: the confirmation says nothing more")
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm), "and its yes forgets")
    }
}
