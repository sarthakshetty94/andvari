package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A phone can refuse a removal: the app's records can't be written just then, or the file of a copy can't be deleted. "Forget
 * this server", the forgetting of an account after a deletion with no answer, and the forgetting of an earlier account take
 * what waits here to be sent. Where the phone refuses to remove any of it, the yes isn't answered as done, and the person can
 * say it again. Nothing that such a yes covers is ever sent, not even once the person signs in to the account again.
 */
class AForgettingThatThePhoneRefusesIsNotDoneTest {
    private val crypto = createCryptoProvider()
    private val steps = HeldWipeSteps(crypto)

    /**
     * What waits on the phone. [waits] has it wait, and gives whether the server has it. [refuse]: from then on the phone
     * refuses to remove it. [leave]: nobody is signed in on the phone any more, and it still waits there; the question about
     * that account then counts [counted] changes (null: it can't tell).
     */
    private class What(
        val waits: suspend APhoneThatForgets.() -> (() -> Boolean),
        val refuse: APhoneThatForgets.() -> Unit,
        val leave: suspend APhoneThatForgets.() -> Unit,
        val counted: Int?,
    )

    /** A member's signed removal, which the phone keeps in its records by the account's id, also after a sign-out. */
    private val aSignedChange = What(
        waits = {
            withARemovalThatWaits()
            this::carolWasRemoved
        },
        refuse = { refuses = { isOfASignedChange(it) } },
        leave = { signsOut() },
        counted = 1,
    )

    /** A login that waits in the account's copy at rest. The copy stays where the phone loses its record of the session. */
    private val aLoginInTheCopy = What(
        waits = {
            val change = withALoginThatWaits()
            val arrived: () -> Boolean = { change in server.taken }
            arrived
        },
        refuse = { files.failDelete = true },
        leave = {
            losesItsSession()
            server.down = false
        },
        counted = null,
    )

    /**
     * The person says [yes] while the phone refuses to remove [what] ([sent]: whether the server has it), and says it once more,
     * to the question that [again] asks, once the phone refuses nothing, if the first answer isn't [done]. The server then
     * answers again, [meanwhile] happens there, and the person opens the account again in the same process, and once more after
     * a lock. [stays]: whether what the person asked to forget is still on the phone at the first answer.
     */
    private suspend fun nothingOfItIsSent(
        p: APhoneThatForgets, what: What, sent: () -> Boolean, done: Any, yes: suspend () -> Any, again: suspend () -> (suspend () -> Any),
        meanwhile: () -> Unit = {}, stays: () -> Boolean,
    ) {
        what.refuse(p)
        val answer = yes()
        val stayed = stays()
        p.refuses = { false }
        p.files.failDelete = false
        if (answer != done) assertEquals(done, again()(), "the yes is taken once the phone refuses nothing")
        p.lost = false
        p.server.down = false
        meanwhile()
        p.comesBack()
        p.opensAgain()
        assertFalse(sent(), "the server got a change that the yes covers")
        assertNotEquals(done, answer, "the phone refused to remove a change, and the yes was answered as done")
        assertTrue(stayed, "what the person asked to forget is still on the phone")
    }

    private suspend fun forgettingTheServer(what: What) {
        val p = APhoneThatForgets(steps, failing = true)
        val sent = what.waits(p)
        val yes = p.forgettingTheServer(unsent = 1)
        nothingOfItIsSent(p, what, sent, PlainResult.DONE, yes, again = { p.forgettingTheServer(unsent = null) }) { p.app.snapshot.locked != null }
    }

    @Test fun forgettingTheServerWhileItCannotRemoveASignedChange() = runBlocking<Unit> { forgettingTheServer(aSignedChange) }

    @Test fun forgettingTheServerWhileItCannotDeleteTheCopy() = runBlocking<Unit> { forgettingTheServer(aLoginInTheCopy) }

    private suspend fun forgettingAfterAnUnansweredDeletion(what: What) {
        val p = APhoneThatForgets(steps, failing = true)
        val sent = what.waits(p)
        val yes = p.forgettingAfterAnUnansweredDeletion(unsent = 1)
        nothingOfItIsSent(p, what, sent, PlainResult.DONE, yes, again = { p.forgettingAfterAnUnansweredDeletion(unsent = null) }) { p.app.snapshot.locked != null }
    }

    @Test fun forgettingTheAccountThatADeletionGotNoAnswerForWhileItCannotRemoveASignedChange() = runBlocking<Unit> {
        forgettingAfterAnUnansweredDeletion(aSignedChange)
    }

    @Test fun forgettingTheAccountThatADeletionGotNoAnswerForWhileItCannotDeleteTheCopy() = runBlocking<Unit> {
        forgettingAfterAnUnansweredDeletion(aLoginInTheCopy)
    }

    /**
     * Nobody is signed in, and the server has made another account under the address by now. The person forgets the earlier one
     * on this phone, the server's operator puts a backup back that holds it, and the person signs in to it again.
     */
    private suspend fun forgettingAnEarlierAccount(what: What) {
        val p = APhoneThatForgets(steps, failing = true)
        val sent = what.waits(p)
        what.leave(p)
        val first = p.theAddressGetsAnotherAccount()
        val yes = p.forgettingTheEarlierAccount(what.counted)
        nothingOfItIsSent(
            p, what, sent, ForgetEarlierResult.FORGOTTEN, yes, again = { p.forgettingTheEarlierAccount(what.counted) },
            meanwhile = { p.theServerHasItAgain(first) },
        ) { p.app.snapshot.earlierAccount != null }
    }

    @Test fun forgettingAnEarlierAccountWhileItCannotRemoveASignedChange() = runBlocking<Unit> { forgettingAnEarlierAccount(aSignedChange) }

    @Test fun forgettingAnEarlierAccountWhileItCannotDeleteTheCopy() = runBlocking<Unit> { forgettingAnEarlierAccount(aLoginInTheCopy) }
}
