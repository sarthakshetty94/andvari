package io.silencelen.andvari.server

import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteOpenMode
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/**
 * What the schema of a database file may hold, read before anything else in the file, and SQLite's `trusted_schema` off
 * where the server opens a database.
 *
 * The same rules ([lets]) are read at three places:
 * - `andvari admin restored` reads a put-back snapshot, opened read only and `immutable` as the integrity check opens it
 *   ([foreign], [IntegrityCheck.onFileAsItIs]), so that no file in its folder changes. It reads the schema once more on
 *   the connection it writes with, before its first write ([foreignAtOpening]).
 * - Every opening by [Db], the start's among them, reads it before anything is written to the file.
 * - `andvari admin backup` reads it before it decides whether there is anything to back up.
 *
 * Each reads the rows of `sqlite_master`, the names of the columns of `sessions` where that is a plain table
 * ([carryRuns]), and, where a table of an earlier release is there and nothing else is refused, the baseline marker in
 * `meta` ([marker]). None of this runs a trigger, a view or a virtual table of the file: SQLite runs a trigger only when
 * a write meets it, and a view or a virtual table only when a statement uses it.
 *
 * The rules refuse every trigger, view and virtual table; a table or an index that has a name andvari gives one
 * ([known], in any letter case) but is not made as [lets] asks; an index of its own on a table of andvari's that is
 * UNIQUE, has a WHERE or indexes anything but plain columns; a comment, or a name in brackets or backquotes, in the text
 * of any of these tables and indexes; a table or an index whose text [words] cannot read, such as one with a non-ASCII
 * character outside its quotes and comments; and every row of `sqlite_master` with a NUL in it. A table that no build of
 * andvari makes is what a later version adds (spec 02, "What a later version may add"): it passes, with its indexes,
 * where it refers to no table this build knows. Spec 05 R47 lists the rules at its fourth guard.
 *
 * [distrusted] turns `trusted_schema` off on a connection just opened. What a file keeps in its triggers, views, checks,
 * defaults and index expressions can then call only functions and virtual tables that SQLite marks as safe there.
 */
object SchemaGuard {
    /**
     * The tables that a released server's baseline made and this baseline does not, read in `Db.kt` at each release
     * from 0.19.0 to 0.30.0. Every other table and every index those baselines made is in [Db.SCHEMA] still, under the
     * same name and on the same table. A snapshot of such a server passes [foreign], and the integrity check's reading
     * of its marker then refuses it in its own words. When a later baseline stops making a table, the table comes here.
     */
    internal val MADE_BEFORE: List<String> = listOf("escrow_legacy", "hibp_cache", "invites", "removal_nonces")

    /** A table or an index as [Db.SCHEMA] creates it: its kind, its name and, for an index, its table. */
    private val CREATED = Regex("""^\s*CREATE\s+(UNIQUE\s+)?(TABLE|INDEX)\s+(IF\s+NOT\s+EXISTS\s+)?(\w+)(\s+ON\s+(\w+))?""")
    private val SPACES = Regex("""\s+""")

    /** Every table and index a build of andvari makes, each as its kind, its name and its table: "index idx_x items". */
    private val allowed: Set<String> by lazy {
        val out = HashSet<String>()
        for (sql in Db.SCHEMA) {
            val m = CREATED.find(sql) ?: continue
            val name = m.groupValues[4]
            out += if (m.groupValues[2] == "TABLE") "table $name $name" else "index $name ${m.groupValues[6]}"
        }
        for (name in MADE_BEFORE) out += "table $name $name"
        out
    }

    /**
     * The CREATE text SQLite keeps for `escrow_legacy` at the releases that made it, 0.28.0 to 0.30.0 (one text, read in
     * `Db.kt` at each release): the one table of an earlier release that refers to a table this build knows, `users`. It
     * passes only word for word as one of these ([words]); every other [MADE_BEFORE] table only where it refers to none.
     */
    private val ESCROW_LEGACY: List<String> = listOf(
        "CREATE TABLE escrow_legacy( userId TEXT PRIMARY KEY REFERENCES users(userId), sealed TEXT NOT NULL, " +
            "fingerprint TEXT NOT NULL, updatedAt INTEGER NOT NULL, retainedAt INTEGER NOT NULL )",
    )

    /**
     * The tables SQLite itself makes, each with the CREATE text SQLite keeps for it: `sqlite_sequence`, where it keeps its
     * AUTOINCREMENT numbers, and `sqlite_stat1` and `sqlite_stat4`, where ANALYZE keeps what it finds.
     */
    private val OWN: Map<String, String> = mapOf(
        "sqlite_sequence" to "CREATE TABLE sqlite_sequence(name,seq)",
        "sqlite_stat1" to "CREATE TABLE sqlite_stat1(tbl,idx,stat)",
        "sqlite_stat4" to "CREATE TABLE sqlite_stat4(tbl,idx,neq,nlt,ndlt,sample)",
    )

    /**
     * Every name a build of andvari gives a table or an index, in small letters ([small]): those of [Db.SCHEMA] and
     * [MADE_BEFORE]. Every table and index that a released server made, from 0.19.0 to 0.30.0, has one of these names, and
     * none of them made a trigger, a view or a virtual table.
     */
    private val known: Set<String> by lazy { allowed.map { small(it.split(' ')[1]) }.toSet() }

    /** The tables among [known]. */
    private val knownTables: Set<String> by lazy { allowed.filter { it.startsWith("table ") }.map { small(it.split(' ')[1]) }.toSet() }

    /** The words ([words]) of the CREATE text that [Db.SCHEMA] gives `session_chains`. */
    private val chains: List<String>? by lazy { words(Db.SCHEMA.single { CREATED.find(it)?.groupValues?.get(4) == "session_chains" }) }

    /** One row of `sqlite_master`. */
    private class Entry(val type: String, val name: String, val table: String, val sql: String?)

    /**
     * The objects in the schema of [file], a put-back snapshot, that `andvari admin restored` refuses ([lets]), each as its
     * kind and its name in plain letters ("trigger x"; a virtual table is "table x"), in the order `sqlite_master` holds
     * them: empty when there are none, or when the file is empty. Throws [SQLException] where SQLite cannot read the schema.
     */
    fun foreign(file: File): List<String> {
        if (file.length() == 0L) return emptyList()
        val config = SQLiteConfig().apply {
            setReadOnly(true)
            setOpenMode(SQLiteOpenMode.OPEN_URI)
        }
        val uri = "file:" + file.absoluteFile.toURI().rawPath + "?immutable=1"
        return distrusted(DriverManager.getConnection("jdbc:sqlite:$uri", config.toProperties())).use { refused(it) }
    }

    /**
     * The objects in the schema of the database open on [c] that the same rules refuse ([lets]), named as [foreign] names
     * them: empty when there are none, or when the database is empty. It only reads. Every opening of the server's
     * database reads it, `andvari admin restored` once more on the connection it writes with, and `andvari admin backup`.
     * Throws [SQLException] where SQLite cannot read the schema.
     */
    fun foreignAtOpening(c: Connection): List<String> = refused(c)

    /**
     * The refusal of the database at [path], whose schema holds [found] ([foreignAtOpening]), by the server's start and by
     * every other command that opens the database as the start does ([Db]).
     */
    fun refusalAtOpening(path: String, found: List<String>): String {
        val list = found.joinToString("; ").let { if (it.length > 300) it.take(300) + "…" else it }
        return "the database $path holds something that this version of andvari doesn't know, or knows in another form ($list), " +
            "so andvari won't open it: if a newer version of andvari made this database, use that version; if you put a backup " +
            "in place, run `andvari admin restored`, which checks it and says what to do; if you or a tool you use did this, " +
            "stop the server and undo it; otherwise someone else changed this database: copy the newest snapshot without it " +
            "into place, one kept where only you can change it, then run `andvari admin restored`"
    }

    /**
     * The objects in the schema of the database open on [c] that [lets] refuses. Where nothing else is refused and the
     * marker says this baseline ([marker]), every [MADE_BEFORE] table is refused: no release of this baseline makes one.
     */
    private fun refused(c: Connection): List<String> {
        val entries = c.queryAll("SELECT type, name, tbl_name, sql FROM sqlite_master") { rs ->
            Entry(rs.getString(1) ?: "", rs.getString(2) ?: "", rs.getString(3) ?: "", rs.getString(4))
        }
        val carries = carryRuns(c, entries)
        val out = entries.filterNot { lets(it, carries) }
        val before = entries.filter { it.type == "table" && it.name in MADE_BEFORE }
        val found = if (out.isEmpty() && before.isNotEmpty() && marker(c, entries) == Db.BASELINE) before else out
        return found.map { "${plain(it.type)} ${plain(it.name)}" }
    }

    /**
     * The baseline marker in `meta`, read as [Db.decide] reads it; null where there is no `meta` table or no marker. It is
     * read only where [lets] refuses nothing, so `meta` is then a plain table, and no trigger, view or virtual table of the
     * file comes into the read.
     */
    private fun marker(c: Connection, entries: List<Entry>): String? =
        if (entries.none { it.type == "table" && it.name == "meta" }) null
        else c.queryAll("SELECT value FROM meta WHERE key='baseline'") { it.getString(1) }.firstOrNull()

    /**
     * Whether the start-up step's first write runs on this database: the carry of refresh chains from the column `chainId`
     * of `sessions`, which a development build of 2026-11-17 kept ([SessionChains.carryFromRetiredColumn]). It writes into
     * `session_chains` before the step compares any table. SQLite is asked for the columns only where `sessions` is a plain
     * table.
     */
    private fun carryRuns(c: Connection, entries: List<Entry>): Boolean =
        entries.any { it.type == "table" && it.name == "sessions" && firstTwo(it.sql) == listOf("CREATE", "TABLE") } &&
            c.queryAll("PRAGMA table_info(sessions)") { it.getString("name") }.contains("chainId")

    /** The names of the indexes that [Db.SCHEMA] creates as UNIQUE. */
    private val unique: Set<String> by lazy {
        Db.SCHEMA.mapNotNull { CREATED.find(it) }.filter { it.groupValues[2] == "INDEX" && it.groupValues[1].isNotEmpty() }
            .map { it.groupValues[4] }.toSet()
    }

    /**
     * Whether [e] may be in the database; [carries]: whether the carry of refresh chains will write into `session_chains`
     * ([carryRuns]). The same rules hold at every caller.
     *
     * - Never a row with a NUL in its kind, its name, its table or its text: no row that andvari or SQLite makes has one.
     * - A table with a name that a build of andvari gives a table or an index ([known], in any letter case) only where it is
     *   the table of that very name: its text is plain ([plainText]), it ends at its columns, and the start-up step reads
     *   those columns as SQLite does ([readAlike]). A [MADE_BEFORE] table also has to be as [asReleased] says, and
     *   `session_chains`, where the carry will write into it, word for word as [Db.SCHEMA] makes it.
     * - An index with a text only where [words] can read that text and it names the same table as its row ([indexedTable]).
     * - An index with a name that a build of andvari gives a table or an index only where it is the index of that very name:
     *   on its own table, with a plain text ([plainText]), UNIQUE exactly where that index in [Db.SCHEMA] is, and with
     *   nothing after its columns but what that index has there ([afterColumns]: its WHERE, or nothing).
     * - An index of its own on a table that andvari makes only where it is plain ([plainIndex]), and so is its text
     *   ([plainText]).
     * - An index without a text only where it is SQLite's own for a UNIQUE or a PRIMARY KEY ([madeForATable]).
     * - SQLite's own tables only in SQLite's own words ([OWN]), and no index on them.
     * - A table that no build of andvari makes only where its text can be read ([words]) and it refers to no table this
     *   build knows ([refersTo]), as spec 02 has a later version add one. An index on such a table goes with it.
     * - Never a trigger, a view or a virtual table.
     *
     * What else differs in andvari's own tables and indexes is for the start-up step ([BaselineCatchUp]), which runs after
     * the carry: it compares them with the baseline, and brings them up to it or refuses them.
     */
    private fun lets(e: Entry, carries: Boolean): Boolean {
        if ('\u0000' in e.type || '\u0000' in e.name || '\u0000' in e.table || '\u0000' in (e.sql ?: "")) return false
        val name = small(e.name)
        return when (e.type) {
            "table" -> e.table == e.name && firstTwo(e.sql) == listOf("CREATE", "TABLE") && when {
                name.startsWith("sqlite_") -> e.sql == OWN[e.name]
                name in known -> "table ${e.name} ${e.name}" in allowed && plainText(e.sql) && readAlike(e.name, e.sql) &&
                    (e.name !in MADE_BEFORE || asReleased(e)) &&
                    (!carries || e.name != "session_chains" || words(e.sql ?: "") == chains)
                else -> refersTo(e.sql)?.none { it in knownTables } == true
            }
            "index" -> {
                val on = small(e.table)
                when {
                    e.sql == null -> madeForATable(e)
                    name.startsWith("sqlite_") || on.startsWith("sqlite_") -> false
                    indexedTable(e.sql) != on -> false
                    name in known -> "index ${e.name} ${e.table}" in allowed && plainText(e.sql) &&
                        firstTwo(e.sql) == listOf("CREATE", if (e.name in unique) "UNIQUE" else "INDEX") &&
                        afterColumns(e.sql).let { it != null && it == wheres[e.name] }
                    on in knownTables -> plainText(e.sql) && plainIndex(e.sql)
                    else -> true
                }
            }
            else -> false
        }
    }

    /** The words, in small letters, that start a table's own rule among its columns, not a column. */
    private val TABLE_RULES = setOf("constraint", "primary", "unique", "check", "foreign")

    /** What follows the columns of each index of [Db.SCHEMA] ([afterColumns]): its WHERE, or nothing. */
    private val wheres: Map<String, String?> by lazy {
        Db.SCHEMA.mapNotNull { sql -> CREATED.find(sql)?.takeIf { it.groupValues[2] == "INDEX" }?.let { it.groupValues[4] to afterColumns(sql) } }
            .toMap()
    }

    /**
     * The words ([words]) that follow the `)` that closes the columns of the index [sql], one blank between two ("WHERE
     * deleted = 1", or nothing), or null where there is no such `)` or the text cannot be read. That `)` is the one that
     * matches the first `(`, which follows the table's name ([closing]): a WHERE can end in a `)` too ("WHERE (0)").
     */
    private fun afterColumns(sql: String): String? {
        val w = words(sql) ?: return null
        val close = closing(w, w.indexOf("(")) ?: return null
        return w.subList(close + 1, w.size).joinToString(" ")
    }

    /** Where in [w] the `)` is that matches the `(` at [open]; null where there is none. */
    private fun closing(w: List<String>, open: Int): Int? {
        if (open < 0) return null
        var depth = 0
        for (i in open until w.size) {
            if (w[i] == "(") depth++
            if (w[i] == ")" && --depth == 0) return i
        }
        return null
    }

    /**
     * [sql] in the words SQLite reads it in, without its blanks and comments: a name, a keyword or a number, a name in
     * quotes or a string with its quotes, or a sign ([SIGNS]) by itself. `<=`, `1.5` and `x'00'`, each one word to SQLite,
     * come in pieces. Null where a quote is not closed; where a word is a parameter, which starts with `$`, `?`, `@`, `:`
     * or `#`; and where any other character stands outside quotes and comments: a non-ASCII one, a control character other
     * than a tab or a line end, or one of `\`, `]`, `^`, `{` and `}`. SQLite reads U+FEFF as a blank where a word starts,
     * and any other non-ASCII character as part of a name. It never writes a parameter into the text it keeps for a plain
     * table or an index, and no text that andvari makes has any of the others outside quotes and comments.
     */
    private fun words(sql: String): List<String>? {
        val out = ArrayList<String>()
        var i = 0
        while (i < sql.length) {
            val ch = sql[i]
            if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') {
                i++
            } else if (sql.startsWith("--", i)) {
                i = sql.indexOf('\n', i).let { if (it < 0) sql.length else it }
            } else if (sql.startsWith("/*", i)) {
                i = sql.indexOf("*/", i + 2).let { if (it < 0) sql.length else it + 2 }
            } else if (ch == '\'' || ch == '"' || ch == '`' || ch == '[') {
                val close = if (ch == '[') ']' else ch
                var j = i + 1
                // A quote written twice inside is one quote of the text (not in a name in brackets).
                while (j < sql.length && !(sql[j] == close && (close == ']' || j + 1 >= sql.length || sql[j + 1] != close))) {
                    j += if (sql[j] == close) 2 else 1
                }
                if (j >= sql.length) return null
                out += sql.substring(i, j + 1)
                i = j + 1
            } else if (ch == '$' || ch == '?' || ch == '@' || ch == ':' || ch == '#') {
                // A parameter. SQLite never writes one into the text it keeps for a plain table or an index.
                return null
            } else if (inName(ch)) {
                var j = i
                while (j < sql.length && inName(sql[j])) j++
                out += sql.substring(i, j)
                i = j
            } else if (ch in SIGNS) {
                out += ch.toString()
                i++
            } else {
                // Any other character, a non-ASCII one for example. Nothing that andvari makes has one here.
                return null
            }
        }
        return out
    }

    /** Whether [words] reads [ch] as part of a name, a keyword or a number: an ASCII letter or digit, `_` or `$`. */
    private fun inName(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_' || ch == '$'

    /** The signs of SQLite's grammar that [words] gives one by one: all but the quotes, `[`, `]` and those that start a parameter. */
    private const val SIGNS = "!%&()*+,-./;<=>|~"

    /**
     * The tables that the table [sql] refers to: each name after a REFERENCES, without its quotes and in small letters
     * ([small]). Null where the text cannot be read, or a REFERENCES has nothing after it.
     */
    private fun refersTo(sql: String?): List<String>? {
        val w = words(sql ?: return null) ?: return null
        val out = ArrayList<String>()
        for ((i, word) in w.withIndex()) {
            if (small(word) != "references") continue
            out += small(unquoted(w.getOrNull(i + 1) ?: return null))
        }
        return out
    }

    /** The word [w] without its quotes, a quote written twice inside read as one. */
    private fun unquoted(w: String): String = when (val q = w.first()) {
        '\'', '"', '`' -> w.substring(1, w.length - 1).replace("$q$q", "$q")
        '[' -> w.substring(1, w.length - 1)
        else -> w
    }

    /**
     * Whether the index [sql] is a plain one: its text can be read ([words]), it is not UNIQUE, nothing follows its
     * columns, and each column is a name, with at most a COLLATE and an ASC or DESC after it. Such an index changes no
     * rule a row must meet, and runs nothing of its own when a row is written.
     */
    private fun plainIndex(sql: String): Boolean {
        if (firstTwo(sql) != listOf("CREATE", "INDEX")) return false
        val w = words(sql) ?: return false
        val open = w.indexOf("(")
        val close = closing(w, open) ?: return false
        if (close != w.size - 1) return false
        val columns = ArrayList<MutableList<String>>().apply { add(ArrayList()) }
        for (word in w.subList(open + 1, close)) if (word == ",") columns.add(ArrayList()) else columns.last().add(word)
        return columns.all { t ->
            var i = if (t.isNotEmpty() && isName(t[0])) 1 else return@all false
            if (i + 1 < t.size && small(t[i]) == "collate" && isName(t[i + 1])) i += 2
            if (i < t.size && (small(t[i]) == "asc" || small(t[i]) == "desc")) i++
            i == t.size
        }
    }

    /** Whether the word [w] is a name: in quotes for a name, or bare and not starting with a digit. */
    private fun isName(w: String): Boolean =
        w.first() == '"' || w.first() == '`' || w.first() == '[' || (inName(w.first()) && w.first() !in '0'..'9')

    /**
     * Whether the table [sql] ends at the `)` that closes its columns, and the start-up step reads those columns as SQLite
     * does. [name]: the table's name.
     *
     * Nothing but blanks may follow that `)`, the one that matches the first `(` ([closing]). SQLite keeps a table's options
     * there (WITHOUT ROWID, STRICT), which change how the table keeps and checks its rows, and no table of this baseline or
     * of a released one has one.
     *
     * The step ([BaselineCatchUp.partsOf]) splits the columns at commas outside parentheses and quotes, and keeps one
     * definition for each column's name. SQLite reads the text word by word. What the step compares must be what SQLite
     * uses, so the two readings must be the same: as many parts, in the same order, each of the same words ([words]); each
     * column under the same name for both; and no name twice, in any letter case.
     *
     * A rule of the table itself with no blank after its first word, as `CHECK(a < b)`, is a column for the step, named by
     * that first word (`CHECK(a`). Such a part passes only where the step reads the baseline's own text of the table [name]
     * with that name too (today only `CHECK(a` in `connections`). Any other is a rule that the baseline's table does not
     * have. It is refused here, in the words for such a database: the step would refuse it as a column that the baseline no
     * longer has, in words for a database of an earlier development build.
     */
    private fun readAlike(name: String, sql: String?): Boolean {
        val w = words(sql ?: return false) ?: return false
        val open = w.indexOf("(")
        val close = closing(w, open) ?: return false
        if (close != w.size - 1) return false
        val parts = ArrayList<MutableList<String>>().apply { add(ArrayList()) }
        var depth = 0
        for (word in w.subList(open + 1, close)) {
            if (word == "(") depth++
            if (word == ")") depth--
            if (word == "," && depth == 0) parts.add(ArrayList()) else parts.last().add(word)
        }
        val step = runCatching { BaselineCatchUp.partsOf(sql) }.getOrNull() ?: return false
        if (step.size != parts.size) return false
        val names = HashSet<String>()
        // The names that the step gives the columns in the baseline's own text of this table; none for a table of an earlier
        // release, which has no text in the baseline.
        val baseline = BaselineCatchUp.baselineTables.singleOrNull { it.name == name }?.columns?.keys.orEmpty()
        return step.zip(parts).all { (read, own) ->
            val (column, text) = read
            own.isNotEmpty() && words(text) == own &&
                (if (small(own[0]) in TABLE_RULES) column == null || column in baseline else column == unquoted(own[0])) &&
                (column == null || names.add(small(column)))
        }
    }

    /**
     * Whether the text [sql] of a table or an index holds no comment (two dashes, or a slash and a star) and no name in
     * brackets or backquotes, outside its strings and its names in double quotes. No table and no index that andvari makes,
     * or that a released version made, has one. So one with a name of andvari's, and an index on a table of andvari's, is
     * refused where its text holds one, and the readings that follow ([readAlike], [plainIndex]) never meet them.
     */
    private fun plainText(sql: String?): Boolean {
        val s = sql ?: return false
        var quote: Char? = null
        for ((i, ch) in s.withIndex()) {
            when {
                quote != null -> if (ch == quote) quote = null
                ch == '\'' || ch == '"' -> quote = ch
                ch == '[' || ch == '`' -> return false
                s.startsWith("--", i) || s.startsWith("/*", i) -> return false
            }
        }
        return true
    }

    /** The table the index [sql] is on: the word after ON, unquoted and in small letters. Null where there is none, or [sql] cannot be read. */
    private fun indexedTable(sql: String): String? {
        val w = words(sql) ?: return null
        val at = w.indexOfFirst { small(it) == "on" }
        return if (at < 0) null else w.getOrNull(at + 1)?.let { small(unquoted(it)) }
    }

    /**
     * Whether [e], a [MADE_BEFORE] table, is as [lets] asks: `escrow_legacy` word for word as its releases made it
     * ([ESCROW_LEGACY]), and any other one with no reference to a table, since its releases gave it none.
     */
    private fun asReleased(e: Entry): Boolean =
        if (e.name == "escrow_legacy") ESCROW_LEGACY.any { words(it) == words(e.sql ?: "") } else refersTo(e.sql)?.isEmpty() == true

    /**
     * Whether [e], an index with no SQL of its own, is the one SQLite makes for a UNIQUE or PRIMARY KEY: of a table of
     * [allowed], or of a table no build of andvari makes, which its own rule judges.
     */
    private fun madeForATable(e: Entry): Boolean {
        val number = e.name.removePrefix("sqlite_autoindex_${e.table}_")
        val on = small(e.table)
        return number != e.name && number.isNotEmpty() && number.all { it in '0'..'9' } &&
            ("table ${e.table} ${e.table}" in allowed || (on !in known && !on.startsWith("sqlite_")))
    }

    /** [s] with its ASCII capitals made small, as SQLite compares names; every other character stays as it is. */
    private fun small(s: String): String = buildString(s.length) { for (ch in s) append(if (ch in 'A'..'Z') ch + ('a' - 'A') else ch) }

    /** The first two words of [sql], in capitals; empty for no SQL. */
    private fun firstTwo(sql: String?): List<String> = sql?.trim()?.split(SPACES)?.take(2)?.map { it.uppercase() } ?: emptyList()

    /**
     * [s] with only its ASCII letters, digits and `_`, at most 64 of them: a refusal prints no other character of a name
     * that it found.
     */
    private fun plain(s: String): String =
        s.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }.take(64).ifEmpty { "(no plain name)" }

    /**
     * [c], just opened, with SQLite's `trusted_schema` off for as long as it is open. Where SQLite refuses the setting,
     * [c] is closed and the error thrown.
     */
    fun distrusted(c: Connection): Connection {
        try {
            c.createStatement().use { it.execute("PRAGMA trusted_schema=OFF") }
        } catch (e: SQLException) {
            runCatching { c.close() }
            throw e
        }
        return c
    }
}
