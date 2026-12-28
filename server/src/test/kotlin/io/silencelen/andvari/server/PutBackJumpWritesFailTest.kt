package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.connect
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `andvari admin restored` whose jump fails at one of its three writes: the jump's row in `changes`, the record in `meta`,
 * or the jump's number in `meta` over the number an earlier run left there. Each write is made to fail by a trigger on
 * the put-back database's table. The restore's hook for tests ([RestoredStart.beforeWrites]) makes it in the temporary
 * schema of the run's own connection, never in the file: a file that holds a trigger is refused before that
 * (PutBackSchemaRefusedTest). The command fails and says so, every table is as it was, the earlier number included, and
 * it prints nothing, a line with the host's clock included.
 */
class PutBackJumpWritesFailTest {
    /** The number an earlier run's jump left in `meta`. */
    private val earlier = 7 * RestoredStart.JUMP_STEP

    /** The words before the time on the line a run prints with the host's clock. */
    private val clockHead = "  this host's clock at this run: "

    /** Every row of every table of the database [db], table by table, as text: what "nothing changed in any table" compares. */
    private fun everything(db: File): Map<String, List<String>> = connect(db).use { c ->
        c.queryAll("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name") { it.getString(1) }.associateWith { table ->
            c.createStatement().use { st ->
                st.executeQuery("SELECT * FROM \"$table\"").use { rs ->
                    val columns = rs.metaData.columnCount
                    val rows = ArrayList<String>()
                    while (rs.next()) rows += (1..columns).joinToString("|") { rs.getString(it) ?: "NULL" }
                    rows.sorted()
                }
            }
        }
    }

    /** The jump's number in `meta` of the database [db]: null where there is none. */
    private fun lastJumpRow(db: File): Long? = connect(db).use { c ->
        c.queryOne("SELECT value FROM meta WHERE key=?", RestoredStart.LAST_JUMP_KEY) { it.getString(1) }?.toLong()
    }

    /**
     * A new server where someone signed in before its nightly snapshot, so that the snapshot holds a live session for the
     * run to end; that snapshot put back, with the number an earlier run left in `meta`; then the command, with the hook
     * making [trigger] on the run's own connection; then the claims.
     */
    private fun failsAt(label: String, trigger: String) {
        val s = server()
        val svc = PutBackWorld.services(s)
        try {
            TestKit.session(svc, TestKit.seedAccount(svc, "saver@example.com"))
        } finally {
            svc.close()
        }
        nightly(s)
        putBack(s)
        connect(s.db).use { c ->
            c.createStatement().use { it.executeUpdate("INSERT INTO meta(key,value) VALUES('${RestoredStart.LAST_JUMP_KEY}','$earlier')") }
        }
        assertEquals(earlier, lastJumpRow(s.db), "$label: the earlier run's number is in place")
        assertTrue(connect(s.db).use { it.count("SELECT COUNT(*) FROM sessions WHERE revokedAt IS NULL") } > 0, "$label: live sessions to end")
        val before = everything(s.db)
        val r = try {
            RestoredStart.beforeWrites = { c -> c.createStatement().use { it.execute(trigger) } }
            restored(s)
        } finally {
            RestoredStart.beforeWrites = null
        }
        assertEquals(1, r.code, "$label: ${r.out} ${r.err}")
        assertTrue("test: " in r.err && r.err.trim().endsWith("nothing was changed"), "$label: ${r.err}")
        assertEquals(before, everything(s.db), "$label: nothing changed in any table")
        assertEquals(earlier, lastJumpRow(s.db), "$label: the earlier run's number is as it was")
        assertEquals("", r.out, "$label: nothing printed")
        assertFalse(clockHead.trim() in r.err, "$label: no clock line on stderr either: ${r.err}")
    }

    @Test
    fun theJumpsRowFailing_leavesEveryTableAsItWas() = failsAt(
        "counterRow",
        "CREATE TEMP TRIGGER t BEFORE INSERT ON main.changes WHEN NEW.kind='counter' BEGIN SELECT RAISE(ABORT,'test: counter row'); END",
    )

    @Test
    fun theRecordFailing_leavesEveryTableAsItWas() = failsAt(
        "record",
        "CREATE TEMP TRIGGER t BEFORE INSERT ON main.meta WHEN NEW.key='${RestoredStart.RECORD_KEY}' " +
            "BEGIN SELECT RAISE(ABORT,'test: record'); END",
    )

    @Test
    fun theJumpsNumberFailing_leavesEveryTableAsItWas() = failsAt(
        "lastJump",
        "CREATE TEMP TRIGGER t BEFORE UPDATE ON main.meta WHEN NEW.key='${RestoredStart.LAST_JUMP_KEY}' " +
            "BEGIN SELECT RAISE(ABORT,'test: last jump'); END",
    )
}
