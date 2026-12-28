package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.Question
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * A yes that comes while a run of the server's rule against offline copies is under way waits for that run, and what the
 * question counted is read again after it: a login that autofill caught meanwhile, one more or another in the counted
 * one's place, is not covered by the yes. The question is put again. Every end that deletes caught logins waits so, and
 * nothing it takes is left to be removed once the run lets go.
 */
class AYesWaitsForThePolicysRunAndReadsAgainTest {

    /** [meanwhile] happens while a run holds the yes back; [counted]: how many logins the question counts when it is put again. */
    private suspend fun whileTheYesWaits(q: Question, counted: Int, meanwhile: (Question) -> Set<String>) = coroutineScope {
        val lock = q.e.app.policyWipe.lock
        val asked = q.ask()
        assertEquals(1, q.caughtLogins(asked), "rig: the question counts the login that waits")
        val gate = CompletableDeferred<Unit>()
        val run = launch(Dispatchers.Unconfined) { lock.hold { gate.await() } }
        assertTrue(lock.held, "rig: a run is under way")
        val answer = async(Dispatchers.Unconfined) { q.yes(asked) }
        val waiting = meanwhile(q)
        val answeredDuringTheRun = answer.isCompleted
        gate.complete(Unit)
        run.join()
        assertEquals(q.refused, answer.await(), "a login that the question never counted waits: the yes doesn't cover it")
        assertFalse(answeredDuringTheRun, "the yes waits as long as the run holds the lock, also where the answer is a refusal")
        assertEquals(waiting, q.waiting(), "it still waits, as does what else is there")
        val again = q.ask()
        assertNotSame(asked, again, "the question is put again as a new one")
        assertEquals(counted, q.caughtLogins(again), "it counts what waits now")
        assertEquals(q.done, q.yes(again), "a yes to that question is taken")
        assertEquals(emptySet(), q.waiting(), "and takes what it counted")
    }

    /** One login more, filed by an autofill that read the key before. */
    private suspend fun oneMore(q: Question) = whileTheYesWaits(q, 2) { setOf(it.counted, it.fileByHand()) }

    /** Another login in the place of the counted one. */
    private suspend fun anotherInItsPlace(q: Question) = whileTheYesWaits(q, 1) {
        it.queue.remove(it.counted)
        setOf(it.fileByHand())
    }

    @Test fun forgettingTheServer() = runBlocking<Unit> { oneMore(TheVeryEntriesRig.forgettingTheServer()) }

    @Test fun forgettingTheServerAtTheNewAddress() = runBlocking<Unit> { oneMore(TheVeryEntriesRig.forgettingTheServerAtTheNewAddress()) }

    @Test fun forgettingTheAccountAfterADeletionWithNoAnswer() = runBlocking<Unit> { oneMore(TheVeryEntriesRig.forgettingAfterAnUnansweredDeletion()) }

    @Test fun forgettingAnEarlierAccount() = runBlocking<Unit> { oneMore(TheVeryEntriesRig.forgettingAnEarlierAccount()) }

    @Test fun removingAnAccountHeldAsItsServersOperator() = runBlocking<Unit> { oneMore(TheVeryEntriesRig.removingAHeldOperatorAccount()) }

    @Test fun signingOutWithAnotherLoginInTheCountedOnesPlace() = runBlocking<Unit> { anotherInItsPlace(TheVeryEntriesRig.signingOut()) }

    @Test fun deletingTheAccountWithAnotherLoginInTheCountedOnesPlace() = runBlocking<Unit> { anotherInItsPlace(TheVeryEntriesRig.deletingTheAccount()) }
}
