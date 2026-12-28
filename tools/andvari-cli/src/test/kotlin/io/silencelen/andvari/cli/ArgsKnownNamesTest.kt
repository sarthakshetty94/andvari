package io.silencelen.andvari.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The names that the parser knows, without a server. Each flag that would put a secret in the process list is refused:
 * followed by its value, with an equals sign, and as the last word. Every name that a command reads is known, and is
 * taken as an option. A read of a name that is not listed is a fault in the tool, and throws.
 */
class ArgsKnownNamesTest {
    /** The nine flags that would put a secret in the process list or the shell history (design §12), written out. */
    private val secrets = listOf("password", "new-password", "passphrase", "backup-passphrase", "totp", "kit", "seed", "code-secret", "mailbox-value")

    /** The flags that take a value and that a command reads, by the name it reads them with. */
    private val values = listOf(
        "home", "origin", "connect", "email", "account", "trust-card", "device-name", "link-file", "password-file",
        "name", "kit-out", "kit-file", "account-id", "move-to", "recovery-fp", "confirm", "confirm-email", "file", "id",
        "share", "hours", "kind", "role", "code", "days", "items", "bytes", "vaults", "links", "new-password-file",
        "new-password-env", "reason", "out", "sealed-file", "since", "type", "user", "after", "to-user", "to-key", "backup",
    )

    /** The switches; three of them are also read as a value when written `--NAME=VALUE`. */
    private val switches = listOf(
        "json", "yes", "help", "accept", "decline", "uncompared", "age-confirm", "operator-recovery", "i-understand", "dry-run",
        "cancel", "under-minimum-age", "check", "all",
    )

    /** The secrets read from `--NAME-file` or `--NAME-env`. */
    private val sources = listOf("password", "new-password", "totp", "code", "backup-passphrase", "mailbox-value")

    private fun refused(vararg argv: String): CliError = assertFailsWith<CliError>("refused: ${argv.joinToString(" ")}") { Args(argv.toList()) }

    @Test fun everySecretFlagFollowedByItsValueIsRefusedAsASecret() {
        for (name in secrets) {
            val e = refused("sign-in", "--$name", "hunter2")
            assertEquals("--$name: secrets are never taken on the command line; use --$name-file or the environment", e.message)
            assertEquals(2, e.code, name)
        }
    }

    @Test fun everySecretFlagWithItsValueAfterAnEqualsSignIsRefusedAsASecret() {
        for (name in secrets) {
            val e = refused("sign-in", "--$name=hunter2")
            assertEquals("--$name: secrets are never taken on the command line; use --$name-file or the environment", e.message)
            assertEquals(2, e.code, name)
        }
    }

    @Test fun everySecretFlagAsTheLastWordIsRefusedAsNeedingAValue() {
        for (name in secrets) {
            val e = refused("sign-in", "--$name")
            assertEquals("--$name needs a value", e.message)
            assertEquals(2, e.code, name)
        }
    }

    @Test fun aReadOfAnOptionNameTheToolDoesNotListFailsLoudly() {
        val a = Args(listOf("sync", "--email", "me@example.org"))
        val read = runCatching { a.opt("no-such-option") }.exceptionOrNull()
        assertTrue(read is IllegalStateException, "a read of an unlisted name is a fault in the tool, never a silent null: $read")
        assertTrue(runCatching { a.all("no-such-option") }.exceptionOrNull() is IllegalStateException, "the same for all")
        assertTrue(runCatching { a.has("no-such-option") }.exceptionOrNull() is IllegalStateException, "the same for has")
        assertTrue(runCatching { a.single["no-such-option"] }.exceptionOrNull() is IllegalStateException, "the same for single")
        assertEquals("me@example.org", a.opt("email"), "a listed name gives its value")
    }

    @Test fun everyNameACommandReadsIsKnownToTheParserAndTakenAsBefore() {
        for (name in values) {
            val a = Args(listOf("sync", "--$name", "v"))
            assertEquals(listOf("sync"), a.positional, "--$name takes the word after it")
            assertEquals("v", a.opt(name), name)
            assertEquals(listOf("v"), a.all(name), name)
        }
        for (name in switches) {
            val a = Args(listOf("sync", "--$name"))
            assertEquals(listOf("sync"), a.positional, "--$name is a switch")
            assertTrue(a.has(name), name)
        }
        for (name in listOf("accept", "age-confirm", "under-minimum-age")) assertEquals("v", Args(listOf("sync", "--$name=v")).opt(name), name)
        for (name in sources) for (end in listOf("-file", "-env")) {
            assertEquals("v", Args(listOf("sync", "--$name$end", "v")).single["$name$end"], "$name$end")
        }
    }
}
