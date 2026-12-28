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
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An opening reads the account's keys, and Delete account runs while that request is out. The deletion's own request
 * gets no answer, so its outcome is not known. The server answered the read while the account was still there, but the
 * answer comes back after the deletion's outcome, and it says nothing about the deletion. So the mark that the outcome
 * is not known stands, the account's key stays barred, and the content's next read of the extensions' queue publishes
 * no key. Read only through calls that exist before a read of the keys left that mark alone.
 */
class EngineDeletionStaleThereAnswerKeepsTheBarTest {
    private val crypto = createCryptoProvider()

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

    @Test fun anAnswerThatTheAccountIsThereFromBeforeTheDeletionKeepsTheBar() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val (o, u) = e.account()
        val mark = "${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}$o|$u"
        val screen = e.question()
        assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        var answered: DeletionResult? = null
        var markedWhileOut = false
        var barredWhileOut = false
        // The server holds the read of the account's keys. Meanwhile the yes is pressed, and its request gets no answer.
        // Then the read's answer comes back: the account is there, as it was when the server answered.
        e.server.during[WireRoute.ACCOUNT_KEYS] = {
            answered = e.app.settings.deleteAccount(screen, EMAIL, STRONG, null)
            markedWhileOut = e.state.get(mark) != null
            barredWhileOut = e.app.stores.keyBarred(OriginCanon.canonicalOrigin(o), u)
        }
        val before = e.server.sent.size
        e.app.readAccountKeys(o, u)
        val routes = e.server.sent.drop(before).map { it.route }
        assertEquals(WireRoute.ACCOUNT_KEYS, routes.firstOrNull(), "rig: the read of the account's keys went first")
        assertTrue(WireRoute.ACCOUNT_DELETE in routes, "rig: the deletion's request went while the read was out")
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, answered, "rig: the deletion's outcome is not known")
        assertTrue(markedWhileOut && barredWhileOut, "rig: before the read's answer came back, the mark stood and the account's key was barred")
        assertEquals(o to u, e.account(), "rig: the account is still kept here, so the read's answer is taken")
        assertNotNull(e.state.get(mark), "an answer that the account is there, given before the deletion, leaves the mark that its outcome is not known")
        assertTrue(e.app.stores.keyBarred(OriginCanon.canonicalOrigin(o), u), "the account's key stays barred")
        e.readQueue()
        assertNull(e.queue.publication(), "the content's next read of the queue publishes no key")
    }
}
