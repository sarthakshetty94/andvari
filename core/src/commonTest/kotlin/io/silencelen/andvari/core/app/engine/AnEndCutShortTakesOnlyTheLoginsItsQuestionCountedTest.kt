package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.Question
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.catches
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.crypto
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.process
import io.silencelen.andvari.core.client.session.SessionKeeper
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An end takes only the logins its question counted, wherever the app stops on the way. Autofill may have read the key
 * just before the end began and file its login after that: the login stays, whether the end runs whole, or the app stops
 * at any of its writes and the next start finishes what was left. The login that the question did count goes, wherever the
 * app stops: nothing is left behind that no question asks about any more. A sign-out over a copy stopped at a jump of the
 * server's change counter says that the logins stay, and they do, also where the app stops while the server is asked. (The
 * account's own deletion is not among these: its logins go with the account, and one that came late is said.)
 */
class AnEndCutShortTakesOnlyTheLoginsItsQuestionCountedTest {

    /**
     * [road]'s question gets its yes in a new process each time, and that process ends at the second write the yes makes to
     * the device's stores, then at the third, and so on, until a yes runs whole. Another login is filed at the first write.
     * It has to wait once the next process has started, wherever the one before ended.
     */
    private suspend fun cutAtEveryWrite(road: suspend () -> Question) {
        val lost = ArrayList<String>()
        var cut = 0
        var whole = false
        while (!whole) {
            cut++
            val q = road()
            val e = q.e
            val asked = q.ask()
            assertEquals(1, q.caughtLogins(asked), "rig: the question counts the login that waits")
            var writes = 0
            var since: String? = null
            var endedAt = ""
            e.stop.at = { key, _ ->
                if (writes == 0) since = q.fileByHand()
                (writes++ == cut).also { if (it) endedAt = key }
            }
            val answer = runCatching { q.yes(asked) }
            whole = !e.stop.stopped
            if (whole) {
                assertEquals(q.done, answer.getOrThrow(), "rig: the yes that nothing cut is taken")
                assertFalse(q.counted in q.waiting(), "rig: it takes the login that the question counted")
            }
            runCatching { e.app.close() }
            RestoredStopRig.env(crypto, from = e)
            if (assertNotNull(since, "rig: the yes writes") !in q.waiting()) lost += if (whole) "not cut" else "write $cut ($endedAt)"
            assertTrue(cut < 100, "rig: the yes ends")
        }
        assertTrue(cut > 2, "rig: the process ended at $cut places, too few to tell")
        assertEquals(emptyList(), lost, "a login caught after the question went with the end; where the process ended")
    }

    @Test fun signingOut() = runBlocking<Unit> { cutAtEveryWrite { TheVeryEntriesRig.signingOut() } }

    @Test fun forgettingTheServer() = runBlocking<Unit> { cutAtEveryWrite { TheVeryEntriesRig.forgettingTheServer() } }

    @Test fun forgettingTheServerAtTheNewAddress() = runBlocking<Unit> { cutAtEveryWrite { TheVeryEntriesRig.forgettingTheServerAtTheNewAddress() } }

    @Test fun forgettingTheAccountAfterADeletionWithNoAnswer() = runBlocking<Unit> { cutAtEveryWrite { TheVeryEntriesRig.forgettingAfterAnUnansweredDeletion() } }

    @Test fun forgettingAnEarlierAccount() = runBlocking<Unit> { cutAtEveryWrite { TheVeryEntriesRig.forgettingAnEarlierAccount() } }

    @Test fun removingAnAccountHeldAsItsServersOperator() = runBlocking<Unit> { cutAtEveryWrite { TheVeryEntriesRig.removingAHeldOperatorAccount() } }

    // ---- the login that the question counted goes ----

    /**
     * [road]'s question gets its yes in a new process each time, as in [cutAtEveryWrite], with no other login filed. The
     * login that the question counted goes, and the account's copy at rest with it: at the end itself, or at the next start.
     * Where the app stopped before the end had got that far, a question about the login still stands in the next process,
     * and a yes to it takes the login. So it's never left behind with nothing that asks about it.
     */
    private suspend fun goesWhereverTheAppStops(road: suspend () -> Question) {
        val left = ArrayList<String>()
        var cut = 0
        var whole = false
        while (!whole) {
            cut++
            val q = road()
            val e = q.e
            val copy = q.copy
            val asked = q.ask()
            assertEquals(1, q.caughtLogins(asked), "rig: the question counts the login that waits")
            var writes = 0
            var endedAt = ""
            e.stop.at = { key, _ -> (writes++ == cut).also { if (it) endedAt = key } }
            val answer = runCatching { q.yes(asked) }
            whole = !e.stop.stopped
            if (whole) assertEquals(q.done, answer.getOrThrow(), "rig: the yes that nothing cut is taken")
            runCatching { e.app.close() }
            val next = RestoredStopRig.env(crypto, from = e)
            val where = if (whole) "not cut" else "write $cut ($endedAt)"
            if (q.counted in q.waiting() || copy in e.files.caches) {
                val again = q.again(next)
                if (again == null) left += "$where: nothing asks about it any more"
                else if (again.yes(again.ask()) != q.done || q.counted in q.waiting()) left += "$where: the yes to the next question left it"
            }
            assertTrue(cut < 100, "rig: the yes ends")
        }
        assertTrue(cut > 2, "rig: the process ended at $cut places, too few to tell")
        assertEquals(emptyList(), left, "the login that the question counted was left behind; where the process ended")
    }

    @Test fun theCountedLoginGoesWithASignOut() = runBlocking<Unit> { goesWhereverTheAppStops { TheVeryEntriesRig.signingOut() } }

    @Test fun theCountedLoginGoesWithTheForgottenServer() = runBlocking<Unit> { goesWhereverTheAppStops { TheVeryEntriesRig.forgettingTheServer() } }

    @Test fun theCountedLoginGoesWithTheServerForgottenAtTheNewAddress() = runBlocking<Unit> {
        goesWhereverTheAppStops { TheVeryEntriesRig.forgettingTheServerAtTheNewAddress() }
    }

    @Test fun theCountedLoginGoesWithTheAccountForgottenAfterADeletionWithNoAnswer() = runBlocking<Unit> {
        goesWhereverTheAppStops { TheVeryEntriesRig.forgettingAfterAnUnansweredDeletion() }
    }

    @Test fun theCountedLoginGoesWithTheForgottenEarlierAccount() = runBlocking<Unit> { goesWhereverTheAppStops { TheVeryEntriesRig.forgettingAnEarlierAccount() } }

    @Test fun theCountedLoginGoesWithTheRemovedOperatorAccount() = runBlocking<Unit> { goesWhereverTheAppStops { TheVeryEntriesRig.removingAHeldOperatorAccount() } }

    // ---- the next start finishes the end ----

    /**
     * The process ends right after the write that [ends] names, with the end marked at rest. The login that the question
     * counted went before that mark, or it still waits, and another login is filed as the process ends. The next start
     * finishes the end: the counted login is gone then, and the other one stays.
     */
    private suspend fun finishedAtTheNextStart(q: Question, ends: (key: String, value: String?) -> Boolean) {
        val e = q.e
        val asked = q.ask()
        assertEquals(1, q.caughtLogins(asked), "rig: the question counts the login that waits")
        var filed: String? = null
        e.stop.after = { key, value -> ends(key, value).also { if (it) filed = q.fileByHand() } }
        runCatching { q.yes(asked) }
        val since = assertNotNull(filed, "rig: the process ended right after that write")
        assertEquals(setOf(since), q.waiting() - q.counted, "rig: the login that was filed as it ended waits")
        runCatching { e.app.close() }
        RestoredStopRig.env(crypto, from = e)
        assertEquals(setOf(since), q.waiting(), "the next start takes the login that the question counted, and leaves the one that came since")
    }

    @Test fun aSignOutThatTheNextStartFinishes() = runBlocking<Unit> {
        finishedAtTheNextStart(TheVeryEntriesRig.signingOut()) { key, value -> key == SessionKeeper.OWN_ENDS_KEY && value != null }
    }

    @Test fun aForgettingOfTheServerThatTheNextStartFinishes() = runBlocking<Unit> {
        finishedAtTheNextStart(TheVeryEntriesRig.forgettingTheServer()) { key, value -> key == SessionKeeper.KEY && value == null }
    }

    @Test fun aForgettingAfterADeletionWithNoAnswerThatTheNextStartFinishes() = runBlocking<Unit> {
        finishedAtTheNextStart(TheVeryEntriesRig.forgettingAfterAnUnansweredDeletion()) { key, value -> key == SessionKeeper.KEY && value == null }
    }

    @Test fun aForgettingOfAnEarlierAccountThatTheNextStartFinishes() = runBlocking<Unit> {
        finishedAtTheNextStart(TheVeryEntriesRig.forgettingAnEarlierAccount()) { key, value -> key.startsWith(SessionKeeper.EMAIL_BINDING_PREFIX) && value == null }
    }

    // ---- a question that said the logins stay ----

    @Test fun aSignOutOverAStoppedCopyKeepsTheLoginsAlsoWhereTheAppStopsWhileTheServerIsAsked() = runBlocking<Unit> {
        val e = process().e
        e.stoppedByMark()
        val caught = e.catches("caught")
        val check = assertNotNull(e.app.signOutCheck(), "rig: signed in")
        assertTrue(check.restoredStop, "rig: the question asks about the backup file")
        assertEquals(CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_ONE, check.caughtKeptLine?.key, "rig: the question says that the login stays")
        e.stop.at = { key, value -> key == SessionKeeper.KEY && value == null } // Nothing is written while the server is asked: this is the next write.
        runCatching { e.app.signOutConfirmed(check) }
        assertTrue(e.stop.stopped, "rig: the process ended after the server was asked, before the session went")
        assertEquals(setOf(caught), e.queue.entries().keys, "rig: the login waits as it ended")
        runCatching { e.app.close() }
        RestoredStopRig.env(crypto, from = e)
        assertEquals(setOf(caught), e.queue.entries().keys, "the next start finishes the sign-out, and the login stays, as the question said")
    }

    private val done = PlainResult.DONE

    /** A question over a stopped copy that said the login stays: that login's entry, and the yes. */
    private class Stays(val e: RestoredStopRig.Env, val login: String, val yes: suspend () -> Any?)

    private suspend fun signingOutOverAStoppedCopy(): Stays {
        val e = process().e
        e.stoppedByMark()
        val caught = e.catches("caught")
        val check = assertNotNull(e.app.signOutCheck(), "rig: signed in")
        assertEquals(CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_ONE, check.caughtKeptLine?.key, "rig: the question says that the login stays")
        return Stays(e, caught) { e.app.signOutConfirmed(check) }
    }

    private suspend fun forgettingTheAccountOverAStoppedCopy(): Stays {
        val e = process().e
        e.stoppedByMark()
        val caught = e.catches("caught")
        val kept = assertNotNull(e.app.keeper.session, "rig: signed in")
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(kept.origin, kept.userId, true)
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_CAUGHT_LOGINS_KEPT_ONE, check.caughtKeptLine?.key, "rig: the question says that the login stays")
        return Stays(e, caught) { e.app.forgetAfterUnknownDeletion(check) }
    }

    /**
     * [road]'s question gets its yes in a new process each time, and that process ends at the first write the yes makes to
     * the device's stores, then at the second, and so on, until a yes runs whole. The login waits once the next process has
     * started, wherever the one before ended.
     */
    private suspend fun staysWhereverTheAppStops(road: suspend () -> Stays) {
        val lost = ArrayList<String>()
        var cut = 0
        var whole = false
        while (!whole) {
            cut++
            val k = road()
            val e = k.e
            var writes = 0
            var endedAt = ""
            e.stop.at = { key, _ -> (++writes == cut).also { if (it) endedAt = key } }
            val answer = runCatching { k.yes() }
            whole = !e.stop.stopped
            if (whole) assertEquals(done, answer.getOrThrow(), "rig: the yes that nothing cut is taken")
            runCatching { e.app.close() }
            RestoredStopRig.env(crypto, from = e)
            if (k.login !in e.queue.entries()) lost += if (whole) "not cut" else "write $cut ($endedAt)"
            assertTrue(cut < 100, "rig: the yes ends")
        }
        assertTrue(cut > 2, "rig: the process ended at $cut places, too few to tell")
        assertEquals(emptyList(), lost, "a login went that the question said stays; where the process ended")
    }

    @Test fun aSignOutOverAStoppedCopyKeepsTheLoginsWhereverTheAppStops() = runBlocking<Unit> { staysWhereverTheAppStops { signingOutOverAStoppedCopy() } }

    @Test fun aForgettingAfterADeletionWithNoAnswerOverAStoppedCopyKeepsTheLoginsWhereverTheAppStops() = runBlocking<Unit> {
        staysWhereverTheAppStops { forgettingTheAccountOverAStoppedCopy() }
    }

    @Test fun aSignOutOverAStoppedCopyThatNothingCutsKeepsTheLogins() = runBlocking<Unit> {
        val k = signingOutOverAStoppedCopy()
        assertEquals(done, k.yes(), "rig: the yes is taken")
        assertEquals(setOf(k.login), k.e.queue.entries().keys, "the login stays, as the question said")
        runCatching { k.e.app.close() }
        RestoredStopRig.env(crypto, from = k.e)
        assertEquals(setOf(k.login), k.e.queue.entries().keys, "and the next start leaves it")
    }
}
