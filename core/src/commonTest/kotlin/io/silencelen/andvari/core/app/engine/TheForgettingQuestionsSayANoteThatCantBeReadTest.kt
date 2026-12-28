package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.deletionScreen
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.readyForDeletion
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A question that deletes an account's note says so if the note's own record at rest can't be read, also while this
 * process holds the note in memory: the account's vault is open here, or was open here before a sign-out. Nobody can tell
 * what such a record holds, so the question says that andvari can't read it, then its closing line.
 * There is one case for each road: Forget this server with the vault open, Delete account with its vault open, and
 * forgetting the earlier account under the same address.
 * The cases read the lines that the apps draw (notedLines), by the names of their keys.
 */
class TheForgettingQuestionsSayANoteThatCantBeReadTest {
    private val crypto = createCryptoProvider()

    /** The lines of a question over a note that can't be read, by the names of their keys. */
    private val cantTell = listOf("UNTOLD_UNKNOWN", "UNTOLD_GOES")

    /**
     * A vault open over [storage], with its copy at rest ([ready]: ready for the deletion of its account). This process holds
     * its note from the opening on. After that, the note's own record can't be read.
     */
    private suspend fun openOver(storage: ForgettingRoadsNoteRig.Storage, ready: Boolean = false): Env {
        val e = ForgettingRoadsNoteRig.envOver(storage)
        if (ready) e.readyForDeletion() else e.copyAtRest()
        assertNotNull(e.app.content, "rig: the vault is open")
        val (origin, userId) = e.account()
        storage.broken = ForgettingRoadsNoteRig.noteName(origin, userId)
        return e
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

    @Test fun withTheVaultOpenForgetThisServerSaysThatItsNoteCantBeRead() = runBlocking<Unit> {
        val e = openOver(ForgettingRoadsNoteRig.Storage())
        val card = assertNotNull(e.app.snapshot.instance, "rig: the server's card is on show")
        val check = assertNotNull(e.app.instance.forgetServerCheck(card), "rig: the question stands")
        assertEquals(cantTell, check.notedLines.map { it.key.name }, "Forget this server says that the open vault's note can't be read, then its closing line")
        assertTrue(check.needsConfirmation, "and it asks")
    }

    @Test fun withItsVaultOpenDeletingTheAccountSaysThatItsNoteCantBeRead() = runBlocking<Unit> {
        val e = openOver(ForgettingRoadsNoteRig.Storage(), ready = true)
        val screen = e.deletionScreen()
        assertEquals(cantTell, screen.notedLines.map { it.key.name }, "the deletion's question says that the open vault's note can't be read, then its closing line")
    }

    @Test fun forgettingTheEarlierAccountSaysThatItsNoteCantBeReadAfterItsVaultWasOpenHere() = runBlocking<Unit> {
        val e = openOver(ForgettingRoadsNoteRig.Storage())
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(assertNotNull(e.app.signOutCheck(), "rig: a sign-out is offered")), "rig: signed out")
        e.instance.accounts.remove(RestoredStopRig.EMAIL)
        RestoredStopRig.env(crypto, from = e, otherDevice = true).signUp()
        assertEquals(SignInAnswer.IDENTITY_FAULT, e.app.entry.submitSignIn(e.signInScreen(), RestoredStopRig.EMAIL, RestoredStopRig.STRONG), "rig: the sign-in is refused")
        assertTrue(e.app.entry.askToForgetEarlierAccount(assertNotNull(e.app.snapshot.earlierAccount, "rig: the offer stands")), "rig: the second step is taken")
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertTrue(confirm.confirming, "rig: the second step is on show")
        assertEquals(cantTell, confirm.notedLines.map { it.key.name }, "the question about the earlier account says that its note can't be read, then its closing line")
    }
}
