package io.silencelen.andvari.server

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The conflict marks of kept versions are kept in a table of their own, `item_version_marks`, never in a new column of a
 * table the build before knows, so that the build before starts on a database this build has run on: a roll-back of the
 * server stays possible (spec 02 section 5.1).
 *
 * **The build before** is the server as it stood just before the table. Its schema is `Db.SCHEMA` without the table (the
 * first test holds the derived schema to that). Its start-up step is [BaselineCatchUp.differences] against that schema,
 * the same code this build runs, which did not change with the table ([RollBackCheckSourceTest]): it takes a database as
 * it is exactly when that list is empty, and does not look at tables it does not name. What it writes for kept versions
 * and items is done here in SQL, but for the clean-up of file lists after an eviction. None of it touches the new table.
 */
class VersionMarksRollBackTest {
    private val buildBefore: List<String> = Db.SCHEMA.filterNot { "item_version_marks" in it }

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path")

    /** The versions that have a mark row, as (item, rev). */
    private fun marked(c: Connection): Set<Pair<String, Long>> =
        c.queryAll("SELECT itemId, rev FROM item_version_marks") { it.getString(1) to it.getLong(2) }.toSet()

    /** The kept versions, as (item, rev). */
    private fun kept(c: Connection): Set<Pair<String, Long>> =
        c.queryAll("SELECT itemId, rev FROM item_versions") { it.getString(1) to it.getLong(2) }.toSet()

    /** Claim: the build before is this schema without the table, and nothing else. */
    @Test
    fun theBuildBefore_isThisSchemaWithoutTheTable() {
        val dropped = Db.SCHEMA.filter { it !in buildBefore }.map { it.trimStart().substringBefore('(').trim() }
        assertEquals(listOf("CREATE TABLE item_version_marks"), dropped)
    }

    /**
     * Claim: a database this build ran on, with a marked kept version, a trashed item with marked versions and an item edited
     * twice, is taken by the build before as it is. That build then keeps a version, evicts one and cleans up the trashed
     * item with its versions, none of which writes or removes a mark. When this build starts again, its start adds
     * nothing, no mark outlives its version, the version the build before kept has no mark and says `conflict: true`, the
     * marks this build kept still stand (`true` or `false`), and the build before still takes the database as it is.
     */
    @Test
    fun aDatabaseThisBuildRanOn_isTakenByTheBuildBefore_andWhatThatBuildKeepsCountsAsMarkedWhenThisBuildReturns() {
        val clock = MutableClock(QuotaVersionsWorld.START)
        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        var op: Me? = null
        var me: Me? = null
        var x = ""
        var y = ""
        var w = ""
        var xRevs = emptyList<Long>()
        var wKept = 0L
        quotaVersionsRun(dir, clock, null) {
            op = this.op
            val a = member("a@example.com")
            me = a
            val pv = a.personalVaultId
            x = uuid()
            y = uuid()
            w = uuid()
            val (first, second, third) = markedStoredRow(a, pv, x)
            val fourth = save(a, pv, x, third, text('d', 1000))
            xRevs = listOf(first, second, third, fourth)
            markedKeptVersion(a, pv, y)
            delete(a, pv, y, storedRow(y)!!.rev)
            val w1 = save(a, pv, w, 0, text('W', 80))
            wKept = save(a, pv, w, w1, text('W', 90))
            save(a, pv, w, wKept, text('V', 70))
        }

        raw(path).use { c ->
            assertEquals(kept(c), marked(c), "this build kept a mark for every kept version")
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before takes a database this build ran on")
            val now = clock.now()
            // As the build before writes: x's content kept as a version, with its file list and length and no mark, then x's
            // new content,
            val item = Items.byId(c, x)!!
            c.exec("INSERT OR REPLACE INTO item_versions(itemId,rev,blob,formatVersion,archivedAt) VALUES(?,?,?,?,?)", item.itemId, item.rev, item.blob, item.formatVersion, now)
            c.exec("INSERT OR REPLACE INTO item_version_files(itemId,rev,attachmentIds) VALUES(?,?,?)", item.itemId, item.rev, "[]")
            c.exec("INSERT OR REPLACE INTO item_version_sizes(itemId,rev,vaultId,size) VALUES(?,?,?,?)", item.itemId, item.rev, item.vaultId, item.blob!!.length.toLong())
            val rev = nextRev(c, "item", item.itemId, item.vaultId, now)
            c.exec("UPDATE items SET rev=?, updatedAt=?, conflict=0, blob=?, blobSize=? WHERE itemId=?", rev, now, "E".repeat(1000), 1000L, item.itemId)
            // the eviction of w's oldest version,
            c.exec("DELETE FROM item_versions WHERE itemId=? AND rev=(SELECT MIN(rev) FROM item_versions WHERE itemId=?)", w, w)
            c.exec("DELETE FROM item_version_sizes WHERE itemId=? AND rev NOT IN (SELECT rev FROM item_versions WHERE itemId=?)", w, w)
            // and its clean-up of the trashed y with its versions.
            c.exec("DELETE FROM item_versions WHERE itemId=?", y)
            c.exec("DELETE FROM item_version_files WHERE itemId=?", y)
            c.exec("DELETE FROM item_version_sizes WHERE itemId=?", y)
            c.exec("DELETE FROM items WHERE itemId=?", y)
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before still takes the database after its writes")
        }

        val (x1, x2, x3, x4) = xRevs
        quotaVersionsRun(dir, clock, op) {
            val a = me!!
            adopt(a)
            assertEquals(emptyList(), s.db.addedAtStart, "this build's start adds nothing")
            s.db.read { db -> assertEquals(emptySet<Pair<String, Long>>(), marked(db) - kept(db), "no mark outlives its version") }
            assertEquals(
                listOf(x4 to true, x3 to true, x2 to false, x1 to false),
                versionMarks(a, x),
                "x4, which the build before kept, has no mark and counts as marked; the marks this build kept stand",
            )
            assertEquals(listOf(wKept to false), versionMarks(a, w), "w keeps the version the build before left, with its mark")
        }

        raw(path).use { c ->
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before takes the database again")
        }
    }
}
