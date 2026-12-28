package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import java.io.File
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A write-ahead file that comes beside the put-back file after the run's second look and before its connection's first
 * read. `andvari admin restored` reads the schema once more under its lock, and refuses what that file brings into it.
 * The run itself changes nothing. The refusal says that such a file may have been written into the database.
 */
class PutBackSchemaReadAgainTest {
    /** The rows of `meta`, the server's own settings, in the database at [path], read on a connection of its own. */
    private fun settings(path: String): List<String> = DriverManager.getConnection("jdbc:sqlite:$path").use { c ->
        c.queryAll("SELECT key || '=' || COALESCE(value, '') FROM meta ORDER BY key") { it.getString(1) }
    }

    /**
     * Case 1. Claim: where that file holds a trigger, the run is refused before its first write. The refusal names the
     * trigger, and says that it wasn't there when the run first read the database.
     */
    @Test
    fun aWriteAheadFileWithATriggerThatComesAfterTheSecondLook_isRefusedBeforeTheFirstWrite() {
        val s = server()
        nightly(s)
        putBack(s)
        val db = File(s.db.toString())
        val before = settings(db.path)
        assertTrue(before.isNotEmpty(), "precondition: the put-back file has its settings")
        // The write-ahead file is that of a copy of the put-back file, in write-ahead mode and with a trigger made there.
        // The copy's connection stays open while the run goes, so SQLite keeps that file as it is.
        val copy = File.createTempFile("put-back-copy", ".db").also { it.deleteOnExit() }
        db.copyTo(copy, overwrite = true)
        DriverManager.getConnection("jdbc:sqlite:${copy.path}").use { held ->
            held.createStatement().use { st ->
                st.execute("PRAGMA journal_mode=WAL")
                st.execute("PRAGMA wal_autocheckpoint=0")
                st.execute("CREATE TRIGGER own_trigger AFTER UPDATE ON sessions BEGIN SELECT 1; END")
            }
            RestoredStart.afterSecondLook = { File(copy.path + "-wal").copyTo(File(db.path + "-wal")) }
            try {
                val r = restored(s)
                val said = r.err + r.out
                assertNotEquals(0, r.code, "the run must refuse the database; it went on:\n${r.out}\n${r.err}")
                assertTrue("trigger own_trigger" in said, "the refusal names the trigger: $said")
                assertTrue("and it didn't when this run first read it" in said, "the refusal says that the trigger wasn't there at the run's first read: $said")
            } finally {
                RestoredStart.afterSecondLook = null
            }
        }
        assertEquals(before, settings(db.path), "the settings are as they were: the run's first write, its record among them, never came")
    }
}
