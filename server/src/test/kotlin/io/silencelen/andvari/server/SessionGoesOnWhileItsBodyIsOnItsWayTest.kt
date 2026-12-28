package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.coroutineScope
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Two controls. A push checks its caller again at its write, with every check of the start of a request but the access
 * token's expiry. A refresh ends no session, and neither does the end of an access token's time, so a push whose
 * session is refreshed, or whose access token expires, while its body is on its way is still applied.
 */
class SessionGoesOnWhileItsBodyIsOnItsWayTest {
    private val post = HttpMethod.Post

    private fun pushBody(vaultId: String, itemId: String, mutationId: String) =
        """{"mutations":[{"mutationId":"$mutationId","op":"put","itemId":"$itemId","vaultId":"$vaultId","baseItemRev":0,"item":{"formatVersion":2,"attachmentIds":[],"blob":"QUJD"}}]}"""

    /** How many items rows hold [itemId], and how many journal rows hold [mutationId]. */
    private fun stored(s: Services, itemId: String, mutationId: String): Pair<Long, Long> = s.db.read { db ->
        db.count("SELECT COUNT(*) FROM items WHERE itemId=?", itemId) to db.count("SELECT COUNT(*) FROM mutations WHERE mutationId=?", mutationId)
    }

    /** Claim (a control): a push whose session is refreshed while its body is on its way is applied. */
    @Test
    fun aPushWhoseSessionIsRefreshedWhileItsBodyIsOnItsWay_isApplied() = testApplication {
        val s = TestKit.services()
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "refreshed-push@example.com")
        val itemId = uuid()
        val mutationId = uuid()
        val bytes = pushBody(me.personalVaultId, itemId, mutationId).encodeToByteArray()
        val r = coroutineScope {
            val held = rig.start(this, c, post, "/api/v1/sync/push", me.token, ContentType.Application.Json, bytes)
            // The session is refreshed while the body waits.
            val refreshed = c.call(post, "/api/v1/auth/refresh", """{"refreshToken":"${me.session!!.refreshToken}"}""")
            assertEquals(200, refreshed.status.value, "rig: the refresh is taken: ${refreshed.bodyAsText().take(300)}")
            held.finish()
        }
        assertEquals(200, r.status.value, r.bodyAsText().take(300))
        assertEquals(1L to 1L, stored(s, itemId, mutationId), "the push is stored and journaled")
    }

    /** Claim (a control): a push whose access token expires while its body is on its way is applied. */
    @Test
    fun aPushWhoseAccessTokenExpiresWhileItsBodyIsOnItsWay_isApplied() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "expired-push@example.com")
        val itemId = uuid()
        val mutationId = uuid()
        val bytes = pushBody(me.personalVaultId, itemId, mutationId).encodeToByteArray()
        val r = coroutineScope {
            val held = rig.start(this, c, post, "/api/v1/sync/push", me.token, ContentType.Application.Json, bytes)
            // The access token's time runs out while the body waits.
            clock.advance(s.sessions.accessTtlMs + 1_000)
            assertEquals(401, c.call(HttpMethod.Get, "/api/v1/usage", token = me.token).status.value, "rig: a request that begins now with the expired token is refused")
            held.finish()
        }
        assertEquals(200, r.status.value, r.bodyAsText().take(300))
        assertEquals(1L to 1L, stored(s, itemId, mutationId), "the push is stored and journaled")
    }
}
