package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Delete account where the server refuses the request: the account's key, held back from the yes, goes back by the
 * refusal's code only. The codes that say the account is there and this request did nothing give it back. Every other
 * code keeps it back, also at the content's next read of the extensions' queue: the transport may send the request
 * again after a copy that deleted, or another device may delete the account before the send, and those are refused so
 * too. One case per code. Read only through calls that exist before the deletion held the key back.
 */
class EngineDeletionKeyBackByCodeTest {
    private val crypto = createCryptoProvider()

    /**
     * A vault open with its copy at rest, whose server answers the deletion's preview and refuses its request with
     * [status] and [code]; then Delete account. Answers the key published before the yes.
     */
    private suspend fun refusedWith(status: Int, code: String): Pair<Env, ByteArray> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId)
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Refused(status, WireError(code, code))
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "rig: the screen opened on the server's preview")
        val screen = assertNotNull(e.app.snapshot.account?.deletion)
        val kept = e.account()
        val before = assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        e.app.settings.deleteAccount(screen, EMAIL, STRONG, null)
        assertTrue(e.server.sent.any { it.route == WireRoute.ACCOUNT_DELETE }, "rig: the request went")
        assertEquals(kept, e.account(), "rig: the account is still kept here")
        return e to before
    }

    /** The server's [code] says the account is there: its key is published again at once. */
    private suspend fun givesBack(status: Int, code: String) {
        val (e, before) = refusedWith(status, code)
        assertContentEquals(before, e.queue.publication(), "$status $code: the account is there, and its key is published again")
    }

    /** The server's [code] proves nothing about the account: its key stays back, also at the content's next read. */
    private suspend fun keepsBack(status: Int, code: String) {
        val (e, _) = refusedWith(status, code)
        assertNull(e.queue.publication(), "$status $code: the outcome is not known, and the account's key is not published again")
        val c = assertNotNull(e.app.content, "rig: the vault and its content are open")
        assertEquals(ActionResult.Ok, c.readSaveQueue(), "rig: the content read the queue")
        assertNull(e.queue.publication(), "$status $code: nor by the content's next read of the queue")
    }

    @Test fun blockedGivesTheKeyBack() = runBlocking<Unit> { givesBack(409, "account_delete_blocked") }

    @Test fun logStaleGivesTheKeyBack() = runBlocking<Unit> { givesBack(409, "account_delete_log_stale") }

    @Test fun atAheadGivesTheKeyBack() = runBlocking<Unit> { givesBack(400, "at_ahead") }

    @Test fun codeRequiredGivesTheKeyBack() = runBlocking<Unit> { givesBack(400, "totp_code_required") }

    @Test fun wrongCodeGivesTheKeyBack() = runBlocking<Unit> { givesBack(400, "bad_totp_code") }

    @Test fun addressMismatchGivesTheKeyBack() = runBlocking<Unit> { givesBack(400, "confirm_email_mismatch") }

    @Test fun unauthorizedKeepsTheKeyBack() = runBlocking<Unit> { keepsBack(401, "unauthorized") }

    @Test fun reauthRequiredKeepsTheKeyBack() = runBlocking<Unit> { keepsBack(403, "reauth_required") }

    @Test fun refusedProofKeepsTheKeyBack() = runBlocking<Unit> { keepsBack(403, "reauth_failed") }

    @Test fun notFoundKeepsTheKeyBack() = runBlocking<Unit> { keepsBack(404, "not_found") }

    @Test fun goneKeepsTheKeyBack() = runBlocking<Unit> { keepsBack(410, "gone") }

    /**
     * A 426 also stops the server on this device (the update screen takes over): while that stands, the content reads no
     * queue, so no read can publish the key. The key stays back, and the content's read is refused as that stop.
     */
    @Test fun upgradeRequiredKeepsTheKeyBack() = runBlocking<Unit> {
        val (e, _) = refusedWith(426, "upgrade_required")
        assertNull(e.queue.publication(), "426 upgrade_required: the outcome is not known, and the account's key is not published again")
        val c = assertNotNull(e.app.content, "rig: the vault and its content are open")
        assertEquals(ActionResult.Failed(ContentCopy.SERVER_STOPPED), c.readSaveQueue(), "the 426 stopped the server here: the content reads no queue")
        assertNull(e.queue.publication(), "426 upgrade_required: nor after the content's refused read")
    }

    @Test fun rateLimitedKeepsTheKeyBack() = runBlocking<Unit> { keepsBack(429, "rate_limited") }

    @Test fun badLeavesFromTheServerKeepsTheKeyBack() = runBlocking<Unit> { keepsBack(400, "bad_leaves") }

    @Test fun aCodeThisBuildDoesNotKnowKeepsTheKeyBack() = runBlocking<Unit> { keepsBack(400, "not_a_known_code") }
}
