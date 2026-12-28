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
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Delete account and a login autofill catches for the account while the server is asked: its capture read the account's
 * key before the deletion held it back. The open content reads the extensions' queue meanwhile and takes the login into
 * the vault, and the server takes it there, before it answers the deletion. The login then goes with the account, its only
 * copy in the vault, so the first screen's notice says that it came after the yes and went, as it does for one that still
 * waits when the deletion ends ([EngineDeletionLateCaughtLoginsSaidTest]).
 */
class EngineDeletionLateLoginTakenIntoTheVaultSaidTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))

    /** [inner] as a capture that read [key] before the yes sees it: that key published, the entries the queue's own. */
    private class KeyReadBefore(private val inner: SaveQueueStore, private val key: ByteArray) : SaveQueueStore by inner {
        override fun publication(): ByteArray? = key
    }

    /**
     * A login whose capture began before the yes, sealed to [key], the key it read then: its entry lands in the queue now,
     * after the yes's count, while the yes holds the key back.
     */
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

    @Test fun aLoginTheVaultTookWhileTheServerWasAskedIsSaidWhenItGoes() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val u = e.account().second
        val screen = e.question()
        assertEquals(0, screen.caughtLogins, "rig: the yes counts no caught login")
        // The capture reads the account's key before the deletion holds it back.
        val key = assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        val c = assertNotNull(e.app.content, "rig: the vault and its content are open")
        var late: SaveQueued? = null
        var read: ActionResult? = null
        var leftTheQueue = false
        var taken = 0
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            // The login lands in the queue while the server is asked: after the yes was counted.
            late = e.captureBegunBefore(key, "late")
            // The open content reads the extensions' queue meanwhile, as it does after a sync or on a return to the app.
            val before = e.server.takenIds.size
            read = c.readSaveQueue()
            taken = e.server.takenIds.size - before
            leftTheQueue = u !in e.waiting()
        }
        val result = e.app.settings.deleteAccount(screen, EMAIL, STRONG, null)
        assertEquals(SaveQueued.QUEUED, late, "rig: the login was caught while the server was asked")
        assertEquals(ActionResult.Ok, read, "rig: the content read the queue while the server was asked")
        assertEquals(DeletionResult.DONE, result, "rig: the deletion is done")
        val said = assertNotNull(assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "rig: the first screen").accountDeleted, "rig: the deletion is said")
        // Whether the content took the login into the vault at that read, or left it waiting while the account's key was
        // held back, it came after the yes and goes with the account, so the notice says it. Where it went is in the message.
        val where = if (leftTheQueue && taken > 0) "the vault took it" else if (leftTheQueue) "it left the queue" else "it stayed waiting"
        assertEquals(
            CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, said.lateLine?.key,
            "the login caught after the yes went with the account, and the notice says so (at the content's read, $where)",
        )
        assertTrue(u !in e.waiting(), "no login of the account stays waiting on this device")
    }
}
