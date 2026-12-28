package io.silencelen.andvari.server

import io.silencelen.andvari.server.BackupFixture.connect
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.start
import io.silencelen.andvari.server.PutBackWorld.state
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The server's start reads the schema of its database before anything else in the file, by the rules that spec 05 R47
 * lists at its fourth guard. Each case changes a nightly snapshot that is put back, sets its header to say write-ahead
 * mode, as the database of a server that stopped says, and starts the server. (A snapshot as the server makes it is in
 * rollback mode, and the start refuses it until `andvari admin restored` has run on it.)
 *
 * The start refuses the database, names what it found and leaves the data folder and the settings file byte for byte as
 * they were, where the database holds:
 * - a trigger (case 1), a view (case 14), a full-text table (case 15), or an index of the baseline with a comment in its text (case 22);
 * - an index of its own that is unique (cases 2 and 8), partial (case 12), on an expression (case 13) or plain with a name in brackets in its text (case 23);
 * - the baseline's table of the marks of deletes the server did not hold, with WITHOUT ROWID after its columns (cases 3,
 *   4 and 9), its name in capitals (case 4), a comment in its text (cases 6 and 9), a name in brackets or backquotes
 *   (cases 7 and 19) or a rule added (case 18);
 * - a table of its own that refers to users (cases 10 and 24) or has a parameter in its text (case 21);
 * - session_chains with UNIQUE added, where sessions keeps an earlier development build's chain column (case 5);
 * - SQLite's own table of ANALYZE made otherwise (case 17), or a row of `sqlite_master` with a NUL in it (cases 8, 20).
 *
 * The start takes a database with a plain index of its own (case 11), or after ANALYZE (case 16). The refusal is compared
 * as text, so the cases compile on a server without the check.
 */
class PutBackStartSchemaRefusedTest {
    /** The words every such refusal holds. */
    private val holds = "holds something that this version of andvari doesn't know"

    /** The baseline's table of the marks of deletes the server didn't hold, as [Db.SCHEMA] makes it. */
    private val marks = Db.SCHEMA.single { it.startsWith("CREATE TABLE item_unheld_deletes(") }

    /** The baseline's index on that table. */
    private val marksIndex = Db.SCHEMA.single { it.startsWith("CREATE INDEX idx_item_unheld_deletes_vault_user ON item_unheld_deletes(") }

    /** The table of marks with UNIQUE on vaultId, and a comment after it. */
    private val marksWithAComment = marks.replace(Regex("""vaultId\s+TEXT\s+NOT\s+NULL,"""), "vaultId TEXT NOT NULL UNIQUE --, vaultId TEXT NOT NULL\n,")

    /** The table of marks with UNIQUE on vaultId, and one more column, with its name in brackets. */
    private val marksWithABracket =
        marks.replace(Regex("""vaultId\s+TEXT\s+NOT\s+NULL,"""), "vaultId TEXT NOT NULL UNIQUE, [itemId, vaultId TEXT NOT NULL, itemId] TEXT,")

    /** Puts the nightly snapshot back, runs [statements] on it, and sets its header to say write-ahead mode. */
    private fun putBackAsLive(vararg statements: String) = server().also { s ->
        nightly(s)
        putBack(s)
        connect(s.db).use { c -> c.createStatement().use { st -> statements.forEach { st.execute(it) } } }
        // Bytes 18 and 19 of an SQLite file's header are its write and read versions: 2 and 2 say write-ahead mode.
        RandomAccessFile(s.db, "rw").use { f ->
            f.seek(18)
            f.write(byteArrayOf(2, 2))
        }
        assertEquals("header 2/2", BackupFixture.header(s.db), "precondition: the header says write-ahead mode")
    }

    /**
     * Puts the snapshot back as [putBackAsLive] does, starts the server for real, and checks that the start was refused
     * before it listened, with code 1 and no stack trace, in those words, naming [named], and that the data folder and the
     * settings file are as they were before it.
     */
    private fun refusedAtTheStart(named: String, vararg statements: String) {
        val s = putBackAsLive(*statements)
        val before = state(s)
        val started = start(s)
        assertFalse(started.listened, "the start must refuse the database; it listened:\n$started")
        assertEquals(1, started.code, "the start ends with code 1:\n$started")
        assertFalse("\tat " in started.toString(), "the start prints no stack trace:\n$started")
        assertTrue(holds in started.toString(), "the start says the database holds what this version of andvari doesn't know:\n$started")
        assertTrue(named in started.toString(), "the start names $named:\n$started")
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
    }

    /** Puts the snapshot back as [putBackAsLive] does, starts the server for real, and checks that it listened. */
    private fun startsOn(vararg statements: String) {
        val started = start(putBackAsLive(*statements))
        assertTrue(started.listened, "the start must take the database:\n$started")
    }

    /** Case 1. Claim: a database with a trigger on the table of marks is refused at the start, and nothing changes. */
    @Test
    fun aDatabaseWithATriggerOnTheMarks_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "trigger own_trigger",
        "CREATE TRIGGER own_trigger AFTER INSERT ON item_unheld_deletes BEGIN SELECT 1; END",
    )

    /** Case 2. Claim: a database with a unique index of its own on the marks' vault is refused at the start, and nothing changes. */
    @Test
    fun aDatabaseWithAUniqueIndexOnTheMarks_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "index own_unique_index",
        "CREATE UNIQUE INDEX own_unique_index ON item_unheld_deletes(vaultId)",
    )

    /** Case 3. Claim: a database whose table of marks has WITHOUT ROWID after its columns is refused at the start, and nothing changes. */
    @Test
    fun aDatabaseWithTheMarksWithoutRowid_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "table item_unheld_deletes",
        "DROP TABLE item_unheld_deletes",
        "$marks WITHOUT ROWID",
        marksIndex,
    )

    /**
     * Case 4. Claim: the same database with the table named ITEM_UNHELD_DELETES, in capitals, is refused at the start, and
     * nothing changes. To SQLite a name is the same in any letter case, and to the check as well.
     */
    @Test
    fun aDatabaseWithTheMarksNamedInCapitals_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "table ITEM_UNHELD_DELETES",
        "DROP TABLE item_unheld_deletes",
        marks.replace("CREATE TABLE item_unheld_deletes(", "CREATE TABLE ITEM_UNHELD_DELETES(") + " WITHOUT ROWID",
        marksIndex,
    )

    /**
     * Case 5. Claim: a database whose sessions keeps the chain column of a development build of 2026-11-17, and whose
     * session_chains has UNIQUE after chainId, is refused at the start, and nothing changes. The carry of that column is the
     * start's first write, so where it will run, session_chains has to be the baseline's, word for word.
     */
    @Test
    fun aDatabaseWithSessionChainsMadeUniqueWhereTheCarryRuns_isRefusedAtTheStart_andNothingChanges() {
        val chains = Db.SCHEMA.single { it.startsWith("CREATE TABLE session_chains(") }
        val unique = chains.replace(Regex("""chainId\s+TEXT\s+NOT\s+NULL"""), "chainId TEXT NOT NULL UNIQUE")
        assertNotEquals(chains, unique, "precondition: UNIQUE is added to session_chains")
        refusedAtTheStart(
            "table session_chains",
            "ALTER TABLE sessions ADD COLUMN chainId TEXT",
            "UPDATE sessions SET chainId='one chain'",
            "DROP TABLE session_chains",
            unique,
            Db.SCHEMA.single { it.startsWith("CREATE INDEX idx_session_chains_chain ON session_chains(") },
        )
    }

    /**
     * Case 6. Claim: a database whose table of marks has UNIQUE on vaultId, and a comment after it, is refused at the start,
     * and nothing changes. No table that andvari makes has a comment in its text, so a table with the name of one is refused
     * where its text has a comment, whatever the comment holds. The case makes the baseline's index on the table again as
     * well.
     */
    @Test
    fun aDatabaseWithACommentInTheMarksTable_isRefusedAtTheStart_andNothingChanges() {
        assertNotEquals(marks, marksWithAComment, "precondition: the comment form is made")
        refusedAtTheStart("table item_unheld_deletes", "DROP TABLE item_unheld_deletes", marksWithAComment, marksIndex)
    }

    /**
     * Case 7. Claim: a database whose table of marks has UNIQUE on vaultId, and one more column, with its name in brackets,
     * is refused at the start, and nothing changes. No table that andvari makes has a name in brackets in its text, so a
     * table with the name of one is refused where its text has one.
     */
    @Test
    fun aDatabaseWithANameInBracketsInTheMarksTable_isRefusedAtTheStart_andNothingChanges() {
        assertNotEquals(marks, marksWithABracket, "precondition: the bracket form is made")
        refusedAtTheStart("table item_unheld_deletes", "DROP TABLE item_unheld_deletes", marksWithABracket, marksIndex)
    }

    /**
     * Case 8. Claim: a database with a unique index of its own on item_versions, whose row in `sqlite_master` has a NUL
     * after the name of its table, is refused at the start, and nothing changes. No row that andvari or SQLite makes has a
     * NUL in it.
     */
    @Test
    fun aDatabaseWithANulInAnIndexsRow_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "index own_unique_index",
        "CREATE UNIQUE INDEX own_unique_index ON item_versions(itemId)",
        "PRAGMA writable_schema=ON",
        "UPDATE sqlite_master SET tbl_name = tbl_name || char(0) || 'x' WHERE name='own_unique_index'",
    )

    /**
     * Case 9. Claim: a database whose table of marks has WITHOUT ROWID after its columns, and a comment at the end of its
     * text, is refused at the start, and nothing changes. The columns end at the `)` that matches their first `(`, not at
     * the last `)` of the text.
     */
    @Test
    fun aDatabaseWithACommentAtTheEndOfTheMarksTable_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "table item_unheld_deletes",
        "DROP TABLE item_unheld_deletes",
        "$marks WITHOUT ROWID",
        marksIndex,
        "PRAGMA writable_schema=ON",
        "UPDATE sqlite_master SET sql = sql || ' --)' WHERE type='table' AND name='item_unheld_deletes'",
    )

    /** Case 10. Claim: a database with a table of its own that refers to users is refused at the start, and nothing changes. */
    @Test
    fun aDatabaseWithATableOfItsOwnThatRefersToUsers_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "table later_notes",
        "CREATE TABLE later_notes(noteId TEXT PRIMARY KEY, userId TEXT REFERENCES users(userId), body TEXT)",
    )

    /** Case 11. Claim: a database with a plain index of its own on the table of marks is taken by the start. */
    @Test
    fun aDatabaseWithAPlainIndexOfItsOwn_isTakenByTheStart() = startsOn("CREATE INDEX later_marks_user ON item_unheld_deletes(userId)")

    /** Case 12. Claim: a database with a partial index of its own on the table of marks is refused at the start, and nothing changes. */
    @Test
    fun aDatabaseWithAPartialIndexOfItsOwn_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "index later_marks_some",
        "CREATE INDEX later_marks_some ON item_unheld_deletes(userId) WHERE deletedAt > 0",
    )

    /** Case 13. Claim: a database with an index of its own on an expression is refused at the start, and nothing changes. */
    @Test
    fun aDatabaseWithAnExpressionIndexOfItsOwn_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "index later_marks_lower",
        "CREATE INDEX later_marks_lower ON item_unheld_deletes(lower(userId))",
    )

    /** Case 14. Claim: a database with a view is refused at the start, and nothing changes. */
    @Test
    fun aDatabaseWithAView_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "view later_marks",
        "CREATE VIEW later_marks AS SELECT vaultId FROM item_unheld_deletes",
    )

    /** Case 15. Claim: a database with a full-text table (FTS5) is refused at the start, and nothing changes. */
    @Test
    fun aDatabaseWithAFullTextTable_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "table later_words",
        "CREATE VIRTUAL TABLE later_words USING fts5(body)",
    )

    /** Case 16. Claim: a database after ANALYZE is taken by the start. */
    @Test
    fun aDatabaseAfterAnalyze_isTakenByTheStart() = startsOn("ANALYZE")

    /** Case 17. Claim: a database whose sqlite_stat1 is made otherwise than SQLite makes it is refused at the start, and nothing changes. */
    @Test
    fun aDatabaseWithAStatTableMadeOtherwise_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "table sqlite_stat1",
        "ANALYZE",
        "PRAGMA writable_schema=ON",
        "UPDATE sqlite_master SET sql='CREATE TABLE sqlite_stat1(tbl,idx,stat,more)' WHERE name='sqlite_stat1'",
    )

    /** The table of marks with a rule of its own added after its columns: UNIQUE on vaultId, with no blank after UNIQUE. */
    private val marksWithARuleAdded = marks.replace(Regex("""\)\s*$"""), ", UNIQUE(vaultId))")

    /**
     * Case 18. Claim: a database whose table of marks has UNIQUE(vaultId) added after its columns, with no blank after
     * UNIQUE, is refused at the start in these words, and nothing changes. SQLite reads that part as a rule of the table,
     * and the start-up step reads it as a column. The baseline's table has no such part, so the check refuses it before
     * that step runs. The step's own refusal is for a database of an earlier development build: it tells the operator to
     * start on a new, empty database.
     */
    @Test
    fun aDatabaseWithARuleAddedToTheMarks_isRefusedAtTheStart_andNothingChanges() {
        assertNotEquals(marks, marksWithARuleAdded, "precondition: the rule is added")
        refusedAtTheStart("table item_unheld_deletes", "DROP TABLE item_unheld_deletes", marksWithARuleAdded, marksIndex)
    }

    /**
     * Case 19. Claim: a database whose table of marks has UNIQUE on vaultId, and one more column, with its name in
     * backquotes, is refused at the start, and nothing changes.
     */
    @Test
    fun aDatabaseWithANameInBackquotesInTheMarksTable_isRefusedAtTheStart_andNothingChanges() {
        val form = marks.replace(Regex("""vaultId\s+TEXT\s+NOT\s+NULL,"""), "vaultId TEXT NOT NULL UNIQUE, `itemId, vaultId TEXT NOT NULL, itemId` TEXT,")
        assertNotEquals(marks, form, "precondition: the backquote form is made")
        refusedAtTheStart("table item_unheld_deletes", "DROP TABLE item_unheld_deletes", form, marksIndex)
    }

    /**
     * Case 20. Claim: a database whose table of marks has UNIQUE(vaultId) added, and whose row in `sqlite_master` has a NUL
     * after the table's name in both of its places, is refused at the start in these words, and nothing changes. No row that
     * andvari or SQLite makes has a NUL in it.
     */
    @Test
    fun aDatabaseWithANulInATablesRow_isRefusedAtTheStart_andNothingChanges() {
        assertNotEquals(marks, marksWithARuleAdded, "precondition: the rule is added")
        refusedAtTheStart(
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
     * Puts the snapshot back with a table that no version of andvari has made, whose text has [parameter] in a DEFAULT
     * (made as a plain table, then given that text in `sqlite_master`, since SQLite itself never writes a parameter into a
     * plain table's text), checks that SQLite reads the schema with that text, sets the header to say write-ahead mode as
     * [putBackAsLive] does, starts the server for real, and checks what [refusedAtTheStart] checks, naming the table.
     */
    private fun refusedAtTheStartWithAParameter(parameter: String) {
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
        RandomAccessFile(s.db, "rw").use { f ->
            f.seek(18)
            f.write(byteArrayOf(2, 2))
        }
        assertEquals("header 2/2", BackupFixture.header(s.db), "precondition: the header says write-ahead mode")
        val before = state(s)
        val started = start(s)
        assertFalse(started.listened, "$text: the start must refuse the database; it listened:\n$started")
        assertEquals(1, started.code, "$text: the start ends with code 1:\n$started")
        assertFalse("\tat " in started.toString(), "$text: the start prints no stack trace:\n$started")
        assertTrue(holds in started.toString(), "$text: the start says the database holds what this version of andvari doesn't know:\n$started")
        assertTrue("table later_notes" in started.toString(), "$text: the start names table later_notes:\n$started")
        assertEquals(before, state(s), "$text: the data folder and the settings file are byte for byte as they were")
    }

    /**
     * Case 21. Claim: a database with a table that no version of andvari has made, whose text has a parameter in a DEFAULT,
     * is refused at the start, and nothing changes. SQLite itself never writes a parameter into the text it keeps for a
     * plain table, so no version of andvari can have made this one. Each of four forms is put in, in a database of its own:
     * `#a`, `$a`, `$a(b)` and `$a::b`; the restore's case 31 puts in the other four.
     */
    @Test
    fun aDatabaseWithAParameterInAnUnknownTablesText_isRefusedAtTheStart_andNothingChanges() {
        for (parameter in listOf("#a", "\$a", "\$a(b)", "\$a::b")) refusedAtTheStartWithAParameter(parameter)
    }

    /**
     * Case 22. Claim: a database with a comment in the text of an index of the baseline is refused at the start, and
     * nothing changes. No index that andvari makes has a comment in its text.
     */
    @Test
    fun aDatabaseWithACommentInABaselineIndex_isRefusedAtTheStart_andNothingChanges() {
        val form = marksIndex.replace("(vaultId, userId)", "(vaultId /* a note */, userId)")
        assertNotEquals(marksIndex, form, "precondition: the comment is in the index's text")
        refusedAtTheStart("index idx_item_unheld_deletes_vault_user", "DROP INDEX idx_item_unheld_deletes_vault_user", form)
    }

    /**
     * Case 23. Claim: a database with an index of its own on a table of the baseline, plain but with a name in brackets in
     * its text, is refused at the start, and nothing changes.
     */
    @Test
    fun aDatabaseWithANameInBracketsInAnIndexOfItsOwn_isRefusedAtTheStart_andNothingChanges() = refusedAtTheStart(
        "index later_marks_user",
        "CREATE INDEX later_marks_user ON item_unheld_deletes([userId])",
    )

    /**
     * Case 24. Claim: a database with a table of its own that refers to users, with U+FEFF (the byte order mark) just
     * before its REFERENCES, is refused at the start, and nothing changes. SQLite reads U+FEFF there as a blank, so the
     * table refers to users as case 10's does. The table is made by a plain CREATE.
     */
    @Test
    fun aDatabaseWithAByteOrderMarkBeforeAReferenceToUsers_isRefusedAtTheStart_andNothingChanges() {
        val text = "CREATE TABLE later_notes(x \uFEFFREFERENCES users)"
        val s = server()
        nightly(s)
        putBack(s)
        connect(s.db).use { c -> c.createStatement().use { st -> st.execute(text) } }
        connect(s.db).use { c ->
            assertEquals(listOf("users"), c.queryAll("PRAGMA foreign_key_list(later_notes)") { it.getString("table") }, "precondition: SQLite reads the table's REFERENCES to users")
        }
        RandomAccessFile(s.db, "rw").use { f ->
            f.seek(18)
            f.write(byteArrayOf(2, 2))
        }
        assertEquals("header 2/2", BackupFixture.header(s.db), "precondition: the header says write-ahead mode")
        val before = state(s)
        val started = start(s)
        assertFalse(started.listened, "the start must refuse the database; it listened:\n$started")
        assertEquals(1, started.code, "the start ends with code 1:\n$started")
        assertFalse("\tat " in started.toString(), "the start prints no stack trace:\n$started")
        assertTrue(holds in started.toString(), "the start says the database holds what this version of andvari doesn't know:\n$started")
        assertTrue("table later_notes" in started.toString(), "the start names table later_notes:\n$started")
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
    }
}
