package io.silencelen.andvari.cli

import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.PrintStream
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    useOwnLogging()
    exitProcess(Cli.run(args.toList()))
}

/** The logging configuration that keeps standard output for the command alone (`andvari-cli-logback.xml`), unless the caller chose one. */
fun useOwnLogging() {
    if (System.getProperty(LOGBACK_CONFIGURATION) == null) System.setProperty(LOGBACK_CONFIGURATION, "andvari-cli-logback.xml")
}

private const val LOGBACK_CONFIGURATION = "logback.configurationFile"

/**
 * Parsed `--flag value` / `--flag=value` / `--switch` arguments, in the forms that `andvari setup` takes. A word that
 * starts with `--`, other than the value after a flag, is a flag or a switch only when it names one of [KNOWN], and else
 * stays a positional word, in its place. So an id that starts with `--` (about one random base64url id in 4,096) reaches
 * the command that reads it. [Positionals] takes such a word only where one of those ids goes, in the shape of one, and
 * refuses any other. A read of a name outside [KNOWN] is a fault in this tool, and throws; it never gives a null.
 */
class Args(argv: List<String>) {
    val flags = HashMap<String, MutableList<String>>()
    val switches = HashSet<String>()
    val positional = ArrayList<String>()

    init {
        var i = 0
        while (i < argv.size) {
            val a = argv[i]
            if (a.startsWith("--") && a.length > 2 && a.substring(2).substringBefore('=') in KNOWN) {
                val eq = a.indexOf('=')
                when {
                    eq > 0 -> flags.getOrPut(a.substring(2, eq)) { ArrayList() } += a.substring(eq + 1)
                    a.substring(2) in SWITCHES -> switches += a.substring(2)
                    i + 1 < argv.size -> { flags.getOrPut(a.substring(2)) { ArrayList() } += argv[i + 1]; i++ }
                    else -> throw CliError("$a needs a value", 2)
                }
            } else positional += a
            i++
        }
        for (k in flags.keys) if (k in SECRET_FLAGS) throw CliError("--$k: secrets are never taken on the command line; use --$k-file or the environment", 2)
    }

    fun opt(name: String): String? = flags[known(name)]?.lastOrNull()
    fun all(name: String): List<String> = flags[known(name)] ?: emptyList()
    fun has(name: String): Boolean = known(name) in switches
    fun pos(i: Int, what: String): String = positional.getOrNull(i) ?: throw CliError("missing $what", 2)

    /** Each flag's last value, as [Secrets] reads them. A read of a name outside [KNOWN] throws, as [opt]'s does. */
    val single: Map<String, String> get() = KnownOnly(flags.mapValues { it.value.last() })

    /** The map of [single]. Asking [get] or [containsKey] for a name outside [KNOWN] is a fault in this tool, and throws. */
    private class KnownOnly(private val m: Map<String, String>) : Map<String, String> by m {
        override fun get(key: String): String? = m[known(key)]
        override fun containsKey(key: String): Boolean = m.containsKey(known(key))
    }

    companion object {
        val SWITCHES = setOf("json", "yes", "help", "accept", "decline", "uncompared", "age-confirm", "operator-recovery", "i-understand", "dry-run", "cancel", "under-minimum-age", "check", "all")
        /** Flags that would put a secret in the process list or the shell history (design §12). */
        val SECRET_FLAGS = setOf("password", "new-password", "passphrase", "backup-passphrase", "totp", "kit", "seed", "code-secret", "mailbox-value")

        /** What [Secrets] reads, each also as `--<name>-file PATH` or `--<name>-env NAME` ([Secrets.read], [Secrets.given]). */
        val SECRET_SOURCES = setOf("password", "new-password", "totp", "code", "backup-passphrase", MailboxValue.NAME)

        /** The flags that take a value and that a command reads ([opt], [all]). Three of the [SWITCHES] are read with [opt] too. */
        val VALUE_FLAGS = setOf(
            // The global options (Cli.runWith, Ctx), the link (linkArg) and the password's file.
            "home", "origin", "connect", "email", "account", "trust-card", "device-name", "link-file", "password-file",
            // The commands' own (Commands, Restore).
            "name", "kit-out", "kit-file", "account-id", "move-to", "recovery-fp", "confirm", "confirm-email", "file", "id",
            "share", "hours", "kind", "role", "code", "days", "items", "bytes", "vaults", "links", "new-password-file",
            "new-password-env", "reason", "out", "sealed-file", "since", "type", "user", "after", "to-user", "to-key", "backup",
        )

        /** Every name that is an option, the refused [SECRET_FLAGS] too. `--NAME` with any other name is a positional word. */
        val KNOWN: Set<String> = SWITCHES + SECRET_FLAGS + VALUE_FLAGS + SECRET_SOURCES.flatMap { listOf("$it-file", "$it-env") }

        /** [name], where [KNOWN] has it. A read of any other name is a fault in this tool, never the person's, and throws. */
        internal fun known(name: String): String {
            check(name in KNOWN) { "a fault in andvari-cli, not in what you typed: its own list of options (Args.KNOWN) has no --$name" }
            return name
        }
    }
}

/**
 * How many positional words each command reads, its own included: the `pos`, `positional`, `linkArg`, `vaultArg` and
 * `contactArg` reads of [Commands.dispatch] and of what it calls. Two kinds of word stop a command here, with exit 2,
 * before the home is opened or locked and before anything is written or sent ([Cli.runWith]): a word that starts with
 * `--` and names no option ([Args] keeps it a positional word), unless it stands where one of the three commands in
 * [ID_SLOTS] takes an id and has the shape of one; and a word past the most that the command reads ([most]). A refusal
 * says back no word that was typed, except the command's own words where this table knows them ([own]).
 */
internal object Positionals {
    /** The commands that read no word after their own. */
    private val ALONE = setOf(
        "sign-up", "sign-in", "upgrade-sign-in", "sign-out", "whoami", "forget-server", "forget-earlier-account", "sync",
        "contacts", "restore", "seed", "check",
    )

    /** The commands of one word that read more words than their own, with the reads each rests on. */
    private val ONE_WORD = mapOf(
        // A link, as a word or as `-`, unless --link-file gives it (linkArg). For link-device, also the word show.
        "enrol" to 2, "link-device" to 2,
        // share V CONTACT (vaultArg, contactArg).
        "share" to 3,
    )

    /**
     * The commands whose second word says what they do, each with every second word that it takes in [Commands] (the
     * operator's enrol included). With one of those a command reads 2 words in all, unless [MOST] names more or [most]
     * counts the text of a hand-over. After any other second word nothing is counted: the command gives its own answer.
     */
    private val TWO_WORDS = mapOf(
        "operator" to setOf(
            "enrol", "accounts", "status", "audit", "policy", "recovery-requests", "disable", "enable", "delete", "devices",
            "revoke-device", "quota", "escrow", "hand-over", "fulfil",
        ),
        "card" to setOf("show", "sign", "rotation", "follow"),
        "link" to setOf("create", "list", "revoke", "open", "answers", "code", "compare"),
        "vault" to setOf(
            "list", "create", "add", "role", "remove", "leave", "delete", "send-deletion", "keep", "restore", "offer", "cancel",
            "accept", "incoming",
        ),
        "item" to setOf("list", "get", "put", "delete"),
        "recover" to setOf("kit", "assist"),
        "recovery" to setOf("show", "operator", "private"),
        "recovery-requests" to setOf("list", "veto"),
        "account" to setOf(
            "password", "identity-step", "kit", "devices", "revoke-device", "require-link", "delete", "quota", "signing-key",
            "operator-accept",
        ),
    )

    /** The most words that a sub-command of [TWO_WORDS] reads, where that is more than 2. For the hand-over, see [most]. */
    private val MOST = mapOf(
        // A link, as a word or as `-`, unless --link-file gives it (linkArg).
        "operator enrol" to 3, "link open" to 3,
        // link revoke ID (pos); link code CONTACT and link compare CONTACT (contactArg).
        "link revoke" to 3, "link code" to 3, "link compare" to 3,
        // vault create NAME, and V for the others (pos, vaultArg); a CONTACT too for add, role, remove and offer; a ROLE for role.
        "vault create" to 3, "vault add" to 4, "vault role" to 5, "vault remove" to 4, "vault leave" to 3, "vault delete" to 3,
        "vault send-deletion" to 3, "vault keep" to 3, "vault restore" to 3, "vault offer" to 4, "vault cancel" to 3,
        "vault accept" to 3, "vault incoming" to 3,
        // item: V for each (vaultArg), and the item ID for get and delete (pos).
        "item list" to 3, "item get" to 4, "item put" to 3, "item delete" to 4,
        // recovery-requests veto ID (pos).
        "recovery-requests veto" to 3,
        // account revoke-device ID, account require-link on or off (pos).
        "account revoke-device" to 3, "account require-link" to 3,
        // operator policy show or set (positional), and the account E or the ID of the others (pos).
        "operator policy" to 3, "operator disable" to 3, "operator enable" to 3, "operator delete" to 3, "operator devices" to 3,
        "operator revoke-device" to 3, "operator quota" to 3, "operator escrow" to 3, "operator fulfil" to 3,
    )

    /**
     * The three commands that take an id which can start with `--`, each with the index of that id among its words: 16
     * bytes in base64url, 22 characters, made by a server (a recovery request's) or by a device (a link's). About one in
     * 4,096 starts with `--`. A `--` word that names no option is taken there only in that shape ([refusal]).
     */
    private val ID_SLOTS = mapOf(
        listOf("operator", "fulfil") to 2,
        listOf("recovery-requests", "veto") to 2,
        listOf("link", "revoke") to 2,
    )

    /**
     * The most positional words that the command of [a] reads, its own included. Null where nothing is counted: for a
     * first word that [Commands.dispatch] does not know, and for a second word that [TWO_WORDS] does not have for its
     * command. [Commands] has its own answer to both.
     */
    fun most(a: Args): Int? {
        val p = a.positional
        val first = p.firstOrNull() ?: return null
        if (first in ALONE) return 1
        ONE_WORD[first]?.let { return it }
        val subs = TWO_WORDS[first] ?: return null
        val second = p.getOrNull(1) ?: return 1
        if (second !in subs) return null
        // operator hand-over: TEXT is the third word unless --accept=TEXT gives it. Without --accept the command reads no
        // TEXT, and its own answer says that --accept is missing.
        if (first == "operator" && second == "hand-over") return if (a.opt("accept") == null) 3 else 2
        return MOST["$first $second"] ?: 2
    }

    /**
     * The refusal (exit 2) of a word that starts with `--` and names no option, unless it stands where an id goes and has
     * the shape of one ([ID_SLOTS]); else of the words past the most that the command of [a] reads ([most]), or null.
     */
    fun refusal(a: Args): CliError? {
        val p = a.positional
        val slot = ID_SLOTS[p.take(2)]?.takeIf { it < p.size && io.silencelen.andvari.core.trust.TrustGrammar.isB64_16(p[it]) }
        // Neither refusal says back a word that was typed, except the command's own words where this table knows them
        // ([own]): any other word can be a link or a secret. A lone `--` is a word like any other.
        if (p.indices.any { it != slot && p[it].startsWith("--") && p[it].length > 2 }) {
            return CliError("unknown option: check the words that start with --. Nothing was sent or changed (andvari-cli --help)", 2)
        }
        val most = most(a) ?: return null
        if (p.size <= most) return null
        return CliError("too many words after `${own(p).joinToString(" ")}`. Nothing was sent or changed (andvari-cli --help)", 2)
    }

    /** The command's own words that this table knows: its first word, and its second where that is one of [TWO_WORDS]'s. */
    private fun own(p: List<String>): List<String> {
        val first = p.firstOrNull() ?: return emptyList()
        if (first in ALONE || first in ONE_WORD) return listOf(first)
        val subs = TWO_WORDS[first] ?: return emptyList()
        val second = p.getOrNull(1)
        return if (second != null && second in subs) listOf(first, second) else listOf(first)
    }
}

/**
 * `andvari-cli`: the headless client (design §9.5, §12, §14.1). Global options, before or after the command:
 *   --home DIR             this device's state (default $ANDVARI_CLI_HOME or ~/.andvari-cli)
 *   --origin URL           the instance (its identity: card checks, links, the Host header)
 *   --connect URL          accepted only when it is the origin's own address (R11; any other address is refused)
 *   --email E              the account (default: the one this device last used at the origin)
 *   --trust-card HASH      the Trust Gate for scripts: the card 0 hash you expect (never a silent first trust)
 *   --link-file PATH / -   a link from a file or standard input, never the process list (a positional link still works)
 *   --password-file PATH / $ANDVARI_PASSWORD   the master password (never an argument)
 */
object Cli {
    val HELP = """
        |usage: andvari-cli [global options] <command> ...
        |
        |  operator enrol <setup-link> --email E [--name N] [--kit-out FILE]   the operator account; signs card 0
        |  enrol <link> --email E [--name N] [--kit-out FILE]                  register through an enrol or register link
        |
        |  Every <link> (operator enrol, enrol, link open, link-device) may be given as --link-file PATH (preferred), or as -
        |  to read it from standard input. A link typed as an argument is visible to every user of this host in the process
        |  list while the command runs. Without --origin, a command that takes a link uses the origin the link names.
        |
        |  --connect URL is accepted only when it is the origin's own address. This tool cannot name the origin on a
        |  connection to another address (the server would be told the wrong name), so any other --connect is refused and
        |  nothing is sent. Connect by the origin's own name instead, or add a hosts entry that points the origin's host
        |  name at the loopback address where the origin is served.
        |
        |  sign-up --email E [--name N] [--age-confirm] [--kit-out FILE]        public sign-up (the emailed code: --code-file / ${'$'}ANDVARI_SIGNUP_CODE / prompt)
        |  sign-in | sign-out | whoami | sync
        |  upgrade-sign-in [--email E]                                          once, for an account still on the old sign-in: moves it to the new one; the old recovery kit stops working
        |  account identity-step [--email E]                                    once, for an operator account made before this version: takes its identity step
        |  recover kit --kit-file FILE|- [--email E] --kit-out NEW-KIT          a lost master password: the kit (never an argument), a new password, a new kit
        |  recover assist --email E [--trust-card H]                             ask the operator for help (prints the request code; the emailed code: --code-file / ${'$'}ANDVARI_RECOVERY_CODE)
        |                 [--mailbox-value-file F]                               a value from a mail about a request you did not make (or ${'$'}ANDVARI_MAILBOX_VALUE; asked at a terminal)
        |  recover assist [--account-id ID] [--kit-out NEW-KIT] | --cancel     later runs: where it stands; then confirm the account, a new password, a new kit
        |  recovery-requests [veto ID] | recovery [show|operator --i-understand|private]   a signed-in account: cancel a request; its recovery posture
        |  account password                                                     a new master password (the new one: --new-password-file / ${'$'}ANDVARI_NEW_PASSWORD / prompt)
        |  account kit [--kit-out NEW-KIT]                                      a new recovery kit; the old one stops working
        |  account devices | account revoke-device ID                           your devices; revoke any but this one
        |  account require-link on|off                                          "new devices must be linked"
        |  account quota                                                        used and limit of each meter, from a fresh sync
        |  account delete [--confirm-email E] | account delete --check          the plan and blockers first, then the typed address
        |                                                                       (--confirm-email without a terminal); --check after "cannot tell yet"
        |  forget-server --yes                                            the only way on after a fork: deletes everything kept for the server
        |  forget-earlier-account --email E [--yes]                       after a refusal of a remade account: says what goes; --yes forgets it
        |  card show | card sign --name N | --move-to ORIGIN | --recovery-fp HEX     one change per card, as the desktop signs it
        |  card sign --recovery-fp none [--confirm "REMOVE RECOVERY KEY"]       removes the recovery key; said first, typed confirmation
        |  card rotation --file F [--recovery-fp HEX]                           a change of recovery key: recovery-cli rotate's statement,
        |                                                                       checked before the password, then uploaded with its card
        |  card follow [--yes]                                                  follow a move the operator signed (records and session move)
        |  link create [--kind connect|register] [--hours H] [--share VAULT[:ROLE]]... [--name N] | link list | link revoke ID
        |  link open <url> [--name N] | link answers | link code CONTACT | link compare CONTACT [--code DIGITS] | contacts
        |    --name N: the name your account goes by in its links, kept on this device; needed where the account was not
        |    made here (this tool never reads it from the server), asked for at a terminal
        |  vault list | create NAME | add V CONTACT [--role writer|reader] [--uncompared] | role V M ROLE | remove V M
        |        leave V | delete V | restore V | offer V TO [--days N] | cancel V | accept V | incoming V --accept [--uncompared]|--decline
        |        send-deletion V | keep V                                      a vault's deletion that got no answer waits: send it now, or keep the vault
        |    --uncompared: add, or accept a vault from, a person whose codes you haven't compared. Compare them first: link compare CONTACT
        |  share V CONTACT [--role R]                                            the same as vault add
        |  item list V [--json] | item get V ID | item put V [--id ID] [--file F] (JSON on stdin) | item delete V ID
        |  link-device show [--code DIGITS] | link-device <url>                 the device-link flow, both roles
        |  restore --backup FILE [--vaults personal|all] [--dry-run]            spec 07 §3 (passphrase: --backup-passphrase-file / ${'$'}ANDVARI_BACKUP_PASSPHRASE)
        |                                                                       checks the account's space first: short, it does not start
        |                                                                       (exit 4, [account_short_of_space]; --json: {error, short})
        |  operator accounts | status | audit [--type T] [--user E] [--since MS] [--after ID] [--all] | policy [set --file F] (JSON both ways)
        |           (audit: one page of the newest 500 rows; when older rows exist it says so and gives --after <id>;
        |           --all follows the pages, at most 20 of them)
        |           recovery-requests | disable E [--reason R] | enable E | delete E [--under-minimum-age]
        |           (delete: an account disabled for 30 days; --under-minimum-age lifts the 30 days for a disabled account,
        |           and the server's audit row records reason=under_minimum_age)
        |           devices E | revoke-device ID | quota E [--bytes N] [--items N] [--vaults N] [--links N]
        |           escrow E --out FILE | fulfil REQUEST --sealed-file FILE
        |           hand-over --to-user ID --to-key KEY --accept TEXT [--confirm "HAND OVER <first 8 of ID>"]
        |           (the next card names that account as the operator; all three come from its own device: ID and KEY from account signing-key, TEXT from account operator-accept)
        |  account signing-key                                                  this account's user id and signing key, for a hand-over
        |  account operator-accept                                              this account's signed acceptance of becoming this server's operator at its next card, for the current operator's hand-over --accept
        |  seed [--items N] | check [--items N]                                  the demo accounts (design §9.5 R11)
        |
        |  --json: the command's list or state as ONE JSON document on standard output, nothing else there; every other
        |  line on standard error; the exit codes as without it (0 done, 1 refused, 2 usage, 3 the server's answer: too
        |  large, a row this device will not show, or a password-hashing cost it will not derive at [server_kdf_refused];
        |  4 short of space; 5 too many wrong passwords for the account: wait the time the message names, then try again,
        |  [too_many_wrong_passwords], or two-step codes where one was sent [too_many_wrong_codes]; the tool never tries
        |  again by itself; 6 the account's keys on the server are not the
        |  ones this run knows, so no proof of the password was made or sent: run the command again
        |  [server_keys_not_known_here]; 7 the server refused a proof the password made here [proof_refused_by_server];
        |  8 another andvari-cli command was running in this home for the whole wait, 10 seconds unless
        |  ${'$'}ANDVARI_CLI_LOCK_WAIT_MS names another (at most 60000): nothing was sent or changed, run it again [home_busy];
        |  9 done, but andvari-cli couldn't save this device's newer version of an item as a copy, so that version was
        |  removed from this device; a failed command keeps its own code).
        |  One command at a time changes a home: every command holds it while it runs, and a lock left by a process
        |  that died does not block.
        |  On a failure standard output is empty. A list is an array, a state an object; absent values are null:
        |    whoami          {origin, account, server: {name, kind, cardSeq, pinnedThrough} | null, state}
        |    card show       {origin, name, kind, instanceId, card0Hash, cardSeq, cardHash, operator, operatorKey, recoveryFp, pinnedVia}
        |    sync            {vaults}
        |    contacts        [{userId, label, compared, code}]          (code: the comparison code, null when not current here)
        |    vault list      [{vaultId, name, kind: personal|shared, log, owner, members, headSeq}]
        |    item list V     [{itemId, doc}]                             (the items themselves, secrets included: that is its purpose)
        |    link list       [{linkId, kind, shares}]                    (never a link: a link is a capability)
        |    link answers    [{outcome: connected|key_changed|deferred|ignored, userId, label, code, linkId, reason}]
        |    account delete --check   {origin, account, state: exists}    (cannot tell: nothing on standard output, exit 1)
        |    recovery-requests veto ID   {requestId, state: vetoed}
        |    recovery-requests   {offered, requests: [{requestId, state, createdAt, verifiedAt, holdEndsAt, platform}]}
        |    recovery show   {posture, recorded, fp, operatorOffered}
        |    account devices, operator devices E   [{deviceId, platform, name, clientVersion, createdAt, lastSeenAt, live, how, linkedFrom?, current}]
        |    operator accounts | status     the server's own JSON rows
        |    operator audit  {rows: [the server's own rows], more, after}   (more: older rows exist; after: the --after for them, else null)
        |    operator recovery-requests   [{requestId, userId, email, rPub, platform, createdAt, verifiedAt, holdEndsAt,
        |                                   state: holding|awaiting_operator|ready|null, rKem}]
        |                    (never a request code, never the server's account ID: what you check comes from the person)
        |  (The rows marked as the server's own may leave out a field at its default, as linkedFrom?.)
        |    restore         {exportedAt, origin, vaults: [{vaultId, name, type, items, chosen}], attachments, attachmentsOverCap,
        |                     undecryptable, restored: {items, vaults, refused, attachmentsCarried, attachmentsStripped} | null}
        |                    (restored: null on --dry-run; the preview's lines go to standard error)
        |    operator policy     always JSON, with or without --json
        """.trimMargin()

    /** [clock] is the wall clock; a test passes its server's test clock. */
    fun run(
        argv: List<String>, out: PrintStream = Term.standardOutput(), env: (String) -> String? = System::getenv, stdin: () -> String? = { readlnOrNull() },
        clock: () -> Long = System::currentTimeMillis,
    ): Int = runWith(argv, out, env, stdin, clock, http = null)

    /** [run] over the HTTP client [http] makes instead of the tool's own: a test that dials a listener of its own. */
    internal fun runWith(
        argv: List<String>, out: PrintStream, env: (String) -> String?, stdin: () -> String?, clock: () -> Long,
        http: (() -> io.ktor.client.HttpClient)?,
        crypto: ((io.silencelen.andvari.core.crypto.CryptoProvider) -> io.silencelen.andvari.core.crypto.CryptoProvider)? = null,
        /** A test's console ([Ctx.console]); null in the tool itself. */
        console: ((String) -> Unit)? = null,
        /** A test's view of what the local proof of a re-authentication answered ([Ctx.proof]); null in the tool itself. */
        proof: ((io.silencelen.andvari.core.client.account.ReauthKey) -> io.silencelen.andvari.core.client.account.ReauthKey)? = null,
    ): Int {
        var ctx: Ctx? = null
        // An answer the engine refused as too large in this run: whatever the command made of it, that is the fault.
        fun tooLarge(): CliError? = ctx?.hostIfBuilt?.answersTooLarge?.firstOrNull()?.let { (origin, route) -> serverAnswerError(origin, route) }
        // An answer naming a hashing cost outside the fence, which the engine never saw: whatever the command made of it.
        fun costRefused(): CliError? = ctx?.hostIfBuilt?.servedCostsRefused?.firstOrNull()?.let { (origin, p) -> servedCostError(origin, p) }
        val debug = env("ANDVARI_CLI_DEBUG") == "1"
        // Held from before the command reads anything of its home until it ends, whatever way it ends ([HomeLock]).
        var lock: HomeLock? = null
        return try {
            val a = Args(argv)
            if (a.has("help") || a.positional.isEmpty()) {
                HELP.lines().forEach(Term(out)::say); if (a.positional.isEmpty() && !a.has("help")) 2 else 0
            } else {
                // A word that starts with "--" and names no option ([Args] keeps it positional), unless it has the shape of
                // an id where one goes, or a word past the most that the command reads, stops the command here with exit 2,
                // before the home is opened or locked and anything is written or sent ([Positionals]). The help comes first.
                Positionals.refusal(a)?.let { throw it }
                val homeDir = File(a.opt("home") ?: env("ANDVARI_CLI_HOME") ?: (System.getProperty("user.home") + "/.andvari-cli"))
                val dials = a.positional.first() !in DIALS_NOTHING
                // A home that is not there yet is made only once its key file is known not to be a link, so that refusal
                // leaves nothing made: no home folder, no key folder, no file. An existing home keeps the order below.
                if (dials && !java.nio.file.Files.exists(homeDir.toPath())) MachineKey.refuseLink(MachineKey.place(env))
                val home = CliHome(homeDir, env)
                // The key folder is judged as the home is before anything is sent or written, by every command that may
                // send. `whoami` dials nothing; the key it may open is judged at that open, as every open is.
                if (dials) home.keyPlaceReady()
                val wait = HomeLock.waitMs(env)
                lock = HomeLock.take(home.dir, wait) ?: throw homeBusyError(home.dir, wait)
                val c = Ctx(a, home, out, env, stdin, clock, http, crypto, console, proof).also { ctx = it }
                // A newer version this device held, removed during the command and said, keeps the run from ending 0.
                val code = exitAfterHeldCopies(runBlocking { Commands(c).dispatch() }, c.versionRemoved)
                // A proof of the password this run refused because the server's keys are not the ones it knows: the
                // command did not do what it was asked, whatever it made of that.
                // A cost outside the fence in this run's answers keeps its own words and code ahead of it.
                ctx?.hostIfBuilt?.proofFault()?.let { val f = tooLarge() ?: costRefused() ?: it; report(f); return f.code }
                // The command finished without what it was sent; say so, without failing it.
                (tooLarge() ?: costRefused())?.let { Term.note("andvari-cli: note [${it.key}]: the command finished, but ${it.message}") }
                // A refresh in this run that got no answer, or was not sent: said, without failing a command that finished.
                ctx?.hostIfBuilt?.refreshFault()?.let { Term.note("andvari-cli: note [${it.key}]: the command finished, but ${it.message}") }
                code
            }
        } catch (e: CliError) {
            // Spec 01 §7: a proof refused here for keys this run does not know is said as what it is. (A proof the server
            // refused is the engine's own result, and the command says it.) A cost outside the fence in this run's answers
            // (the keys read again included) is the server's answer at fault, and keeps its own code ahead of it.
            // A refresh in this run that got no answer, or that was not sent because no try was left, is why a request failed.
            val fault = tooLarge() ?: costRefused() ?: ctx?.hostIfBuilt?.proofFault() ?: ctx?.hostIfBuilt?.refreshFault()
            if (fault != null) {
                report(fault)
                if (debug) Term.note("andvari-cli: (what the command said: ${e.message})")
                fault.code
            } else {
                report(e)
                e.code
            }
        } catch (e: Exception) {
            val fault = tooLarge() ?: costRefused() ?: ctx?.hostIfBuilt?.refreshFault()
            if (fault != null) report(fault)
            // Never a stack trace for the person: what stopped, and where the details are.
            else Term.note("andvari-cli: the command stopped on an unexpected error (${e::class.simpleName}: ${e.message}). " +
                "Run it again with ANDVARI_CLI_DEBUG=1 to see the details")
            if (debug) Term.trace(e)
            fault?.code ?: 1
        } finally {
            lock?.close()
        }
    }

    /** The commands that never send a request (nor make the key): their key folder is judged only when they open a key. */
    private val DIALS_NOTHING = setOf("whoami")

    /** A stopped command on standard error: `andvari-cli: <message>`, with the message key when it has one. */
    private fun report(e: CliError) {
        Term.note("andvari-cli${e.key?.let { " [$it]" } ?: ""}: ${e.lines.firstOrNull() ?: e.message}")
        e.lines.drop(1).forEach(Term::note)
    }
}
