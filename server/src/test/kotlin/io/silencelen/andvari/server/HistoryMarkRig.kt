package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

// The rig of the history-mark cases (HistoryMarkTest, HistoryMarkOldDatabaseTest, VersionMarksRollBackTest), on
// QuotaVersionsWorld. Every claim is read through the real routes; the stored rows are read only to hold the rig's own
// setup and what the clean-up roads leave.

/** The body of `GET /items/{itemId}/versions` as the server sent it. */
suspend fun QuotaVersionsWorld.versionsBody(me: Me, itemId: String): String {
    val r = c.call(HttpMethod.Get, "/api/v1/items/$itemId/versions", token = me.token)
    assertEquals(200, r.status.value, r.bodyAsText().take(300))
    return r.bodyAsText()
}

/**
 * [itemId]'s history as `GET /items/{itemId}/versions` says it, newest first: each rev with its `conflict` field as sent,
 * null where the field is missing (as from a server that keeps no marks). A field sent as anything but `true` or `false`
 * fails here.
 */
suspend fun QuotaVersionsWorld.versionMarks(me: Me, itemId: String): List<Pair<Long, Boolean?>> =
    WireJson.json.parseToJsonElement(versionsBody(me, itemId)).jsonObject["versions"]!!.jsonArray.map { v ->
        val o = v.jsonObject
        val rev = o["rev"]!!.jsonPrimitive.long
        rev to o["conflict"]?.let { sent ->
            val p = sent.jsonPrimitive
            assertFalse(p.isString, "r$rev sends conflict as $sent")
            assertNotNull(p.booleanOrNull, "r$rev sends conflict as $sent")
        }
    }

/** Whether the history route says the version of [itemId] at [rev] carried the mark (`conflict: true`). */
suspend fun QuotaVersionsWorld.saysMarked(me: Me, itemId: String, rev: Long): Boolean =
    versionMarks(me, itemId).single { it.first == rev }.second == true

/**
 * An item in [vaultId] whose stored row carries the mark: a save at r1, a save over it at r2, then a put from r1, which
 * conflicts and is stored marked at r3. Its kept versions are r1 and r2, neither marked. Each blob is [n] characters long.
 * The revs (r1, r2, r3).
 */
suspend fun QuotaVersionsWorld.markedStoredRow(me: Me, vaultId: String, itemId: String, n: Long = 1000): Triple<Long, Long, Long> {
    val r1 = save(me, vaultId, itemId, 0, text('a', n))
    val r2 = save(me, vaultId, itemId, r1, text('b', n))
    val third = put(me, vaultId, itemId, r1, text('c', n))
    assertEquals(MutationStatus.CONFLICT, third.status, "the put from r1 conflicts: ${third.reason}")
    assertEquals(true, storedRow(itemId)!!.conflict, "the stored row r3 carries the mark")
    return Triple(r1, r2, third.newItemRev!!)
}

/**
 * An item in [vaultId] with a marked kept version: [markedStoredRow], then a save from r3, which keeps r3 as a version and
 * stores r4 unmarked. The rev of the marked version, r3.
 */
suspend fun QuotaVersionsWorld.markedKeptVersion(me: Me, vaultId: String, itemId: String, n: Long = 1000): Long {
    val (_, _, r3) = markedStoredRow(me, vaultId, itemId, n)
    save(me, vaultId, itemId, r3, text('d', n))
    assertEquals(false, storedRow(itemId)!!.conflict, "the save from r3 stores its row unmarked")
    return r3
}

/** How many rows of the marks table name [itemId]. */
fun QuotaVersionsWorld.markRowsOf(itemId: String): Long =
    s.db.read { db -> db.count("SELECT COUNT(*) FROM item_version_marks WHERE itemId=?", itemId) }
