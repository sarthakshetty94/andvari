package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.coroutineScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Three more routes that write from their body: a usage blob, the restore of an item, and the upload of a file.
 * The device is removed while the body is on its way. The route checks the session again at its write, so it gives the
 * answer that the start of a request gives for the removed device's token, 401 invalid_credentials, and nothing is
 * written.
 */
class LateBodyOtherRoutesTest {
    private val post = HttpMethod.Post
    private val put = HttpMethod.Put

    /** A test on a set-up instance with the member [email] signed in on one device, and the rig in front of every body. */
    private fun withMember(email: String, body: suspend (Services, HttpClient, Me, HeldBodyRig) -> Unit) = testApplication {
        val s = TestKit.services()
        val rig = HeldBodyRig()
        application { rig.install(this); andvariModule(s) }
        Flow.finishSetup(client, s)
        body(s, client, Flow.member(client, s, email), rig)
    }

    /** Starts the request, removes [me]'s device while the body waits, sends the body, and checks the answer against the start's own. */
    private suspend fun lateAfterRemoval(s: Services, c: HttpClient, me: Me, rig: HeldBodyRig, method: HttpMethod, path: String, type: ContentType, bytes: ByteArray) {
        coroutineScope {
            val held = rig.start(this, c, method, path, me.token, type, bytes)
            s.db.tx { db -> s.sessions.revokeDevice(db, me.deviceId) }
            val late = held.finish()
            val atStart = c.call(HttpMethod.Get, "/api/v1/usage", token = me.token)
            assertEquals(401, atStart.status.value, "rig: the start of a request refuses the removed device's token")
            assertEquals(401, late.status.value, "the late write is refused: ${late.bodyAsText().take(300)}")
            assertEquals(atStart.bodyAsText(), late.bodyAsText(), "with the start's own answer, word for word")
        }
    }

    private fun sealedUsage(s: Services, me: Me): String? =
        s.db.read { db -> db.queryOne("SELECT sealedUsage FROM usage_ledger WHERE userId=?", me.userId) { it.getString(1) } }

    /** Claim: a usage blob whose device is removed while its body is on its way is refused at its write, and nothing of it is stored. */
    @Test
    fun aUsageBlobWhoseDeviceIsRemovedWhileItsBodyIsOnItsWay_isRefusedAtItsWrite() = withMember("late-usage@example.com") { s, c, me, rig ->
        val before = sealedUsage(s, me)
        lateAfterRemoval(s, c, me, rig, put, "/api/v1/usage", ContentType.Application.Json, """{"sealedUsage":"QkJCQg"}""".encodeToByteArray())
        assertEquals(before, sealedUsage(s, me), "the usage blob is as it was")
    }

    /** Claim: a restore whose device is removed while its body is on its way is refused at its write, and the item stays deleted. */
    @Test
    fun anItemRestoreWhoseDeviceIsRemovedWhileItsBodyIsOnItsWay_isRefusedAtItsWrite() = withMember("late-restore@example.com") { s, c, me, rig ->
        val pv = me.personalVaultId
        val id = uuid()
        val created = c.putItem(me, pv, itemId = id)
        c.deleteItem(me, pv, id, created.newItemRev!!)
        lateAfterRemoval(s, c, me, rig, post, "/api/v1/items/$id/restore", ContentType.Application.Json, """{"formatVersion":2,"attachmentIds":[],"blob":"QUJD"}""".encodeToByteArray())
        assertEquals(1, s.db.read { db -> db.queryOne("SELECT deleted FROM items WHERE itemId=?", id) { it.getInt(1) } }, "the item stays deleted")
    }

    /** Claim: an upload whose device is removed while its file is on its way is refused at its write, and neither its row nor its file is kept. */
    @Test
    fun anUploadWhoseDeviceIsRemovedWhileItsFileIsOnItsWay_isRefusedAtItsWrite() = withMember("late-upload@example.com") { s, c, me, rig ->
        val aid = uuid()
        lateAfterRemoval(s, c, me, rig, post, "/api/v1/attachments/$aid?vaultId=${me.personalVaultId}&itemId=${uuid()}", ContentType.Application.OctetStream, attachmentBytes())
        assertEquals(0L, s.db.read { db -> db.count("SELECT COUNT(*) FROM attachments WHERE attachmentId=?", aid) }, "no attachment row")
        assertFalse(s.attachments.file(aid).exists(), "and no file kept")
    }
}
