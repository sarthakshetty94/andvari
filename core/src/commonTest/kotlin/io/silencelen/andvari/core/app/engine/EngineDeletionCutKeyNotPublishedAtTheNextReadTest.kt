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
 * Delete account after the server answered that the account is deleted, where one write to the device's store fails on
 * the way and the deletion throws: the account is still kept here, and the content's next read of the extensions' queue,
 * the read that publishes the key they seal caught logins to, does not publish the deleted account's key. Read only
 * through calls that exist before the deletion held the key back.
 */
class EngineDeletionCutKeyNotPublishedAtTheNextReadTest {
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

    @Test fun aMarkTheStoreRefusesLeavesTheContentOpenAndItsNextReadPublishesNoKey() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val kept = e.account()
        val screen = e.question()
        assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        // The store refuses the deletion's mark alone: the hook throws at that write, so the write is not made and nothing
        // stops; every other write lands.
        var refused = false
        e.stop.at = { key, value ->
            if (key == EngineAccountSettings.DELETION_KEY && value != null) {
                refused = true
                throw IllegalStateException("the device's store refused the deletion's mark")
            }
            false
        }
        val r = runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        assertTrue(refused && !e.stop.stopped, "rig: the store refused the deletion's mark, and nothing else")
        assertTrue(r.isFailure, "rig: the deletion threw at its mark; it answered ${r.getOrNull()}")
        assertNull(e.state.get(EngineAccountSettings.DELETION_KEY), "rig: nothing durable says the account is deleted")
        assertEquals(kept, e.account(), "rig: the deleted account is still kept here")
        e.readQueue()
        assertNull(e.queue.publication(), "the server said the account is deleted: the next read of the queue publishes no key of it")
        assertNotEquals(
            SaveQueued.QUEUED, ContentCapture.queue(e.queue, crypto, site, "late@example.com", "secret-late", e.instance.now),
            "a login caught now is refused before its site",
        )
    }

    @Test fun aFinishCutAfterItsMarkPublishesNoKeyOnceTheAccountIsUnlockedAgain() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val kept = e.account()
        val screen = e.question()
        assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        // The deletion's mark is written; then the store refuses the keeper's note of its own end, the first write the
        // keeper's forgetting makes, and only that write: the keeper's end throws before it lets go of the account.
        var marked = false
        var refused = false
        e.stop.at = { key, value ->
            if (key == EngineAccountSettings.DELETION_KEY && value != null) {
                marked = true
            } else if (marked && !refused && key.endsWith(OWN_ENDS)) {
                refused = true
                throw IllegalStateException("the device's store refused $key")
            }
            false
        }
        val r = runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        assertTrue(marked && refused && !e.stop.stopped, "rig: the mark was written, then the keeper's note of its end was refused")
        assertTrue(r.isFailure, "rig: the finish threw; it answered ${r.getOrNull()}")
        assertNotNull(e.state.get(EngineAccountSettings.DELETION_KEY), "rig: the deletion's mark stays")
        assertEquals(kept, e.account(), "rig: the deleted account is still kept here")
        e.app.lock()
        assertNotNull(e.app.snapshot.locked, "rig: the lock shows the account's lock screen")
        e.unlock()
        e.readQueue()
        assertNull(e.queue.publication(), "the server said the account is deleted: a read of the queue after an unlock publishes no key of it")
    }

    private companion object {
        /** The end of the key under which the keeper notes the ends that the person's own act made. */
        const val OWN_ENDS = ".ownEnds"
    }
}
