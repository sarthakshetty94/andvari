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

/**
 * A route that takes a proof reads its body, checks the proof over those bytes, and only then writes. Removing a device
 * ends its sessions but keeps the nonces it was given. So a right proof from a device that is removed while the body is
 * on its way still verifies, and it is the session's check at the write that refuses the request. The answer is the one
 * that the start of a request gives for the removed device's token, 401 invalid_credentials, and nothing is written or
 * audited.
 */
class LateProofBodyAfterDeviceRemovedTest {
    private val put = HttpMethod.Put
    private val requireLink = "/api/v1/account/require-link"

    /** The account's require-link setting as stored, and how many `require_link_set` audit rows it has. */
    private fun stored(s: Services, userId: String): Pair<Int?, Long> = s.db.read { db ->
        Pair(
            db.queryOne("SELECT requireLink FROM users WHERE userId=?", userId) { it.getInt(1) },
            db.count("SELECT COUNT(*) FROM audit WHERE type='require_link_set' AND userId=?", userId),
        )
    }

    /** Claim: a request with a right proof, whose device is removed while its body is on its way, is refused at its write, and nothing is written. */
    @Test
    fun aRequestWithARightProof_whoseDeviceIsRemovedWhileItsBodyIsOnItsWay_isRefusedAtItsWrite() = testApplication {
        val s = TestKit.services()
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "late-proof@example.com")
        val bytes = """{"enabled":true}""".encodeToByteArray()
        // The proof is made as a client makes it: a nonce from row 94 on this session, signed over the exact held bytes.
        ProofKit.adopt(s, me.userId, me.authKey)
        val purpose = AuthProof.reauthPurpose(put.value, requireLink)
        val nonce = ProofKit.nonceOf(c.call(HttpMethod.Post, "/api/v1/account/challenge", "{\"purpose\":${JsonPrimitive(purpose)}}", me.token))
        val proof = AuthProof.sign(TestKit.crypto, ProofKit.keysOf(me.authKey).privateKey, purpose, s.config.canonicalOrigin, me.userId, nonce, bytes)
        // The rig sends no header of its own, so the held request goes through a client that adds the proof's header.
        val proving = createClient { install(createClientPlugin("held-proof") { onRequest { request, _ -> request.header(AuthProof.HEADER, proof) } }) }
        val before = stored(s, me.userId)
        coroutineScope {
            val held = rig.start(this, proving, put, requireLink, me.token, ContentType.Application.Json, bytes)
            // The start of the request has checked the live session. Now this device is removed, and its nonce stays.
            s.db.tx { db -> s.sessions.revokeDevice(db, me.deviceId) }
            val late = held.finish()
            val atStart = c.call(HttpMethod.Get, "/api/v1/usage", token = me.token)
            assertEquals(401, atStart.status.value, "rig: the start of a request refuses the removed device's token")
            assertEquals(401, late.status.value, "the late write is refused after its proof verified: ${late.bodyAsText().take(300)}")
            assertEquals(atStart.bodyAsText(), late.bodyAsText(), "with the start's own answer, word for word")
        }
        assertEquals(before, stored(s, me.userId), "the setting is as it was, and no require_link_set row is written")
    }
}
