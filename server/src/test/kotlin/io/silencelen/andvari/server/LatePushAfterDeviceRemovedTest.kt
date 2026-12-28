package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.coroutineScope
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The session is checked when a request begins, and the body may arrive long after that. A push
 * checks its session again at its write. So the push of a device that is removed while the body
 * is on its way isn't applied: it gets the answer that the start of a request gives for the
 * removed device's token, 401 invalid_credentials, and nothing of it is stored or journaled.
 *
 * In the control, the body is held in the same way while the session stays live, and the push is stored. So the rig
 * itself lets a push through.
 */
class LatePushAfterDeviceRemovedTest {
    private val post = HttpMethod.Post

    private fun pushBody(vaultId: String, itemId: String, mutationId: String) =
        """{"mutations":[{"mutationId":"$mutationId","op":"put","itemId":"$itemId","vaultId":"$vaultId","baseItemRev":0,"item":{"formatVersion":2,"attachmentIds":[],"blob":"QUJD"}}]}"""

    /** How many items rows hold [itemId], and how many journal rows hold [mutationId]. */
    private fun stored(s: Services, itemId: String, mutationId: String): Pair<Long, Long> = s.db.read { db ->
        db.count("SELECT COUNT(*) FROM items WHERE itemId=?", itemId) to db.count("SELECT COUNT(*) FROM mutations WHERE mutationId=?", mutationId)
    }

    /** Claim: a push whose device is removed while its body is on its way is refused at its write, as at the start of a request, and nothing of it is applied. */
    @Test
    fun aPushWhoseDeviceIsRemovedWhileItsBodyIsOnItsWay_isRefusedAtItsWrite_andNothingOfItIsApplied() = testApplication {
        val s = TestKit.services()
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "late-push@example.com")
        val itemId = uuid()
        val mutationId = uuid()
        val body = pushBody(me.personalVaultId, itemId, mutationId)
        coroutineScope {
            val held = rig.start(this, c, post, "/api/v1/sync/push", me.token, ContentType.Application.Json, body.encodeToByteArray())
            // The start of the request has checked the live session. Now this device is removed, as the person's own
            // removal and the operator's both remove it.
            s.db.tx { db -> s.sessions.revokeDevice(db, me.deviceId) }
            val late = held.finish()
            val atStart = c.call(post, "/api/v1/sync/push", body, me.token)
            assertEquals(401, atStart.status.value, "rig: the start of a request refuses the removed device's token")
            assertEquals(401, late.status.value, "the late push is refused: ${late.bodyAsText().take(300)}")
            assertEquals(atStart.bodyAsText(), late.bodyAsText(), "with the start's own answer, word for word")
        }
        assertEquals(0L to 0L, stored(s, itemId, mutationId), "nothing of the late push is stored or journaled")
    }

    /** Claim (the rig's control): a push whose body is held in the same way on a live session is applied. */
    @Test
    fun aPushWhoseBodyIsHeldWhileItsSessionStaysLive_isApplied() = testApplication {
        val s = TestKit.services()
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "held-push@example.com")
        val itemId = uuid()
        val mutationId = uuid()
        val bytes = pushBody(me.personalVaultId, itemId, mutationId).encodeToByteArray()
        val r = coroutineScope { rig.start(this, c, post, "/api/v1/sync/push", me.token, ContentType.Application.Json, bytes).finish() }
        assertEquals(200, r.status.value, r.bodyAsText().take(300))
        assertEquals(1L to 1L, stored(s, itemId, mutationId), "the held push is stored and journaled")
    }
}
