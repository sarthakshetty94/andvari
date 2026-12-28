package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.coroutineScope
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A push checks its caller again at its write. So a push whose device signs out, or whose
 * account is disabled, while its body is on its way gets the answer that the start of a request
 * then gives for its token, 401 invalid_credentials, and nothing of it is stored or journaled.
 * The sign-out here ends the push's session. The disable here changes only the account's status.
 */
class SessionEndsWhileItsBodyIsOnItsWayTest {
    private val post = HttpMethod.Post

    private fun pushBody(vaultId: String, itemId: String, mutationId: String) =
        """{"mutations":[{"mutationId":"$mutationId","op":"put","itemId":"$itemId","vaultId":"$vaultId","baseItemRev":0,"item":{"formatVersion":2,"attachmentIds":[],"blob":"QUJD"}}]}"""

    /** How many items rows hold [itemId], and how many journal rows hold [mutationId]. */
    private fun stored(s: Services, itemId: String, mutationId: String): Pair<Long, Long> = s.db.read { db ->
        db.count("SELECT COUNT(*) FROM items WHERE itemId=?", itemId) to db.count("SELECT COUNT(*) FROM mutations WHERE mutationId=?", mutationId)
    }

    /** Starts a push for [me], runs [end] while the body waits, sends the body, and checks the answer against the start's own. */
    private suspend fun lateAfter(s: Services, c: HttpClient, me: Me, rig: HeldBodyRig, end: suspend () -> Unit) {
        val itemId = uuid()
        val mutationId = uuid()
        val bytes = pushBody(me.personalVaultId, itemId, mutationId).encodeToByteArray()
        coroutineScope {
            val held = rig.start(this, c, post, "/api/v1/sync/push", me.token, ContentType.Application.Json, bytes)
            end()
            val late = held.finish()
            val atStart = c.call(HttpMethod.Get, "/api/v1/usage", token = me.token)
            assertEquals(401, atStart.status.value, "rig: the start of a request now refuses this token")
            assertEquals(401, late.status.value, "the late push is refused: ${late.bodyAsText().take(300)}")
            assertEquals(atStart.bodyAsText(), late.bodyAsText(), "with the start's own answer, word for word")
        }
        assertEquals(0L to 0L, stored(s, itemId, mutationId), "nothing of the late push is stored or journaled")
    }

    /** Claim: a push whose device signs out while its body is on its way is refused at its write, as at the start of a request, and nothing of it is applied. */
    @Test
    fun aPushWhoseDeviceSignsOutWhileItsBodyIsOnItsWay_isRefusedAtItsWrite() = testApplication {
        val s = TestKit.services()
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "signed-out-push@example.com")
        lateAfter(s, c, me, rig) {
            // This device signs out.
            assertEquals(200, c.call(post, "/api/v1/auth/logout", token = me.token).status.value, "rig: the sign-out is taken")
        }
    }

    /**
     * Claim: a push whose account is disabled while its body is on its way is refused at its write, as at the start of a request, and nothing of it is applied.
     *
     * The bed changes only the account's status and leaves its sessions as they are, so it is
     * the status that refuses the push. The server's own disable ([Accounts.disable]) also ends
     * every session of the account. A push whose session has ended is the sign-out's case.
     */
    @Test
    fun aPushWhoseAccountIsDisabledWhileItsBodyIsOnItsWay_isRefusedAtItsWrite() = testApplication {
        val s = TestKit.services()
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "disabled-push@example.com")
        lateAfter(s, c, me, rig) {
            // The account is disabled: only its status changes.
            s.db.tx { db -> db.exec("UPDATE users SET status='disabled', disabledAt=? WHERE userId=?", s.clock.now(), me.userId) }
            assertEquals(1L, s.db.read { db -> db.count("SELECT COUNT(*) FROM sessions WHERE accessHash=? AND revokedAt IS NULL", ServerCrypto.hashToken(me.token)) }, "rig: the push's session is not ended")
        }
    }
}
