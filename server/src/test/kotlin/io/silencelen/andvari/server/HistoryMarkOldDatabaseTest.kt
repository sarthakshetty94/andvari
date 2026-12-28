package io.silencelen.andvari.server

import java.io.File
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Case 6, a database from before the history kept the mark: it has no marks table, so no version has a mark row. The
 * start-up step creates the table and nothing else (the effect the rule at Db.SCHEMA asks BaselineCatchUpTest to hold),
 * every version kept before it says `conflict: true`, the room rule counts them as marked, and a version kept after the
 * start says what its row carried: `true` or `false`.
 */
class HistoryMarkOldDatabaseTest {
    /**
     * Claim: a database without the marks table starts, gains the table, says `conflict: true` for every version it kept,
     * and keeps them all when an edit on a full account makes room, as it keeps every marked version.
     */
    @Test
    fun aDatabaseFromBeforeTheMark_startsAndWorks_andEveryVersionKeptBeforeSaysTrue() {
        val clock = MutableClock(QuotaVersionsWorld.START)
        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        val x = uuid()
        var op: Me? = null
        var me: Me? = null
        var revs = emptyList<Long>()
        quotaVersionsRun(dir, clock, null) {
            op = this.op
            val m = member("a@example.com")
            me = m
            val first = save(m, m.personalVaultId, x, 0, text('a', 100))
            val second = save(m, m.personalVaultId, x, first, text('b', 100))
            val third = save(m, m.personalVaultId, x, second, text('c', 100))
            revs = listOf(first, second, third)
        }
        // The database as a build from before the mark left it: no marks table, so no version has a mark row.
        DriverManager.getConnection("jdbc:sqlite:$path").use { raw ->
            raw.createStatement().use { st -> st.executeUpdate("DROP TABLE IF EXISTS item_version_marks") }
        }
        val (r1, r2, r3) = revs
        quotaVersionsRun(dir, clock, op) {
            val m = me!!
            adopt(m)
            assertEquals(listOf("created table item_version_marks"), s.db.addedAtStart, "the start adds the table and nothing else")
            assertEquals(listOf(r2 to true, r1 to true), versionMarks(m, x), "every version kept before the table says it carried the mark")
            setAccountBytes(m, 1)
            save(m, m.personalVaultId, x, r3, text('d', 100))
            assertEquals(
                listOf(r3 to false, r2 to true, r1 to true),
                versionMarks(m, x),
                "the room rule keeps r2 and r1, which count as marked; r3 says what its row carried",
            )
        }
    }
}
