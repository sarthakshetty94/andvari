package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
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
 * The forgetting of an account on this device after a deletion whose outcome is not known, over a copy stopped at a jump
 * of the server's change counter, with logins the phone caught waiting and no change waiting, never says "Every change on
 * this device has synced." Over such a copy the count of caught logins is 0 without reading the queue (the forgetting
 * keeps those logins for the account's next sign-in), so that count is not what keeps the line away.
 */
class EngineRestoredStopForgetSyncedLineTest {
    private val crypto = createCryptoProvider()

    /** A login the phone caught for [userId] at [origin], as the queue keeps it: its outside names the account. */
    private fun Env.caughtFor(origin: String, userId: String) {
        val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA"))
        assertTrue(queue.add(SaveQueue.newId(crypto), bytes), "rig: the caught login is kept in the queue")
    }

    @Test fun overAStoppedCopyTheQuestionNeverSaysEveryChangeSynced() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedThroughCourse()
        val (origin, userId) = e.account()
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(origin, userId, true)
        e.caughtFor(origin, userId)
        assertEquals(1, e.app.stores.caughtWaiting(origin, userId), "rig: one login the phone caught for the account waits")
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        assertTrue(check.restoredStop, "rig: over the copy stopped at the jump")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, check.restoredLine?.key, "rig: the question asks about a backup file first")
        assertEquals(0, check.unsentChanges, "rig: no change waits")
        assertEquals(0, check.heldCopies, "rig: no vault is kept under Recently removed")
        assertNull(check.passkeysLine, "rig: no passkey waits")
        val caught = check.caughtLoginsWaiting(e.queue)
        assertEquals(0, caught, "rig: over the stop the count does not read the queue, as the forgetting keeps those logins")
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT, check.unsentLine.key, "rig: the line for no change waiting")
        assertNull(check.unsentLineWith(caught), "over a stopped copy with caught logins waiting, never \"Every change on this device has synced.\"")
    }
}
