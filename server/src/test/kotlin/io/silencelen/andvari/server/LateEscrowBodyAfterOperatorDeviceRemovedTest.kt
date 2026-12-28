package io.silencelen.andvari.server

import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.AuthProof
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The operator's read of an account's recovery copy answers with the copy, the encrypted identity seed and the identity
 * key. The route checks the operator's proof once the body has arrived, and then checks the session again in the
 * transaction that reads and audits. Removing a device ends its sessions but keeps the nonces it was given, so a right
 * proof from an operator's device that is removed while the body is on its way still verifies. The session's check then
 * refuses the request with the answer that the start of a request gives for the removed device's token, 401
 * invalid_credentials. Nothing is handed out, and no read is audited (`operator_escrow_read`).
 */
class LateEscrowBodyAfterOperatorDeviceRemovedTest {
    private val post = HttpMethod.Post

    /** How many reads of a recovery copy are audited (`operator_escrow_read`). */
    private fun escrowReads(s: Services): Long =
        s.db.read { db -> db.count("SELECT COUNT(*) FROM audit WHERE type='operator_escrow_read'") }

    /** Claim: a read of a recovery copy, whose device is removed while its body is on its way, is refused, as at the start of a request; no copy comes back, and no read is audited. */
    @Test
    fun aReadOfARecoveryCopy_whoseDeviceIsRemovedWhileItsBodyIsOnItsWay_isRefused_andNothingIsHandedOut() = testApplication {
        val key = TestKit.Identity().curvePub
        val s = TestKit.services(TestKit.config(recoveryKey = key))
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        val c = client
        val op = Flow.finishSetup(c, s)
        val me = Me("late-escrow@example.com")
        Flow.register(c, s, me, Flow.enrolAuth(s), "operator", Flow.escrow(me, TestKit.recoveryFp(key)))
        val path = "/api/v1/admin/accounts/${me.userId}/escrow"
        val bytes = "{}".encodeToByteArray()
        // The proof as a client makes it: a nonce from row 94 on the operator's session, signed over the held bytes.
        ProofKit.adopt(s, op.userId, op.authKey)
        val purpose = AuthProof.reauthPurpose(post.value, path)
        val nonce = ProofKit.nonceOf(c.call(post, "/api/v1/account/challenge", "{\"purpose\":${JsonPrimitive(purpose)}}", op.token))
        val proof = AuthProof.sign(TestKit.crypto, ProofKit.keysOf(op.authKey).privateKey, purpose, s.config.canonicalOrigin, op.userId, nonce, bytes)
        // The rig sends no header of its own, so the held request goes through a client that adds the proof's header.
        val proving = createClient { install(createClientPlugin("held-proof") { onRequest { request, _ -> request.header(AuthProof.HEADER, proof) } }) }
        val before = escrowReads(s)
        coroutineScope {
            val held = rig.start(this, proving, post, path, op.token, ContentType.Application.Json, bytes)
            // The start has checked the operator's live session. Now that device is removed, and its nonce stays.
            s.db.tx { db -> s.sessions.revokeDevice(db, op.deviceId) }
            val late = held.finish()
            val atStart = c.call(post, path, "{}", op.token)
            assertEquals(401, atStart.status.value, "rig: the start of this route refuses the removed device's token")
            assertEquals(401, late.status.value, "the late escrow read is refused: ${late.bodyAsText().take(300)}")
            assertEquals(atStart.bodyAsText(), late.bodyAsText(), "with the start's own answer, word for word")
            assertFalse(late.bodyAsText().contains("\"sealed\""), "no recovery copy comes back")
        }
        assertEquals(before, escrowReads(s), "no operator_escrow_read row is written")
    }
}
