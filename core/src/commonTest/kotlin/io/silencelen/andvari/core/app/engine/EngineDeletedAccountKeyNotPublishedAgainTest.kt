package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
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
 * Delete account after the server answered that the account is deleted, where the finish here throws before the account
 * is forgotten (a write to the device's store fails): the key the extensions seal caught logins to is the deleted
 * account's, and it is not published again in this process, although the account is still kept here when the throw
 * comes. Read only through calls that exist before the deletion held the key back.
 */
class EngineDeletedAccountKeyNotPublishedAgainTest {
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

    @Test fun aFinishThatThrowsAfterTheServerSaidDeletedLeavesNoKeyOfTheAccountPublished() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val kept = e.account()
        val screen = e.question()
        assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        // The deletion's mark is written; the first write after it fails, and so does every write after that: the finish
        // throws before the keeper forgets the account.
        var marked = false
        e.stop.at = { key, value ->
            if (!marked) {
                marked = key == EngineAccountSettings.DELETION_KEY && value != null
                false
            } else true
        }
        val r = runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        assertTrue(marked && e.stop.stopped, "rig: a write after the deletion's mark failed")
        assertTrue(r.isFailure, "rig: the finish threw; it answered ${r.getOrNull()}")
        assertEquals(kept, e.account(), "rig: the deleted account is still kept here")
        assertNull(e.queue.publication(), "the server said the account is deleted: its key is not published again")
        assertNotEquals(
            SaveQueued.QUEUED, ContentCapture.queue(e.queue, crypto, site, "late@example.com", "secret-late", e.instance.now),
            "a login caught now is refused before its site",
        )
    }
}
