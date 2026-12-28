package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An opening reads the account's keys while a Delete account is already out. The deletion's own request gets no answer,
 * so its outcome is not known, and the deletion ends before the read's answer comes back. The server answered the read
 * while the deletion was out, so its answer says nothing about the deletion: the mark that the outcome is not known
 * stands, the account's key stays barred, and the content's next read of the extensions' queue publishes no key.
 * The opposite: a read that goes after the deletion has ended, with none out and none begun since, settles the mark, and
 * the content's next read of the queue publishes the key again. Read only through calls that exist before a read of the
 * keys left that mark alone.
 */
class EngineDeletionOutWhenTheKeysReadWentKeepsTheBarTest {
    private val crypto = createCryptoProvider()

    /** The longest any step here waits for another. */
    private val waitMs = 10_000L

    /** A vault open with its copy at rest, whose server answers the deletion's preview and gives its request no answer. */
    private suspend fun Env.ready(): Env {
        copyAtRest()
        val personal = assertNotNull(app.keeper.established?.account?.personalVaultId)
        server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        server.override[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        return this
    }

    private suspend fun Env.question(): DeletionScreen {
        assertEquals(PlainResult.DONE, app.settings.openDeletion())
        return assertNotNull(app.snapshot.account?.deletion)
    }

    /** The content open now reads the extensions' queue: the read that publishes the key at a sync. */
    private suspend fun Env.readQueue() {
        val c = assertNotNull(app.content, "rig: the vault and its content are open")
        assertEquals(ActionResult.Ok, c.readSaveQueue(), "rig: the content read the queue")
    }

    /** The mark that the outcome of the account's deletion is not known. */
    private fun markOf(o: String, u: String) = "${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}$o|$u"

    private fun Env.barred(o: String, u: String): Boolean = app.stores.keyBarred(OriginCanon.canonicalOrigin(o), u)

    @Test fun aReadSentWhileTheDeletionWasOutAndAnsweredAfterItEndedKeepsTheBar() = runBlocking<Unit> {
        val scope = this
        val e = RestoredStopRig.env(crypto).ready()
        val (o, u) = e.account()
        val mark = markOf(o, u)
        val screen = e.question()
        assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        val readSent = CompletableDeferred<Unit>()
        val deletionEnded = CompletableDeferred<Unit>()
        var read: Job? = null
        // The deletion's request is out: the read of the account's keys goes now, and the server holds it until the
        // deletion has ended.
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            e.server.during[WireRoute.ACCOUNT_KEYS] = {
                readSent.complete(Unit)
                withTimeout(waitMs) { deletionEnded.await() }
            }
            read = scope.launch { e.app.readAccountKeys(o, u) }
            withTimeout(waitMs) { readSent.await() }
        }
        assertEquals(
            DeletionResult.OUTCOME_UNKNOWN, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null),
            "rig: the deletion's outcome is not known",
        )
        assertTrue(readSent.isCompleted, "rig: the read of the account's keys went while the deletion's request was out")
        assertNotNull(e.state.get(mark), "rig: the deletion has ended, and the mark that its outcome is not known stands")
        assertTrue(e.barred(o, u), "rig: the account's key is barred")
        deletionEnded.complete(Unit)
        withTimeout(waitMs) { assertNotNull(read, "rig: the read was launched").join() }
        assertEquals(o to u, e.account(), "rig: the account is still kept here, so the read's answer is taken")
        assertNotNull(
            e.state.get(mark),
            "an answer to a read that went while the deletion was out leaves the mark that its outcome is not known",
        )
        assertTrue(e.barred(o, u), "the account's key stays barred")
        e.readQueue()
        assertNull(e.queue.publication(), "the content's next read of the queue publishes no key")
    }

    @Test fun aReadSentAfterTheDeletionEndedWithNoneOutSettlesTheMark() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val (o, u) = e.account()
        val mark = markOf(o, u)
        val screen = e.question()
        assertEquals(
            DeletionResult.OUTCOME_UNKNOWN, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null),
            "rig: the deletion's outcome is not known",
        )
        assertNotNull(e.state.get(mark), "rig: the mark that the deletion's outcome is not known stands")
        assertTrue(e.barred(o, u), "rig: the account's key is barred")
        assertNull(e.queue.publication(), "rig: no key is published after the deletion")
        val before = e.server.sent.size
        e.app.readAccountKeys(o, u)
        assertTrue(WireRoute.ACCOUNT_KEYS in e.server.sent.drop(before).map { it.route }, "rig: the read of the account's keys went")
        assertEquals(o to u, e.account(), "rig: the account is still kept here, so the read's answer is taken")
        assertNull(
            e.state.get(mark),
            "no deletion was out when the read went, none is out now and none began since: its answer settles the mark",
        )
        assertFalse(e.barred(o, u), "the account's key is no longer barred")
        e.readQueue()
        assertNotNull(e.queue.publication(), "the content's next read of the queue publishes the key again")
    }
}
