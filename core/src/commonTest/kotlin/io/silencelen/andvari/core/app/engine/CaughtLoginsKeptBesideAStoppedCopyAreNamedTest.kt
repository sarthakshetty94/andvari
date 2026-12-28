package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A login the phone caught beside a copy stopped at a jump stays through the sign-out and through the forgetting after
 * a deletion that got no answer. Each question names it as kept, and says how long andvari can still save it: the line
 * stands in the place that the line of lost logins has over a copy that is not stopped. With none caught, there is no
 * such line.
 */
class CaughtLoginsKeptBesideAStoppedCopyAreNamedTest {
    private val crypto = createCryptoProvider()

    /** Where [caught], one login the phone caught for the account kept now waits, filed by its outside as the extension files it. */
    private fun Env.caughtFor(caught: Boolean) {
        val (origin, userId) = account()
        if (caught) {
            val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA"))
            assertTrue(queue.add(SaveQueue.newId(crypto), bytes), "rig: the caught login is kept in the queue")
        }
        assertEquals(if (caught) 1 else 0, app.stores.caughtWaiting(origin, userId), "rig: the logins the phone caught for the account that wait")
    }

    /** A copy at rest stopped by its mark, then locked, with [caught]: the sign-out's check over the stopped copy. */
    private suspend fun Env.signOutOverTheStop(caught: Boolean): SignOutCheck {
        stoppedByMark()
        app.lock()
        caughtFor(caught)
        val check = assertNotNull(app.signOutCheck(), "rig: a sign-out is offered")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key, "rig: over the stopped copy")
        assertEquals(0, check.caughtLogins, "rig: the sign-out takes no caught login there")
        return check
    }

    /** A copy at rest stopped through the stop's own course, its deletion with no answer, with [caught]: the offer's check. */
    private suspend fun Env.forgetOverTheStop(caught: Boolean): ForgetUnknownDeletion {
        stoppedThroughCourse()
        val (origin, userId) = account()
        app.accountSettingsPart.setDeletionOutcomeUnknown(origin, userId, true)
        caughtFor(caught)
        val check = assertNotNull(app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        assertTrue(check.restoredStop, "rig: over the copy stopped at the jump")
        assertNull(check.caughtLine(check.caughtLoginsWaiting(queue)), "rig: no line says that a caught login is lost")
        return check
    }

    @Test fun theSignOutNamesTheLoginItKeepsBesideTheStoppedCopy() = runBlocking<Unit> {
        val check = RestoredStopRig.env(crypto).signOutOverTheStop(caught = true)
        assertEquals(CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_ONE, check.caughtKeptLine?.key, "the sign-out names the login it keeps, and until when andvari can save it")
    }

    @Test fun noneCaught_theSignOutNamesNone() = runBlocking<Unit> {
        assertNull(RestoredStopRig.env(crypto).signOutOverTheStop(caught = false).caughtKeptLine, "none caught: no line of kept logins")
    }

    @Test fun theForgettingAfterAnUnansweredDeletionNamesTheLoginItKeepsBesideTheStoppedCopy() = runBlocking<Unit> {
        val check = RestoredStopRig.env(crypto).forgetOverTheStop(caught = true)
        assertEquals(
            CopyKey.DELETION_UNKNOWN_FORGET_CAUGHT_LOGINS_KEPT_ONE, check.caughtKeptLine?.key,
            "the forgetting names the login it keeps, until when andvari can save it, and what holds if the account was deleted",
        )
    }

    @Test fun noneCaught_theForgettingNamesNone() = runBlocking<Unit> {
        assertNull(RestoredStopRig.env(crypto).forgetOverTheStop(caught = false).caughtKeptLine, "none caught: no line of kept logins")
    }
}
