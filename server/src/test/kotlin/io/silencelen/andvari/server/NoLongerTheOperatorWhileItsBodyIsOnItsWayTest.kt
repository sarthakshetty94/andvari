package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * An operator route checks its caller again at its write. So if the account is no longer the operator by the
 * time the body arrives, the request gets the start's own answer, 403 not_operator, and nothing is stored,
 * handed out, audited or mailed. In the control, the account stays the operator and the read goes through.
 */
class NoLongerTheOperatorWhileItsBodyIsOnItsWayTest {
    private val post = HttpMethod.Post
    private val put = HttpMethod.Put

    /** A client whose requests carry [who]'s right proof for [method] [path] over [bytes], made as a client makes it: a nonce from row 94 on [who]'s session. */
    private suspend fun ApplicationTestBuilder.proving(s: Services, who: Me, method: HttpMethod, path: String, bytes: ByteArray): HttpClient {
        ProofKit.adopt(s, who.userId, who.authKey)
        val purpose = AuthProof.reauthPurpose(method.value, path)
        val nonce = ProofKit.nonceOf(client.call(post, "/api/v1/account/challenge", "{\"purpose\":${JsonPrimitive(purpose)}}", who.token))
        val proof = AuthProof.sign(TestKit.crypto, ProofKit.keysOf(who.authKey).privateKey, purpose, s.config.canonicalOrigin, who.userId, nonce, bytes)
        return createClient { install(createClientPlugin("held-proof") { onRequest { request, _ -> request.header(AuthProof.HEADER, proof) } }) }
    }

    /** How many reads of a recovery copy are audited, and how many mails about one are queued. */
    private fun handedOut(s: Services): Pair<Long, Long> = s.db.read { db ->
        db.count("SELECT COUNT(*) FROM audit WHERE type='operator_escrow_read'") to db.count("SELECT COUNT(*) FROM mail_outbox WHERE template='operator_escrow_read'")
    }

    /** How many instance cards are stored. */
    private fun cards(s: Services): Long = s.db.read { db -> db.count("SELECT COUNT(*) FROM instance_cards") }

    /** Claim: a read of a recovery copy, by an account that is no longer the operator by the time its body arrives, gets the start's own 403 not_operator; no copy comes back, and nothing is audited or mailed. */
    @Test
    fun aReadOfARecoveryCopy_byAnAccountThatIsNoLongerTheOperatorByTheTimeItsBodyArrives_isRefused_andNothingIsHandedOut() = testApplication {
        val key = TestKit.Identity().curvePub
        val s = TestKit.services(TestKit.config(recoveryKey = key))
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        val c = client
        val op = Flow.finishSetup(c, s)
        val me = Me("copy-read@example.com")
        Flow.register(c, s, me, Flow.enrolAuth(s), "operator", Flow.escrow(me, TestKit.recoveryFp(key)))
        val path = "/api/v1/admin/accounts/${me.userId}/escrow"
        val bytes = "{}".encodeToByteArray()
        val proving = proving(s, op, post, path, bytes)
        val before = handedOut(s)
        coroutineScope {
            val held = rig.start(this, proving, post, path, op.token, ContentType.Application.Json, bytes)
            // The start of the request admitted the operator. Now the account is no longer the operator.
            s.db.tx { db -> s.instance.resetIdentity(db, s.audit) }
            val late = held.finish()
            val atStart = c.call(post, path, "{}", op.token)
            assertEquals("not_operator", atStart.errorCode(), "rig: the start of this route refuses an account that is not the operator")
            assertEquals(403, late.status.value, "the late read is refused: ${late.bodyAsText().take(300)}")
            assertEquals(atStart.bodyAsText(), late.bodyAsText(), "with the start's own answer, word for word")
            assertFalse(late.bodyAsText().contains("\"sealed\""), "no recovery copy comes back")
        }
        assertEquals(before, handedOut(s), "no read is audited, and no mail about one is queued")
    }

    /** Claim: a card 0 from an account that is no longer the operator by the time its body arrives gets the start's own 403 not_operator, and no card is stored. */
    @Test
    fun anInstanceCardFromAnAccountThatIsNoLongerTheOperatorByTheTimeItsBodyArrives_isRefused_andNoCardIsStored() = testApplication {
        val s = TestKit.services()
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        val c = client
        val op = Flow.finishSetup(c, s)
        // Card 0 naming this account, built as InstanceCardTest builds it on an instance with no recovery key.
        val setup = s.db.read { s.instance.setupOn(it)!! }
        val c0 = op.identity.frame(4, TestKit.cardStatement(setup.instanceId, 0, TestKit.ZERO64, s.config.canonicalOrigin, setup.name, s.config.instanceKind, op.userId, op.identity.edPub, "none", 1_800_000_000_000))
        val path = "/api/v1/instance/card"
        val bytes = """{"card":"${Bytes.toB64(c0)}"}""".encodeToByteArray()
        val proving = proving(s, op, put, path, bytes)
        coroutineScope {
            val held = rig.start(this, proving, put, path, op.token, ContentType.Application.Json, bytes)
            // The start of the request admitted the operator. Now the account is no longer the operator, and no card is stored.
            s.db.tx { db -> s.instance.resetIdentity(db, s.audit) }
            assertEquals(0L, cards(s), "rig: no card is stored now")
            val late = held.finish()
            val atStart = c.call(put, path, "{}", op.token)
            assertEquals("not_operator", atStart.errorCode(), "rig: the start of this route refuses an account that is not the operator")
            assertEquals(403, late.status.value, "the late card is refused: ${late.bodyAsText().take(300)}")
            assertEquals(atStart.bodyAsText(), late.bodyAsText(), "with the start's own answer, word for word")
        }
        assertEquals(0L, cards(s), "no card is stored")
    }

    /** Claim (the control): the same read, while the account stays the operator, hands the copy out and is audited, and its mail is queued. */
    @Test
    fun aReadOfARecoveryCopy_whoseBodyIsHeldWhileTheAccountStaysTheOperator_handsTheCopyOut_andQueuesItsMail() = testApplication {
        val key = TestKit.Identity().curvePub
        val s = TestKit.services(TestKit.config(recoveryKey = key))
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        val c = client
        val op = Flow.finishSetup(c, s)
        val me = Me("copy-read-control@example.com")
        Flow.register(c, s, me, Flow.enrolAuth(s), "operator", Flow.escrow(me, TestKit.recoveryFp(key)))
        val path = "/api/v1/admin/accounts/${me.userId}/escrow"
        val bytes = "{}".encodeToByteArray()
        val proving = proving(s, op, post, path, bytes)
        val before = handedOut(s)
        val read = coroutineScope { rig.start(this, proving, post, path, op.token, ContentType.Application.Json, bytes).finish() }
        assertEquals(200, read.status.value, read.bodyAsText().take(300))
        assertEquals(true, read.bodyAsText().contains("\"sealed\""), "the recovery copy comes back")
        assertEquals(before.first + 1, handedOut(s).first, "the read is audited")
        assertEquals(before.second + 1, handedOut(s).second, "its mail is queued, with the template operator_escrow_read")
    }
}
