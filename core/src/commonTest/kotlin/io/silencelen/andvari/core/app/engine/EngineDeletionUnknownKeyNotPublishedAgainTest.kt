package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Delete account where the outcome is not known (the store refuses its mark, or the work that sent the request is
 * cancelled before an answer is read): the account's key, held back from the yes, is not published again in this run
 * of the app, nor by the content's next read of the extensions' queue. An answer that proves the account is there still
 * gives it back. Read only through calls that exist before the deletion held the key back.
 */
class EngineDeletionUnknownKeyNotPublishedAgainTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))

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

    /** The content open now reads the extensions' queue: the read that publishes the key at a sync. */
    private suspend fun Env.readQueue() {
        val c = assertNotNull(app.content, "rig: the vault and its content are open")
        assertEquals(ActionResult.Ok, c.readSaveQueue(), "rig: the content read the queue")
    }

    @Test fun anUnknownOutcomeWhoseMarkTheStoreRefusesKeepsTheKeyBack() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(io.silencelen.andvari.core.client.net.NoAnswerKind.TRANSPORT)
        val (o, u) = e.account()
        val screen = e.question()
        assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        // The store refuses the mark of an outcome not known, and only that write: the hook throws at it.
        var refused = false
        e.stop.at = { key, value ->
            if (key.startsWith(EngineAccountSettings.OUTCOME_UNKNOWN_KEY) && value != null) {
                refused = true
                throw IllegalStateException("the device's store refused the mark of an outcome not known")
            }
            false
        }
        val r = runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        assertTrue(refused && !e.stop.stopped, "rig: the store refused that mark, and nothing else")
        assertTrue(r.isFailure, "rig: the deletion threw at that mark; it answered ${r.getOrNull()}")
        assertNull(e.state.get("${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}$o|$u"), "rig: nothing durable says the outcome is not known")
        assertEquals(o to u, e.account(), "rig: the account is still kept here")
        assertNull(e.queue.publication(), "the outcome is not known: the account's key is not published again")
        e.readQueue()
        assertNull(e.queue.publication(), "nor by the content's next read of the queue")
        assertNotEquals(
            SaveQueued.QUEUED, ContentCapture.queue(e.queue, crypto, site, "late@example.com", "secret-late", e.instance.now),
            "a login caught now is refused before its site",
        )
    }

    @Test fun aDeletionCancelledAfterItsRequestWentKeepsTheKeyBack() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val screen = e.question()
        assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        // The request reaches the server; then the work that sent it is cancelled before an answer is read.
        e.server.during[WireRoute.ACCOUNT_DELETE] = { throw kotlinx.coroutines.CancellationException("the work went while the request was out") }
        val r = runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        kotlin.test.assertIs<kotlinx.coroutines.CancellationException>(r.exceptionOrNull(), "rig: the deletion was cancelled; it answered ${r.getOrNull()}")
        assertTrue(e.server.sent.any { it.route == WireRoute.ACCOUNT_DELETE }, "rig: the request went")
        assertNull(e.queue.publication(), "the outcome is not known: the account's key is not published again")
        e.readQueue()
        assertNull(e.queue.publication(), "nor by the content's next read of the queue")
    }

    @Test fun aServerThatAsksForTheCodeGivesTheKeyBack() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId)
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":true}""", 200)
        val screen = e.question()
        val before = assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        assertEquals(io.silencelen.andvari.core.app.DeletionResult.CODE_NEEDED, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "rig: the preview asks for the code")
        kotlin.test.assertContentEquals(before, e.queue.publication(), "the server's preview answered: the account is there, and its key is published again")
    }
}
