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
 * Delete account pressed a second time while the first yes's request is out: the second is refused at once, before
 * anything, and the first one's hold on the account's key stands, so the content's read of the extensions' queue
 * meanwhile publishes no key. Read only through calls that exist before the deletion held the key back, and before a
 * second yes was refused.
 */
class EngineDeletionSecondYesWhileTheFirstIsOutTest {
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

    @Test fun aSecondYesWhileTheFirstIsOutIsRefusedAndTheKeyStaysHeld() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val screen = e.question()
        assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        var second: io.silencelen.andvari.core.app.DeletionResult? = null
        var published: ByteArray? = byteArrayOf(1)
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            // A second press of the same yes while the first one's request is out (it would send nothing: no password).
            second = e.app.settings.deleteAccount(screen, EMAIL, "", null)
            e.readQueue()
            published = e.queue.publication()
        }
        assertEquals(io.silencelen.andvari.core.app.DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "rig: the first yes deleted the account")
        assertNull(published, "while the first yes's request is out, no key is published, whatever a second yes did")
        assertEquals("UNDER_WAY", second?.name, "a second yes while the first is out is refused before anything")
    }
}
