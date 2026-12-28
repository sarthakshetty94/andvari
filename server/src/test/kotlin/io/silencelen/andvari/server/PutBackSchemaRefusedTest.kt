package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.connect
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import io.silencelen.andvari.server.PutBackWorld.state
import java.io.File
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * `andvari admin restored` reads the schema of a put-back snapshot before anything else in the file, by the rules that
 * spec 05 R47 lists at its fourth guard. Each case changes a nightly snapshot that is put back, and runs the command.
 *
 * The command refuses the snapshot, names what it found and leaves the data folder and the settings file byte for byte
 * as they were, where the snapshot holds:
 * - a trigger (case 1), a view (case 2) or a full-text table (case 3);
 * - an index of its own that is unique (cases 4 and 17), partial (case 20), on an expression (case 21) or plain with a name in brackets in its text (case 33);
 * - a table of the baseline with WITHOUT ROWID after its columns (cases 5, 11 and 18), a name in capitals (case 11), a
 *   comment in its text (cases 15 and 18), a name in brackets or backquotes (cases 16 and 29) or a rule added (case 28);
 * - an index of the baseline with more in its WHERE (cases 6 and 8), made unique (case 7) or with a comment in its text
 *   (case 32), or a table with the name of one (case 12);
 * - a table of its own that refers to users (cases 10 and 34) or has a parameter in its text (case 31);
 * - session_chains with UNIQUE added, where sessions keeps an earlier development build's chain column (case 13);
 * - a table of an earlier release that refers to users where its release did not (case 14), or escrow_legacy beside this
 *   baseline's marker (case 24) or made otherwise than its releases made it (case 25);
 * - SQLite's own table of ANALYZE made otherwise than SQLite makes it (case 23);
 * - a row of `sqlite_master` with a NUL in it (cases 17 and 30).
 *
 * A write-ahead file that comes beside the snapshot during the run is refused too (case 27). A snapshot with a table of
 * its own that refers to no table of the baseline (case 9), with a plain index of its own (case 19) or after ANALYZE
 * (case 22) is restored. One of an earlier release, with escrow_legacy as that release made it, is refused by its marker
 * (case 26). The refusal is compared as text, so the cases compile on a server without the check.
 */
class PutBackSchemaRefusedTest {
    /** The words every such refusal holds. */
    private val holds = "holds something that this version of andvari doesn't know"

    /**
     * Puts the nightly snapshot back, runs [statements] on it, runs `andvari admin restored`, and checks that the run was
     * refused in those words, naming [named], and that the data folder and the settings file are as they were before it.
     */
    private fun refusedAsItLies(named: String, vararg statements: String) {
        val s = server()
        nightly(s)
        putBack(s)
        connect(s.db).use { c -> c.createStatement().use { st -> statements.forEach { st.execute(it) } } }
        val before = state(s)
        val r = restored(s)
        val said = r.err + r.out
        assertNotEquals(0, r.code, "the run must refuse the snapshot; it went on:\n${r.out}\n${r.err}")
        assertTrue(holds in said, "the refusal says the snapshot holds what this version of andvari doesn't know: $said")
        assertTrue(named in said, "the refusal names $named: $said")
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
    }

    /** Case 1. Claim: a put-back snapshot with a trigger of its own is refused, and nothing changes. */
    @Test
    fun aSnapshotWithATrigger_isRefused_andNothingChanges() = refusedAsItLies(
        "trigger own_trigger",
        "CREATE TRIGGER own_trigger AFTER INSERT ON item_versions BEGIN " +
            "SELECT 1; END",
    )

    /** Case 2. Claim: a put-back snapshot with a view in place of a table is refused, and nothing changes. */
    @Test
    fun aSnapshotWithAViewInPlaceOfATable_isRefused_andNothingChanges() = refusedAsItLies(
        "view item_version_marks",
        "DROP TABLE item_version_marks",
        "CREATE VIEW item_version_marks AS SELECT itemId, rev, 1 AS conflict FROM item_versions",
    )

    /** Case 3. Claim: a put-back snapshot with a full-text table (FTS5) is refused, and nothing changes. */
    @Test
    fun aSnapshotWithAFullTextTable_isRefused_andNothingChanges() = refusedAsItLies(
        "table item_words",
        "CREATE VIRTUAL TABLE item_words USING fts5(body)",
    )

    /**
     * Case 4. Claim: a put-back snapshot with a unique index of its own on item_versions, a table of the baseline, is
     * refused, and nothing changes.
     */
    @Test
    fun aSnapshotWithAUniqueIndexOfItsOwn_isRefused_andNothingChanges() = refusedAsItLies(
        "index own_unique_index",
        "CREATE UNIQUE INDEX own_unique_index ON item_versions(itemId)",
    )

    /**
     * Case 5. Claim: a put-back snapshot whose item_unheld_deletes is made again as the baseline makes it, word for word,
     * but with WITHOUT ROWID after its columns, is refused, and nothing changes. No table of the baseline has an option
     * after its columns. The table's index goes when the table is dropped, so the case makes the baseline's index on it
     * again as well.
     */
    @Test
    fun aSnapshotWithABaselineTableWithoutRowid_isRefused_andNothingChanges() = refusedAsItLies(
        "table item_unheld_deletes",
        "DROP TABLE item_unheld_deletes",
        Db.SCHEMA.single { it.startsWith("CREATE TABLE item_unheld_deletes(") } + " WITHOUT ROWID",
        Db.SCHEMA.single { it.startsWith("CREATE INDEX idx_item_unheld_deletes_vault_user ON item_unheld_deletes(") },
    )

    /**
     * Case 6. Claim: a put-back snapshot whose users_one_operator, a unique index of the baseline, is made again word for
     * word but with one more condition in its WHERE (AND 0) is refused, and nothing changes. What follows the columns of an
     * index of the baseline is the baseline's own WHERE, or nothing.
     */
    @Test
    fun aSnapshotWithAConditionAddedToABaselineIndex_isRefused_andNothingChanges() = refusedAsItLies(
        "index users_one_operator",
        "DROP INDEX users_one_operator",
        Db.SCHEMA.single { it.startsWith("CREATE UNIQUE INDEX users_one_operator ON users(") } + " AND 0",
    )

    /**
     * Case 7. Claim: a put-back snapshot whose idx_session_chains_chain, an index of the baseline, is made again word for
     * word but UNIQUE is refused, and nothing changes. An index of the baseline is unique exactly where the baseline makes
     * it so.
     */
    @Test
    fun aSnapshotWithABaselineIndexMadeUnique_isRefused_andNothingChanges() = refusedAsItLies(
        "index idx_session_chains_chain",
        "DROP INDEX idx_session_chains_chain",
        "CREATE UNIQUE " + Db.SCHEMA.single { it.startsWith("CREATE INDEX idx_session_chains_chain ON session_chains(") }.removePrefix("CREATE "),
    )

    /**
     * Case 8. Claim: a put-back snapshot whose idx_item_unheld_deletes_vault_user, an index of the baseline with no WHERE,
     * is made again word for word but with WHERE (0) after its columns is refused, and nothing changes. The columns end at
     * the `)` that matches their first `(`, not at the last `)` of the text.
     */
    @Test
    fun aSnapshotWithAWhereOnABaselineIndexThatHasNone_isRefused_andNothingChanges() = refusedAsItLies(
        "index idx_item_unheld_deletes_vault_user",
        "DROP INDEX idx_item_unheld_deletes_vault_user",
        Db.SCHEMA.single { it.startsWith("CREATE INDEX idx_item_unheld_deletes_vault_user ON item_unheld_deletes(") } + " WHERE (0)",
    )

    /** A table that a later version of andvari could add, with an index of its own and a row; [refers]: with a reference to users. */
    private fun laterTable(refers: Boolean) = arrayOf(
        "CREATE TABLE later_notes(noteId TEXT PRIMARY KEY, " + (if (refers) "userId TEXT REFERENCES users(userId), " else "") + "body TEXT)",
        "CREATE INDEX idx_later_notes_body ON later_notes(body)",
        "INSERT INTO later_notes(noteId, body) VALUES('n1', 'a note')",
    )

    /**
     * Case 9. Claim: a put-back snapshot holding a table that no version of andvari has made, with an index of its own and
     * a row, and with no reference to a table of the baseline, as a later version adds one (spec 02, "What a later version
     * may add"), is restored, and the table, its indexes and its row are kept.
     */
    @Test
    fun aSnapshotWithALaterVersionsPlainTable_isRestored_withTheTable() {
        val s = server()
        nightly(s)
        putBack(s)
        connect(s.db).use { c -> c.createStatement().use { st -> laterTable(refers = false).forEach { st.execute(it) } } }
        val r = restored(s)
        assertEquals(0, r.code, "the run must restore the snapshot:\n${r.out}\n${r.err}")
        connect(s.db).use { c ->
            assertEquals(
                listOf("idx_later_notes_body", "later_notes", "sqlite_autoindex_later_notes_1"),
                c.queryAll("SELECT name FROM sqlite_master WHERE tbl_name='later_notes' ORDER BY name") { it.getString(1) },
                "the table and its indexes are kept",
            )
            assertEquals(listOf("a note"), c.queryAll("SELECT body FROM later_notes") { it.getString(1) }, "its row is kept")
        }
    }

    /** Case 10. Claim: the same snapshot, its table with a reference to users, is refused, and nothing changes. */
    @Test
    fun aSnapshotWithATableOfItsOwnThatRefersToUsers_isRefused_andNothingChanges() =
        refusedAsItLies("table later_notes", *laterTable(refers = true))

    /**
     * Case 11. Claim: a put-back snapshot whose item_unheld_deletes is made again as ITEM_UNHELD_DELETES, in capitals and
     * with WITHOUT ROWID after its columns, is refused, and nothing changes. To SQLite a name is the same in any letter
     * case, and to the check as well.
     */
    @Test
    fun aSnapshotWithABaselineTableNamedInCapitals_isRefused_andNothingChanges() = refusedAsItLies(
        "table ITEM_UNHELD_DELETES",
        "DROP TABLE item_unheld_deletes",
        Db.SCHEMA.single { it.startsWith("CREATE TABLE item_unheld_deletes(") }
            .replace("CREATE TABLE item_unheld_deletes(", "CREATE TABLE ITEM_UNHELD_DELETES(") + " WITHOUT ROWID",
        Db.SCHEMA.single { it.startsWith("CREATE INDEX idx_item_unheld_deletes_vault_user ON item_unheld_deletes(") },
    )

    /** Case 12. Claim: a put-back snapshot with a table named as an index of the baseline is refused, and nothing changes. */
    @Test
    fun aSnapshotWithATableNamedAsABaselineIndex_isRefused_andNothingChanges() = refusedAsItLies(
        "table idx_session_chains_chain",
        "DROP INDEX idx_session_chains_chain",
        "CREATE TABLE idx_session_chains_chain(chainId TEXT)",
    )

    /**
     * Case 13. Claim: a put-back snapshot whose sessions keeps the chain column of a development build of 2026-11-17, and
     * whose session_chains is made again word for word but with UNIQUE after chainId, is refused, and nothing changes. The
     * carry of that column writes into session_chains before the start-up step compares any table. So where it will run,
     * that table has to be the baseline's, word for word.
     */
    @Test
    fun aSnapshotWithSessionChainsMadeUniqueWhereTheCarryRuns_isRefused_andNothingChanges() {
        val chains = Db.SCHEMA.single { it.startsWith("CREATE TABLE session_chains(") }
        val unique = chains.replace(Regex("""chainId\s+TEXT\s+NOT\s+NULL"""), "chainId TEXT NOT NULL UNIQUE")
        assertNotEquals(chains, unique, "precondition: UNIQUE is added to session_chains")
        refusedAsItLies(
            "table session_chains",
            "ALTER TABLE sessions ADD COLUMN chainId TEXT",
            "UPDATE sessions SET chainId='one chain'",
            "DROP TABLE session_chains",
            unique,
            Db.SCHEMA.single { it.startsWith("CREATE INDEX idx_session_chains_chain ON session_chains(") },
        )
    }

    /**
     * Case 14. Claim: a put-back snapshot holding invites, a table of an earlier release, made with a reference to users,
     * is refused, and nothing changes. No release gave it that reference: of the tables that only earlier releases made,
     * escrow_legacy alone refers to another table.
     */
    @Test
    fun aSnapshotWithAnEarlierReleasesTableThatRefersToUsers_isRefused_andNothingChanges() = refusedAsItLies(
        "table invites",
        "CREATE TABLE invites(code TEXT PRIMARY KEY, userId TEXT REFERENCES users(userId))",
        "INSERT INTO invites(code, userId) SELECT 'c1', userId FROM users LIMIT 1",
    )

    /** The baseline's table of the marks of deletes the server didn't hold, as [Db.SCHEMA] makes it. */
    private val marks = Db.SCHEMA.single { it.startsWith("CREATE TABLE item_unheld_deletes(") }

    /** The baseline's index on that table. */
    private val marksIndex = Db.SCHEMA.single { it.startsWith("CREATE INDEX idx_item_unheld_deletes_vault_user ON item_unheld_deletes(") }

    /**
     * Case 15. Claim: a put-back snapshot whose item_unheld_deletes has UNIQUE on vaultId, and a comment after it, is
     * refused, and nothing changes. No table that andvari makes has a comment in its text, so a table with the name of one
     * is refused where its text has a comment, whatever the comment holds. The case makes the baseline's index on the table
     * again as well.
     */
    @Test
    fun aSnapshotWithACommentInTheMarksTable_isRefused_andNothingChanges() {
        val form = marks.replace(Regex("""vaultId\s+TEXT\s+NOT\s+NULL,"""), "vaultId TEXT NOT NULL UNIQUE --, vaultId TEXT NOT NULL\n,")
        assertNotEquals(marks, form, "precondition: the comment form is made")
        refusedAsItLies("table item_unheld_deletes", "DROP TABLE item_unheld_deletes", form, marksIndex)
    }

    /**
     * Case 16. Claim: a put-back snapshot whose item_unheld_deletes has UNIQUE on vaultId, and one more column, with its
     * name in brackets, is refused, and nothing changes. No table that andvari makes has a name in brackets in its text, so
     * a table with the name of one is refused where its text has one.
     */
    @Test
    fun aSnapshotWithANameInBracketsInTheMarksTable_isRefused_andNothingChanges() {
        val form = marks.replace(Regex("""vaultId\s+TEXT\s+NOT\s+NULL,"""), "vaultId TEXT NOT NULL UNIQUE, [itemId, vaultId TEXT NOT NULL, itemId] TEXT,")
        assertNotEquals(marks, form, "precondition: the bracket form is made")
        refusedAsItLies("table item_unheld_deletes", "DROP TABLE item_unheld_deletes", form, marksIndex)
    }

    /**
     * Case 17. Claim: a put-back snapshot with a unique index of its own on item_versions, whose row in `sqlite_master` has
     * a NUL after the name of its table, is refused, and nothing changes. No row that andvari or SQLite makes has a NUL in
     * it.
     */
    @Test
    fun aSnapshotWithANulInAnIndexsRow_isRefused_andNothingChanges() = refusedAsItLies(
        "index own_unique_index",
        "CREATE UNIQUE INDEX own_unique_index ON item_versions(itemId)",
        "PRAGMA writable_schema=ON",
        "UPDATE sqlite_master SET tbl_name = tbl_name || char(0) || 'x' WHERE name='own_unique_index'",
    )

    /**
     * Case 18. Claim: a put-back snapshot whose item_unheld_deletes has WITHOUT ROWID after its columns, and a comment at
     * the end of its text, is refused, and nothing changes.
     */
    @Test
    fun aSnapshotWithACommentAtTheEndOfTheMarksTable_isRefused_andNothingChanges() = refusedAsItLies(
        "table item_unheld_deletes",
        "DROP TABLE item_unheld_deletes",
        "$marks WITHOUT ROWID",
        marksIndex,
        "PRAGMA writable_schema=ON",
        "UPDATE sqlite_master SET sql = sql || ' --)' WHERE type='table' AND name='item_unheld_deletes'",
    )

    /** Case 19. Claim: a put-back snapshot with a plain index of its own on item_unheld_deletes is restored, with the index. */
    @Test
    fun aSnapshotWithAPlainIndexOfItsOwn_isRestored_withTheIndex() {
        val s = server()
        nightly(s)
        putBack(s)
        connect(s.db).use { c -> c.createStatement().use { st -> st.execute("CREATE INDEX later_marks_user ON item_unheld_deletes(userId)") } }
        val r = restored(s)
        assertEquals(0, r.code, "the run must restore the snapshot:\n${r.out}\n${r.err}")
        connect(s.db).use { c ->
            assertEquals(
                listOf("later_marks_user"),
                c.queryAll("SELECT name FROM sqlite_master WHERE type='index' AND name='later_marks_user'") { it.getString(1) },
                "the index is kept",
            )
        }
    }

    /** Case 20. Claim: a put-back snapshot with a partial index of its own on item_unheld_deletes is refused, and nothing changes. */
    @Test
    fun aSnapshotWithAPartialIndexOfItsOwn_isRefused_andNothingChanges() = refusedAsItLies(
        "index later_marks_some",
        "CREATE INDEX later_marks_some ON item_unheld_deletes(userId) WHERE deletedAt > 0",
    )

    /** Case 21. Claim: a put-back snapshot with an index of its own on an expression is refused, and nothing changes. */
    @Test
    fun aSnapshotWithAnExpressionIndexOfItsOwn_isRefused_andNothingChanges() = refusedAsItLies(
        "index later_marks_lower",
        "CREATE INDEX later_marks_lower ON item_unheld_deletes(lower(userId))",
    )

    /** Case 22. Claim: a put-back snapshot after ANALYZE is restored. */
    @Test
    fun aSnapshotAfterAnalyze_isRestored() {
        val s = server()
        nightly(s)
        putBack(s)
        connect(s.db).use { c -> c.createStatement().use { st -> st.execute("ANALYZE") } }
        val r = restored(s)
        assertEquals(0, r.code, "the run must restore the snapshot:\n${r.out}\n${r.err}")
    }

    /** Case 23. Claim: a put-back snapshot whose sqlite_stat1 is made otherwise than SQLite makes it is refused, and nothing changes. */
    @Test
    fun aSnapshotWithAStatTableMadeOtherwise_isRefused_andNothingChanges() = refusedAsItLies(
        "table sqlite_stat1",
        "ANALYZE",
        "PRAGMA writable_schema=ON",
        "UPDATE sqlite_master SET sql='CREATE TABLE sqlite_stat1(tbl,idx,stat,more)' WHERE name='sqlite_stat1'",
    )

    /** escrow_legacy as the releases 0.28.0 to 0.30.0 made it. */
    private val escrowLegacy = "CREATE TABLE escrow_legacy(userId TEXT PRIMARY KEY REFERENCES users(userId), sealed TEXT NOT NULL, " +
        "fingerprint TEXT NOT NULL, updatedAt INTEGER NOT NULL, retainedAt INTEGER NOT NULL)"

    /**
     * Case 24. Claim: a put-back snapshot whose marker says this baseline, holding escrow_legacy as an earlier release made
     * it, is refused, and nothing changes. No release of this baseline makes that table, so the two never come together in a
     * database of andvari's own.
     */
    @Test
    fun aSnapshotOfThisBaselineWithAnEarlierReleasesEscrowTable_isRefused_andNothingChanges() =
        refusedAsItLies("table escrow_legacy", escrowLegacy)

    /**
     * Case 25. Claim: a put-back snapshot whose marker says an earlier release, holding escrow_legacy made otherwise than
     * that release made it, is refused in these words, naming the table, and nothing changes.
     */
    @Test
    fun aSnapshotOfAnEarlierReleaseWithItsEscrowTableMadeOtherwise_isRefused_andNothingChanges() = refusedAsItLies(
        "table escrow_legacy",
        escrowLegacy.removeSuffix(")") + ", note TEXT)",
        "UPDATE meta SET value='0.30.0' WHERE key='baseline'",
    )

    /**
     * Case 26. Claim: a put-back snapshot whose marker says an earlier release, holding escrow_legacy as that release made
     * it, is refused by its marker, in the marker's words, and not by the check of its schema.
     */
    @Test
    fun aSnapshotOfAnEarlierReleaseWithItsEscrowTableAsMade_isRefusedByItsMarker() {
        val s = server()
        nightly(s)
        putBack(s)
        connect(s.db).use { c ->
            c.createStatement().use { st ->
                st.execute(escrowLegacy)
                st.execute("UPDATE meta SET value='0.30.0' WHERE key='baseline'")
            }
        }
        val r = restored(s)
        val said = r.err + r.out
        assertNotEquals(0, r.code, "the run must refuse the snapshot; it went on:\n${r.out}\n${r.err}")
        assertTrue("is not a database of this build (baseline '0.30.0', this build expects '${Db.BASELINE}')" in said, "the refusal is the marker's, read in the integrity check's opening: $said")
        assertFalse(holds in said, "the check of the schema lets the table through: $said")
    }

    /**
     * Case 27. Claim: a write-ahead file that another process puts beside the put-back file, after the run has looked for
     * one and checked the file, is refused in the words of the run's first look, naming the file; and the put-back file
     * stays byte for byte as it was. The run looks a second time once it has opened the put-back file, before that
     * connection's first read. SQLite looks for a write-ahead file only at that read, so nothing of this one gets into the
     * put-back file.
     */
    @Test
    fun aWriteAheadFileThatComesAfterTheCheck_isRefusedBeforeAnythingReadsIt() {
        val s = server()
        nightly(s)
        putBack(s)
        val db = File(s.db.toString())
        // The write-ahead file is that of a copy of the snapshot, in write-ahead mode and with a trigger made there. The
        // copy's connection stays open while the run goes, so SQLite keeps that file as it is.
        val copy = File.createTempFile("put-back-copy", ".db").also { it.deleteOnExit() }
        db.copyTo(copy, overwrite = true)
        DriverManager.getConnection("jdbc:sqlite:${copy.path}").use { held ->
            held.createStatement().use { st ->
                st.execute("PRAGMA journal_mode=WAL")
                st.execute("PRAGMA wal_autocheckpoint=0")
                st.execute("CREATE TRIGGER own_trigger AFTER UPDATE ON sessions BEGIN SELECT 1; END")
            }
            RestoredStart.betweenCheckAndLock = { File(copy.path + "-wal").copyTo(File(db.path + "-wal")) }
            val bytes = db.readBytes()
            try {
                val r = restored(s)
                val said = r.err + r.out
                assertNotEquals(0, r.code, "the run must refuse the file; it went on:\n${r.out}\n${r.err}")
                assertTrue("Left over beside the database: ${db.name}-wal" in said, "the second look names the write-ahead file: $said")
                assertTrue(bytes.contentEquals(db.readBytes()), "the put-back file is byte for byte as it was")
            } finally {
                RestoredStart.betweenCheckAndLock = {}
            }
        }
    }

    /** The table of marks with a rule of its own added after its columns: UNIQUE on vaultId, with no blank after UNIQUE. */
    private val marksWithARuleAdded = marks.replace(Regex("""\)\s*$"""), ", UNIQUE(vaultId))")

    /**
     * Case 28. Claim: a put-back snapshot whose item_unheld_deletes has UNIQUE(vaultId) added after its columns, with no
     * blank after UNIQUE, is refused in these words, and nothing changes. SQLite reads that part as a rule of the table, and
     * the start-up step reads it as a column. The baseline's table has no such part, so the check refuses it before that
     * step runs.
     */
    @Test
    fun aSnapshotWithARuleAddedToTheMarks_isRefused_andNothingChanges() {
        assertNotEquals(marks, marksWithARuleAdded, "precondition: the rule is added")
        refusedAsItLies("table item_unheld_deletes", "DROP TABLE item_unheld_deletes", marksWithARuleAdded, marksIndex)
    }

    /**
     * Case 29. Claim: a put-back snapshot whose item_unheld_deletes has UNIQUE on vaultId, and one more column, with its
     * name in backquotes, is refused, and nothing changes. No table that andvari makes has a name in backquotes in its
     * text, so a table with the name of one is refused where its text has one.
     */
    @Test
    fun aSnapshotWithANameInBackquotesInTheMarksTable_isRefused_andNothingChanges() {
        val form = marks.replace(Regex("""vaultId\s+TEXT\s+NOT\s+NULL,"""), "vaultId TEXT NOT NULL UNIQUE, `itemId, vaultId TEXT NOT NULL, itemId` TEXT,")
        assertNotEquals(marks, form, "precondition: the backquote form is made")
        refusedAsItLies("table item_unheld_deletes", "DROP TABLE item_unheld_deletes", form, marksIndex)
    }

    /**
     * Case 30. Claim: a put-back snapshot whose item_unheld_deletes has UNIQUE(vaultId) added, and whose row in
     * `sqlite_master` has a NUL after the table's name in both of its places, is refused in these words, and nothing
     * changes. No row that andvari or SQLite makes has a NUL in it. The refusal prints a name's letters, digits and `_`
     * only, so it names the table.
     */
    @Test
    fun aSnapshotWithANulInATablesRow_isRefused_andNothingChanges() {
        assertNotEquals(marks, marksWithARuleAdded, "precondition: the rule is added")
        refusedAsItLies(
            "table item_unheld_deletes",
            "DROP TABLE item_unheld_deletes",
            marksWithARuleAdded,
            marksIndex,
            "PRAGMA writable_schema=ON",
            "UPDATE sqlite_master SET name = name || char(0) || 'x', tbl_name = tbl_name || char(0) || 'x' " +
                "WHERE type='table' AND name='item_unheld_deletes'",
        )
    }

    /**
     * Puts the nightly snapshot back with a table that no version of andvari has made, whose text has [parameter] in a
     * DEFAULT: made as a plain table, then given that text in `sqlite_master`, since SQLite itself never writes a
     * parameter into a plain table's text. It checks first that SQLite reads the schema with that text, then runs
     * `andvari admin restored` and checks that the run was refused in the words of [refusedAsItLies], naming the table, and
     * that the data folder and the settings file are as they were before it.
     */
    private fun refusedWithAParameter(parameter: String) {
        val text = "CREATE TABLE later_notes(x DEFAULT ($parameter))"
        val s = server()
        nightly(s)
        putBack(s)
        connect(s.db).use { c ->
            c.createStatement().use { st ->
                st.execute("CREATE TABLE later_notes(x)")
                st.execute("PRAGMA writable_schema=ON")
                st.execute("UPDATE sqlite_master SET sql='$text' WHERE type='table' AND name='later_notes'")
            }
        }
        connect(s.db).use { c ->
            assertEquals(listOf(text), c.queryAll("SELECT sql FROM sqlite_master WHERE name='later_notes'") { it.getString(1) }, "precondition: SQLite reads the schema with $text")
        }
        val before = state(s)
        val r = restored(s)
        val said = r.err + r.out
        assertNotEquals(0, r.code, "$text: the run must refuse the snapshot; it went on:\n${r.out}\n${r.err}")
        assertTrue(holds in said, "$text: the refusal says the snapshot holds what this version of andvari doesn't know: $said")
        assertTrue("table later_notes" in said, "$text: the refusal names table later_notes: $said")
        assertEquals(before, state(s), "$text: the data folder and the settings file are byte for byte as they were")
    }

    /**
     * Case 31. Claim: a put-back snapshot with a table that no version of andvari has made, whose text has a parameter in a
     * DEFAULT, is refused, and nothing changes. SQLite itself never writes a parameter into the text it keeps for a plain
     * table, so no version of andvari can have made this one. Each of four forms is put in, in a snapshot of its own: `?`,
     * `?1`, `:a` and `@a`; the start's case 21 puts in the other four.
     */
    @Test
    fun aSnapshotWithAParameterInAnUnknownTablesText_isRefused_andNothingChanges() {
        for (parameter in listOf("?", "?1", ":a", "@a")) refusedWithAParameter(parameter)
    }

    /**
     * Case 32. Claim: a put-back snapshot with a comment in the text of an index of the baseline is refused, and nothing
     * changes. No index that andvari makes has a comment in its text.
     */
    @Test
    fun aSnapshotWithACommentInABaselineIndex_isRefused_andNothingChanges() {
        val form = marksIndex.replace("(vaultId, userId)", "(vaultId /* a note */, userId)")
        assertNotEquals(marksIndex, form, "precondition: the comment is in the index's text")
        refusedAsItLies("index idx_item_unheld_deletes_vault_user", "DROP INDEX idx_item_unheld_deletes_vault_user", form)
    }

    /**
     * Case 33. Claim: a put-back snapshot with an index of its own on a table of the baseline, plain but with a name in
     * brackets in its text, is refused, and nothing changes.
     */
    @Test
    fun aSnapshotWithANameInBracketsInAnIndexOfItsOwn_isRefused_andNothingChanges() = refusedAsItLies(
        "index later_marks_user",
        "CREATE INDEX later_marks_user ON item_unheld_deletes([userId])",
    )

    /**
     * Case 34. Claim: a put-back snapshot with a table of its own that refers to users, with U+FEFF (the byte order mark)
     * just before its REFERENCES, is refused, and nothing changes. SQLite reads U+FEFF there as a blank, so the table
     * refers to users as case 10's does. The table is made by a plain CREATE.
     */
    @Test
    fun aSnapshotWithAByteOrderMarkBeforeAReferenceToUsers_isRefused_andNothingChanges() {
        val text = "CREATE TABLE later_notes(x \uFEFFREFERENCES users)"
        val s = server()
        nightly(s)
        putBack(s)
        connect(s.db).use { c -> c.createStatement().use { st -> st.execute(text) } }
        connect(s.db).use { c ->
            assertEquals(listOf("users"), c.queryAll("PRAGMA foreign_key_list(later_notes)") { it.getString("table") }, "precondition: SQLite reads the table's REFERENCES to users")
        }
        val before = state(s)
        val r = restored(s)
        val said = r.err + r.out
        assertNotEquals(0, r.code, "the run must refuse the snapshot; it went on:\n${r.out}\n${r.err}")
        assertTrue(holds in said, "the refusal says the snapshot holds what this version of andvari doesn't know: $said")
        assertTrue("table later_notes" in said, "the refusal names table later_notes: $said")
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
    }
}
