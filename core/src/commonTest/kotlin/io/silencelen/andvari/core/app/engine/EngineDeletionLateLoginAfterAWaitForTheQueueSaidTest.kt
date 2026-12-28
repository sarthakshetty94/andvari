package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Delete account and a login autofill catches for the account while the server is asked, met by a read of the
 * extensions' queue that began before the yes. That read waited for the saves' lock, which an earlier read held while the
 * server held its write of an earlier login, and it reads the queue only after the yes was counted and the late login
 * landed. The late login must stay waiting, so that the deletion's end counts it as late, says it and removes it, as it
 * does for a late login no read met ([EngineDeletionLateCaughtLoginsSaidTest]).
 */
class EngineDeletionLateLoginAfterAWaitForTheQueueSaidTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))

    /** [inner] as a capture that read [key] before the yes sees it: that key published, the entries the queue's own. */
    private class KeyReadBefore(private val inner: SaveQueueStore, private val key: ByteArray) : SaveQueueStore by inner {
        override fun publication(): ByteArray? = key
    }

    /** A login whose capture read [key], the account's key before the yes, and sealed to it: its entry lands in the queue now. */
    private fun Env.captureBegunBefore(key: ByteArray, user: String): SaveQueued =
        ContentCapture.queue(KeyReadBefore(queue, key), crypto, site, "$user@example.com", "secret-$user", instance.now)

    /** Whose caught logins wait, by account id; an entry whose outside does not read is left out. */
    private fun Env.waiting(): List<String> = queue.entries().values.mapNotNull { QueueEntries.decode(it) }.map { it.userId }

    /** A vault open with its copy at rest, whose server answers the deletion's preview and its request. */
    private suspend fun Env.ready(): Env {
        copyAtRest()
        val personal = assertNotNull(app.keeper.established?.account?.personalVaultId)
        server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        return this
    }

    private suspend fun Env.question(): DeletionScreen {
        assertEquals(PlainResult.DONE, app.settings.openDeletion())
        return assertNotNull(app.snapshot.account?.deletion)
    }

    @Test fun aLoginThatLandsWhileAReadWaitsForTheSavesLockIsSaidWhenItGoes() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val u = e.account().second
        // The captures read the account's key before the deletion holds it back.
        val key = assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        val c = assertNotNull(e.app.content, "rig: the vault and its content are open")
        assertEquals(SaveQueued.QUEUED, e.captureBegunBefore(key, "early"), "rig: an earlier login waits in the queue")
        // The server holds the write of the earlier login until it is let go: the read that writes it holds the saves'
        // lock all that time.
        val atServer = CompletableDeferred<Unit>()
        val letGo = CompletableDeferred<Unit>()
        e.server.during[WireRoute.PUSH] = {
            atServer.complete(Unit)
            withTimeoutOrNull(WAIT_MS) { letGo.await() }
        }
        try {
            val first = async(start = CoroutineStart.UNDISPATCHED) { c.readSaveQueue() }
            assertNotNull(withTimeoutOrNull(WAIT_MS) { atServer.await() }, "rig: the first read's write of the earlier login is held at the server")
            // A second read of the queue begins before the yes. Before it reads the queue, nothing in it waits but for the
            // saves' lock, so a read still under way that sent nothing waits for that lock.
            val writes = e.server.seen.count { it == WireRoute.PUSH }
            val second = async(start = CoroutineStart.UNDISPATCHED) { c.readSaveQueue() }
            assertFalse(second.isCompleted, "rig: the second read waits for the saves' lock")
            assertEquals(writes, e.server.seen.count { it == WireRoute.PUSH }, "rig: the second read sent nothing")
            val screen = e.question()
            assertEquals(1, screen.caughtLogins, "rig: the yes counts the earlier login")
            var late: SaveQueued? = null
            var reads: Pair<ActionResult, ActionResult>? = null
            var taken = 0
            e.server.during[WireRoute.ACCOUNT_DELETE] = {
                // The login lands in the queue while the server is asked: after the yes was counted.
                late = e.captureBegunBefore(key, "late")
                // The server answers the earlier write: the first read ends and lets the saves' lock go, and the second read
                // goes on and reads the queue with the late login in it.
                val before = e.server.takenIds.size
                letGo.complete(Unit)
                reads = withTimeoutOrNull(WAIT_MS) { first.await() to second.await() }
                taken = e.server.takenIds.size - before
            }
            val result = e.app.settings.deleteAccount(screen, EMAIL, STRONG, null)
            assertEquals(SaveQueued.QUEUED, late, "rig: the login was caught while the server was asked")
            val (firstRead, secondRead) = assertNotNull(reads, "rig: both reads ended while the server was asked")
            assertEquals(ActionResult.Ok, firstRead, "rig: the first read answers Ok")
            assertEquals(ActionResult.Ok, secondRead, "rig: the second read answers Ok while the account's key is held")
            assertEquals(DeletionResult.DONE, result, "rig: the deletion is done")
            val said = assertNotNull(assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "rig: the first screen").accountDeleted, "rig: the deletion is said")
            // The server took the earlier login's write, and the late login's too where the second read wrote it into the vault.
            val where = if (taken > 1) "the second read wrote it into the vault" else "the second read left it waiting"
            assertEquals(
                CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, said.lateLine?.key,
                "the login caught after the yes goes with the account, and the notice says so ($where)",
            )
            assertTrue(u !in e.waiting(), "no login of the account stays waiting on this device")
        } finally {
            // Whatever failed above, the held write is let go, so no read is left waiting.
            letGo.complete(Unit)
        }
    }

    private companion object {
        /** The most any one wait of this test lasts before it gives up: a fault fails the test and never hangs it. */
        const val WAIT_MS = 10_000L
    }
}
