package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.WireJson
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The marks of deletes of items the server has no row for are kept in a table of their own, `item_unheld_deletes`, with an
 * index of their own, never in a new column of a table the build before knows, so that the build before starts on a
 * database this build has run on: a roll-back of the server stays possible (spec 02 section 5.1).
 *
 * **The build before** is the server as it stood just before the table. Its schema is `Db.SCHEMA` without the table and
 * its index (the first test holds the derived schema to that). Its start-up step is `BaselineCatchUp.differences` against
 * that schema, the same code this build runs, which did not change with the table (`RollBackCheckSourceTest`): it takes a
 * database as it is exactly when that list is empty, and does not look at tables it does not name. What it writes is done
 * here in SQL: the rev and the row of an item it stores as a create, as its put writes them, without its quota check.
 * None of it touches the new table. So each mark stays while the build before runs, until this build's janitor ages it out
 * (30 days after its delete, on the janitor's clock): beside an item the build before stored, as here, in a vault it purged,
 * or naming an account it deleted.
 */
class ItemUnheldDeletesRollBackTest {
    private val buildBefore: List<String> = Db.SCHEMA.filterNot { "item_unheld_deletes" in it }

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path")

    /** The marks, as (vault, item). */
    private fun marks(c: Connection): Set<Pair<String, String>> =
        c.queryAll("SELECT vaultId, itemId FROM item_unheld_deletes") { it.getString(1) to it.getString(2) }.toSet()

    /** A put of the item from `base`, in a push that says the client keeps a refused put; it must be answered 200. The single result. */
    private suspend fun QuotaVersionsWorld.putKeepingRefused(me: Me, vaultId: String, itemId: String, base: Long): MutationResult {
        val body = "{\"mutations\":" + Char(0x5B) + putJson(vaultId, itemId, base, text('k', 10)) + Char(0x5D) + ",\"keepsRefusedPuts\":true}"
        val r = c.call(HttpMethod.Post, "/api/v1/sync/push", body, me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.decodeFromString(PushResponse.serializer(), r.bodyAsText()).results.single()
    }

    /** Claim: the build before is this schema without the table and its index, and nothing else. */
    @Test
    fun theBuildBefore_isThisSchemaWithoutTheTableAndItsIndex() {
        val dropped = Db.SCHEMA.filter { it !in buildBefore }.map { it.trimStart().substringBefore('(').trim() }
        assertEquals(listOf("CREATE TABLE item_unheld_deletes", "CREATE INDEX idx_item_unheld_deletes_vault_user ON item_unheld_deletes"), dropped)
    }

    /**
     * Claim: a database this build ran on, with the marks of two deletes from revision 0, is taken by the build before as
     * it is. That build then stores one of the two items as a create, and its mark stays. When this build starts again,
     * its start adds nothing; the other item's mark still refuses a late put from a client that keeps a refused put; the
     * item the build before stored takes a put from its revision from such a client, though its mark stands; and the build
     * before still takes the database as it is.
     */
    @Test
    fun aDatabaseThisBuildRanOn_isTakenByTheBuildBefore_andItsMarksStillHoldWhenThisBuildReturns() {
        val clock = MutableClock(QuotaVersionsWorld.START)
        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        var op: Me? = null
        var me: Me? = null
        var x = ""
        var y = ""
        var yRev = 0L
        quotaVersionsRun(dir, clock, null) {
            op = this.op
            val a = member("a@example.com")
            me = a
            x = uuid()
            y = uuid()
            val results = push(a, deleteJson(a.personalVaultId, x, 0), deleteJson(a.personalVaultId, y, 0))
            assertEquals(listOf(MutationStatus.APPLIED, MutationStatus.APPLIED), results.map { it.status }, "both deletes from revision 0 are applied")
        }

        val pv = me!!.personalVaultId
        raw(path).use { c ->
            assertEquals(setOf(pv to x, pv to y), marks(c), "this build kept a mark of each delete")
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before takes a database this build ran on")
            // As the build before stores a create of y: the item's rev, then its row. It does not know the marks.
            val now = clock.now()
            yRev = nextRev(c, "item", y, pv, now)
            c.exec(
                "INSERT INTO items(itemId,vaultId,rev,createdAt,updatedAt,deleted,conflict,formatVersion,attachmentIds,blob,blobSize) VALUES(?,?,?,?,?,0,0,?,?,?,?)",
                y, pv, yRev, now, now, 2, encodeIds(emptyList()), "QUJD", 4L,
            )
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before still takes the database after its writes")
        }

        quotaVersionsRun(dir, clock, op) {
            val a = me!!
            adopt(a)
            assertEquals(emptyList(), s.db.addedAtStart, "this build's start adds nothing")
            val late = putKeepingRefused(a, pv, x, 0)
            assertEquals(MutationStatus.REJECTED to "item_deleted_first", late.status to late.reason, "x's mark still refuses the late put")
            assertEquals(MutationStatus.APPLIED, putKeepingRefused(a, pv, y, yRev).status, "y, which the build before stored, takes a put from its revision")
        }

        raw(path).use { c ->
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before takes the database again")
        }
    }
}
