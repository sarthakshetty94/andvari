package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.Question
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.catches
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.process
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * A yes to a question that deletes logins autofill caught holds for the very logins the question counted, not for how many
 * they are. Where the counted login is gone and another one waits in its place, the number reads the same: the yes is
 * refused, the login that came stays, and the question is put again as a new one, whose yes is taken. So it is for every
 * question that deletes them, whether the exchange came through autofill and the vault's own read of what it caught, or
 * the entries changed in any other way. Where the store can't be read, both at the question and at the yes, the question
 * says that it can't tell, and its yes is taken as before.
 */
class AYesTakesOnlyTheLoginsItsQuestionCountedTest {

    /** The counted login goes, and another one comes, as each entry can by itself. */
    private suspend fun anotherLoginTookItsPlace(q: Question) {
        val asked = q.ask()
        assertEquals(1, q.caughtLogins(asked), "rig: the question counts the login that waits")
        assertSame(asked, q.ask(), "rig: while nothing changes, the question on show stands")
        q.queue.remove(q.counted)
        val came = q.file()
        assertEquals(setOf(came), q.waiting(), "rig: one login waits, and it is another one")
        refusedThenTaken(q, asked, came)
    }

    /** Autofill catches a newer password of the same login in the same app, and the open vault's own read lets the older one go. */
    private suspend fun aNewerPasswordTookItsPlace(q: Question) {
        val e = q.e
        e.app.returnedToForeground()
        assertEquals(setOf(q.counted), q.waiting(), "rig: the login waits for the person's answer")
        val asked = q.ask()
        assertEquals(1, q.caughtLogins(asked), "rig: the question counts the login that waits")
        e.instance.now += 60_000
        val newer = e.catches("newer")
        e.app.returnedToForeground()
        assertEquals(setOf(newer), q.waiting(), "rig: the vault read the newer password and let the older one go")
        refusedThenTaken(q, asked, newer)
    }

    private suspend fun refusedThenTaken(q: Question, asked: Any, came: String) {
        assertEquals(q.refused, q.yes(asked), "the yes was given for a login that is gone: it takes no other")
        assertEquals(setOf(came), q.waiting(), "the login that came meanwhile still waits")
        val again = q.ask()
        assertNotSame(asked, again, "the question is put again as a new one")
        assertEquals(1, q.caughtLogins(again), "it counts the login that waits now")
        assertEquals(q.done, q.yes(again), "a yes to that question is taken")
        assertEquals(emptySet(), q.waiting(), "and takes the login that it counted")
    }

    // ---- the entries changed by themselves ----

    @Test fun signingOut() = runBlocking<Unit> { anotherLoginTookItsPlace(TheVeryEntriesRig.signingOut()) }

    @Test fun switchingToAnotherServersInvitation() = runBlocking<Unit> { anotherLoginTookItsPlace(TheVeryEntriesRig.switchingToAnInvitation()) }

    @Test fun forgettingTheServer() = runBlocking<Unit> { anotherLoginTookItsPlace(TheVeryEntriesRig.forgettingTheServer()) }

    @Test fun forgettingTheServerAtTheNewAddress() = runBlocking<Unit> { anotherLoginTookItsPlace(TheVeryEntriesRig.forgettingTheServerAtTheNewAddress()) }

    @Test fun forgettingTheAccountAfterADeletionWithNoAnswer() = runBlocking<Unit> { anotherLoginTookItsPlace(TheVeryEntriesRig.forgettingAfterAnUnansweredDeletion()) }

    @Test fun forgettingAnEarlierAccount() = runBlocking<Unit> { anotherLoginTookItsPlace(TheVeryEntriesRig.forgettingAnEarlierAccount()) }

    @Test fun removingAnAccountHeldAsItsServersOperator() = runBlocking<Unit> { anotherLoginTookItsPlace(TheVeryEntriesRig.removingAHeldOperatorAccount()) }

    // ---- a newer password of the same login, through autofill and the vault's own read ----

    @Test fun signingOutAfterANewerPasswordOfTheSameLogin() = runBlocking<Unit> { aNewerPasswordTookItsPlace(TheVeryEntriesRig.signingOut()) }

    @Test fun forgettingTheServerAfterANewerPasswordOfTheSameLogin() = runBlocking<Unit> { aNewerPasswordTookItsPlace(TheVeryEntriesRig.forgettingTheServer()) }

    @Test fun deletingTheAccountAfterANewerPasswordOfTheSameLogin() = runBlocking<Unit> {
        val q = TheVeryEntriesRig.deletingTheAccount()
        val e = q.e
        e.app.returnedToForeground()
        assertEquals(setOf(q.counted), q.waiting(), "rig: the login waits for the person's answer")
        val asked = q.ask()
        assertEquals(1, q.caughtLogins(asked), "rig: the page counts the login that waits")
        e.instance.now += 60_000
        val newer = e.catches("newer")
        e.app.returnedToForeground()
        assertEquals(setOf(newer), q.waiting(), "rig: the vault read the newer password and let the older one go")
        assertEquals(q.refused, q.yes(asked), "the yes was given for a login that is gone: it takes no other")
        assertFalse(e.server.sent.any { it.route == WireRoute.ACCOUNT_DELETE }, "nothing was sent: the account stands")
        assertEquals(setOf(newer), q.waiting(), "the login that came meanwhile still waits")
        val again = q.ask()
        assertNotSame(asked, again, "the page is put again as a new one")
        assertEquals(1, q.caughtLogins(again), "it counts the login that waits now")
        assertEquals(q.done, q.yes(again), "a yes to that page is taken")
        assertEquals(emptySet(), q.waiting(), "and takes the login that it counted")
    }

    // ---- a login that waits for an account no longer held here ----

    /**
     * A sign-out over a stopped copy keeps the login for the account's next sign-in. The person then forgets the server from
     * its sign-in page instead: the question counts that login and says it's lost, and the yes takes it.
     */
    @Test fun forgettingTheServerTakesTheLoginThatAnEarlierSignOutKept() = runBlocking<Unit> {
        val e = process().e
        e.stoppedByMark()
        val kept = e.catches("caught")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(assertNotNull(e.app.signOutCheck(), "rig: signed in")), "rig: signed out")
        assertEquals(setOf(kept), e.queue.entries().keys, "rig: the login stays for the account's next sign-in")
        val entry = e.app.entry
        entry.openSignIn(e.app.at())
        entry.openPasswordSignIn(e.app.at())
        assertEquals(ServerResult.DONE, entry.chooseOwnServer(e.app.at(), e.server.origin), "rig: the server's sign-in page")
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance, "rig: the server on show")), "rig: it can be forgotten")
        assertEquals(1, check.caughtLogins, "rig: the question counts the login")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(check), "rig: the yes is taken")
        assertEquals(emptySet(), e.queue.entries().keys, "the login that the question counted goes with the server")
    }

    // ---- guard: a store that can't be read at the question and at the yes ----

    /**
     * The store can't be read while the question stands and at its yes; it reads again once the end has begun. The question
     * said that it can't tell how many wait, so its yes stands, and the logins of that account go.
     */
    private suspend fun theStoreCantBeRead(make: suspend (TheVeryEntriesRig.Process) -> Question) {
        val p = process()
        val q = make(p)
        p.logins.unreadable = true
        var asked = q.ask()
        if (q.caughtLogins(asked) != null) {
            // The question was on show before the store failed: its yes is refused once, and it is put again.
            assertEquals(q.refused, q.yes(asked), "rig: what the question counted can't be told any more")
            asked = q.ask()
        }
        assertNull(q.caughtLogins(asked), "the question says that it can't tell")
        assertSame(asked, q.ask(), "while it can't tell, the question on show stands")
        p.e.stop.at = { _, _ ->
            p.logins.unreadable = false
            false
        }
        assertEquals(q.done, q.yes(asked), "a yes to a question that said so is taken")
        assertFalse(p.logins.unreadable, "rig: the store reads again once the end has begun")
        assertEquals(emptySet(), q.waiting(), "and the logins of that account go")
    }

    @Test fun signingOutWhereTheStoreCantBeRead() = runBlocking<Unit> { theStoreCantBeRead { TheVeryEntriesRig.signingOut(it) } }

    @Test fun forgettingTheServerWhereTheStoreCantBeRead() = runBlocking<Unit> { theStoreCantBeRead { TheVeryEntriesRig.forgettingTheServer(it) } }

    @Test fun forgettingAfterADeletionWithNoAnswerWhereTheStoreCantBeRead() = runBlocking<Unit> {
        theStoreCantBeRead { TheVeryEntriesRig.forgettingAfterAnUnansweredDeletion(it) }
    }

    @Test fun forgettingAnEarlierAccountWhereTheStoreCantBeRead() = runBlocking<Unit> { theStoreCantBeRead { TheVeryEntriesRig.forgettingAnEarlierAccount(it) } }

    // ---- guard: nothing changed ----

    @Test fun aYesToAQuestionWhoseLoginsAreTheSameIsTaken() = runBlocking<Unit> {
        val q = TheVeryEntriesRig.signingOut()
        val asked = assertNotNull(q.ask())
        q.e.app.returnedToForeground()
        assertEquals(setOf(q.counted), q.waiting(), "rig: the same login waits after another read")
        assertSame(asked, q.ask(), "the question on show stands")
        assertEquals(q.done, q.yes(asked), "its yes is taken")
        assertEquals(emptySet(), q.waiting(), "and takes the login that it counted")
    }
}
