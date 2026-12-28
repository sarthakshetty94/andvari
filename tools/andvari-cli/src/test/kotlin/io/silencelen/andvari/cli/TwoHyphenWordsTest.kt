package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Words that start with two hyphens, over the real server. Of random ids in base64url, about one in 4,096 starts with
 * "--". Given as the id that operator fulfil, recovery-requests veto or link revoke reads, it reaches the request that
 * names it, wherever it stands among the options. Any other "--NAME" that names no option, and is not the value of one,
 * is refused with exit 2 before anything is sent, unless --help asks for the help. The refusals of the parser say back
 * no typed word, except the names of the tool's own commands and options.
 */
class TwoHyphenWordsTest {
    @get:org.junit.Rule val timeLimit = childProcessTimeLimit()
    private val crypto = createCryptoProvider()
    private val recoverySeed = crypto.randomBytes(32)
    private val newPw = "recovered by the operator 4711"
    private val email = "alice@example.org"
    private fun pw(p: String): (String) -> String? = { if (it == "ANDVARI_PASSWORD") p else null }

    /** The operator, and alice, who has operator recovery on and is signed in on another device. */
    private fun world(s: TestServer): Pair<CliWorld, File> {
        val w = CliWorld(s)
        val alice = w.account(email)
        assertTrue(w.onceTheOfferComes(alice, "recovery", "operator", "--i-understand").ok().contains("recovery: operator"))
        return w to alice
    }

    /** The account holder cancels a request by its id. No request has [ID], so the server may answer it as unknown: the claim is the path. */
    @Test fun aRequestIdThatStartsWithTwoHyphensReachesTheCancelOfTheRequest() {
        TestServer(extraSetup = TestRecoveryKey(crypto, recoverySeed).setup).use { s ->
            val (w, alice) = world(s)
            val mark = s.record.mark()
            val r = w.onceTheOfferComes(alice, "recovery-requests", "veto", ID)
            val record = s.record.text(since = mark)
            assertTrue(record.contains("/api/v1/recovery/requests/$ID/veto"), "the cancel names the id in its path\n${r.out}${r.err}$record")
        }
    }

    /** The maker revokes a link by its id. No link has [ID], so the server may answer it as unknown: the claim is the path. */
    @Test fun aLinkIdThatStartsWithTwoHyphensReachesTheRevokeOfTheLink() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val mark = s.record.mark()
            val r = w.run(me, "link", "revoke", ID)
            val record = s.record.text(since = mark)
            assertTrue(record.contains("DELETE /api/v1/links/$ID"), "the revoke names the id in its path\n${r.out}${r.err}$record")
        }
    }

    /** What the operator holds for alice's request past its hold: the request's own id, and an answer sealed for [ID]. */
    private class Answered(val w: CliWorld, val requestId: String, val sealed: File)

    /**
     * Alice asks for help on one more device, as in [AssistedCommitTest]; past the hold, the operator runs recovery-cli
     * assist with `--request` [ID]. The request code binds the request key, never the id, so the answer is made, and it
     * names [ID].
     */
    private fun answeredFor(s: TestServer): Answered {
        val (w, _) = world(s)
        val accountId = accountIdOf(w.kit(email).readLines().first())
        val d = File(w.tmp, "d")
        val seen = Steps.mailCount(s, email, "recovery_request_code")
        val asked = w.run(d, "recover", "assist", "--email", email, "--trust-card", w.card0, env = pw(newPw),
            stdin = { Steps.awaitCode(s, email, "recovery_request_code", seen) })
        assertEquals(0, asked.code, asked.out + asked.err)
        val requestCode = asked.out.substringAfter("request code: ").substringBefore("   ").trim()
        s.advance(7 * 86_400_000L + 60_000)
        val row = w.run(w.op, "operator", "recovery-requests").ok().lines().first { it.contains(" for $email ") }
        val words = row.split(' ', '\t').filter { it.isNotEmpty() }
        val userId = words[words.indexOf("user") + 1]
        val escrow = File(w.tmp, "escrow-d.json")
        w.run(w.op, "operator", "escrow", email, "--out", escrow.path).ok()
        val instanceId = s.setup["instanceId"]!!.toString().trim('"')
        val assistOut = s.recoveryCli(
            listOf("assist", "--instance", instanceId, "--request", ID, "--request-key", words[words.indexOf("key") + 1], "--request-code", requestCode,
                "--email", email, "--user", userId, "--identity-fp", accountId, "--identity-file", escrow.path),
            Bytes.toB64(recoverySeed) + "\n" + "RECOVER ${userId.take(8)}\n",
        )
        assertTrue(assistOut.lines().last { it.isNotBlank() }.startsWith("andvari-answer:4:$ID:"), "the answer names the id: $assistOut")
        return Answered(w, words[0], File(w.tmp, "answer-d.txt").apply { writeText(assistOut) })
    }

    /**
     * The operator uploads the answer, with the request id before --sealed-file ([first]) or after it. The list that the
     * operator's device reads names the request as [ID], as a server that names another id would ([LyingProxy] stands in
     * for one). The fulfil checks the sealed file against that row before it sends the answer, so the request that it
     * sends shows that --sealed-file kept its file. The server may answer [ID] as unknown: the claim is the path.
     */
    private fun fulfilled(first: Boolean) {
        TestServer(extraSetup = TestRecoveryKey(crypto, recoverySeed).setup).use { s ->
            LyingProxy(s).use { p ->
                val x = answeredFor(s)
                p.lie = mapOf(WireRoute.ADMIN_RECOVERY_REQUESTS to { e: JsonElement -> swapped(e, x.requestId, ID) })
                val words = if (first) arrayOf("operator", "fulfil", ID, "--sealed-file", x.sealed.path)
                    else arrayOf("operator", "fulfil", "--sealed-file", x.sealed.path, ID)
                val mark = s.record.mark()
                val r = x.w.run(x.w.op, *words, dial = p.address)
                p.lie = emptyMap()
                val record = s.record.text(since = mark)
                assertTrue(record.contains("/api/v1/admin/recovery-requests/$ID/fulfil"), "the fulfil names the id in its path\n${r.out}${r.err}$record")
                assertFalse(r.err.contains("--sealed-file"), "no error names --sealed-file: ${r.err}")
            }
        }
    }

    @Test fun anOperatorFulfilWithTheRequestIdBeforeTheSealedFileReachesTheFulfilOfThatRequest() = fulfilled(first = true)

    @Test fun anOperatorFulfilWithTheRequestIdAfterTheSealedFileReachesTheFulfilOfThatRequest() = fulfilled(first = false)

    /** A note in [home]'s personal vault; its id, as `item put` printed it. */
    private fun keptNote(w: CliWorld, home: File): String =
        w.run(home, "item", "put", "personal", stdin = CliRun.lines("""{"type":"note","name":"Kept","notes":"n"}""")).ok()
            .lines().first { it.startsWith("stored ") }.removePrefix("stored ").substringBefore(' ')

    /**
     * An unknown option after the item id. The command is refused with exit 2 before anything is sent, and the item stays.
     * The same holds with the earlier parser, which took the word for a flag without a value; this one refuses it as a
     * word that starts with "--" and names no option.
     */
    @Test fun anItemDeleteWithAnUnknownOptionAfterTheItemIdIsRefusedAndSendsNothing() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val id = keptNote(w, me)
            val before = s.record.mark()
            val r = w.run(me, "item", "delete", "personal", id, "--dry-rnu")
            assertEquals(2, r.code, r.out + r.err)
            assertEquals(before, s.record.mark(), "nothing was sent: ${s.record.text(since = before)}")
            assertTrue(w.run(me, "item", "get", "personal", id).ok().contains("Kept"), "the item is still there")
        }
    }

    /**
     * The same word between the vault and the item id: exit 2, and the item stays. Both hold with the earlier parser too,
     * which took the id for the value of that option, so that item delete had no id.
     *
     * That nothing is sent holds only with this parser, which refuses the word before the command signs in. So that claim
     * has a case of its own:
     * [anItemDeleteWithAnUnknownOptionBeforeTheItemIdSendsNothing].
     */
    @Test fun anItemDeleteWithAnUnknownOptionBeforeTheItemIdIsRefusedAndTheItemStays() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val id = keptNote(w, me)
            val r = w.run(me, "item", "delete", "personal", "--dry-rnu", id)
            assertEquals(2, r.code, r.out + r.err)
            assertTrue(w.run(me, "item", "get", "personal", id).ok().contains("Kept"), "the item is still there")
        }
    }

    /**
     * A mistyped option, then a password that starts with "--". The only claim: no output says the password back. It
     * holds with the earlier parser too, which took the password for the value of that option, and no command reads that.
     */
    @Test fun aPasswordThatStartsWithTwoHyphensAfterAMistypedOptionIsNeverSaidBack() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val r = w.run(w.op, "sign-in", "--pasword", "--Hunter2x")
            assertFalse((r.out + r.err).contains("Hunter2x"), "no output says the password back\n${r.out}${r.err}")
        }
    }

    /**
     * A mistyped option where vault create takes the name. The command is refused with exit 2 before anything is sent,
     * and no vault gets that name. The same holds with the earlier parser, which took the word for a flag without a
     * value; this one refuses it as a word that starts with "--" and names no option.
     */
    @Test fun aMistypedOptionAloneWhereAVaultNameGoesIsRefusedAndMakesNoVault() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val before = s.record.mark()
            val r = w.run(me, "vault", "create", "--nmae")
            assertEquals(2, r.code, "the mistyped option is refused\n${r.out}${r.err}")
            assertEquals(before, s.record.mark(), "nothing was sent: ${s.record.text(since = before)}")
            assertFalse(w.run(me, "vault", "list").ok().contains("--nmae"), "no vault has that name")
        }
    }

    /**
     * A vault sub-command that does not exist, then one more word. [Positionals] counts no words for a sub-command that
     * it does not have, so the vault command gives its own answer, with exit 2.
     */
    @Test fun aVaultSubCommandThatDoesNotExistGetsTheVaultCommandsOwnAnswer() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val r = w.run(me, "vault", "crate", "Family")
            assertEquals(2, r.code, r.out + r.err)
            val own = "andvari-cli: vault list|create|add|role|remove|leave|delete|restore|offer|cancel|accept|incoming"
            assertTrue(r.err.contains(own), "the vault command's own answer to a sub-command it does not have: ${r.err}")
        }
    }

    /**
     * The hand-over with text where the acceptance goes, but without --accept. The text counts as the third word and is
     * let through, so the hand-over gives its own answer: --accept is missing.
     */
    @Test fun aHandOverWithItsTextButNoAcceptGetsTheHandOversOwnAnswer() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val bob = w.account("bob@example.org")
            val o = Json.parseToJsonElement(w.run(bob, "account", "signing-key", "--json").ok()).jsonObject
            val r = w.run(w.op, "operator", "hand-over", "--to-user", o.getValue("userId").jsonPrimitive.content,
                "--to-key", o.getValue("signingKey").jsonPrimitive.content, "YXZzAg")
            assertEquals(2, r.code, r.out + r.err)
            assertTrue(r.err.contains(CardChanges.ACCEPT_MISSING), "the hand-over's own answer when --accept is missing: ${r.err}")
        }
    }

    /**
     * One more claim for the words of [anItemDeleteWithAnUnknownOptionBeforeTheItemIdIsRefusedAndTheItemStays]:
     * nothing is sent, neither a sign-in nor a sync. The word that names no option is refused before the command opens
     * this device's home, so before it can reach the server.
     */
    @Test fun anItemDeleteWithAnUnknownOptionBeforeTheItemIdSendsNothing() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val id = keptNote(w, me)
            val before = s.record.mark()
            val r = w.run(me, "item", "delete", "personal", "--dry-rnu", id)
            assertEquals(before, s.record.mark(), "nothing was sent: ${s.record.text(since = before)}\n${r.out}${r.err}")
        }
    }

    /**
     * A plain word past the item id, without hyphens, which item delete never reads. A word past the most that a command
     * reads is refused with exit 2 before anything is sent, so the item stays. No output says the word back: it can be a
     * link or a secret.
     */
    @Test fun anItemDeleteWithAPlainWordPastTheItemIdIsRefusedAndTheItemStays() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val id = keptNote(w, me)
            val before = s.record.mark()
            val r = w.run(me, "item", "delete", "personal", id, "Extra")
            assertEquals(2, r.code, "the word past the item id is refused\n${r.out}${r.err}")
            assertEquals(before, s.record.mark(), "nothing was sent: ${s.record.text(since = before)}")
            assertTrue(w.run(me, "item", "get", "personal", id).ok().contains("Kept"), "the item is still there")
            assertFalse((r.out + r.err).contains("Extra"), "no output says the word back\n${r.out}${r.err}")
        }
    }

    /**
     * A mistyped option where link revoke takes the link id. A word that starts with "--" and names no option is taken
     * there only in the shape of an id (16 bytes in base64url, 22 characters), so this one is refused as it is anywhere
     * else: with exit 2, before anything is sent. The earlier parser refused it too, as a flag without a value.
     */
    @Test fun aMistypedOptionWhereTheLinkIdGoesIsRefusedAndSendsNothing() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val before = s.record.mark()
            val r = w.run(me, "link", "revoke", "--jsno")
            assertEquals(2, r.code, "the mistyped option where the link id goes is refused\n${r.out}${r.err}")
            assertEquals(before, s.record.mark(), "nothing was sent: ${s.record.text(since = before)}")
        }
    }

    /**
     * A mistyped option with its value where recovery-requests veto takes the request id. The word does not have the
     * shape of an id, so it is refused with exit 2. No cancel is sent, no request path holds the value, and no output
     * says it back. The same holds with the earlier parser, which took the word for an option that no command reads, so
     * that the veto had no id.
     */
    @Test fun aMistypedOptionWithAValueWhereTheRequestIdGoesIsRefusedAndStandsInNoRequestPath() {
        TestServer(extraSetup = TestRecoveryKey(crypto, recoverySeed).setup).use { s ->
            val (w, alice) = world(s)
            val before = s.record.mark()
            val r = w.run(alice, "recovery-requests", "veto", "--pasword=secret")
            val record = s.record.text(since = before)
            assertEquals(2, r.code, "the mistyped option where the request id goes is refused\n${r.out}${r.err}")
            assertFalse(record.contains("/veto"), "no cancel was sent\n$record")
            assertFalse(record.contains("secret"), "no request path holds the value\n$record")
            assertFalse((r.out + r.err).contains("secret"), "no output says the value back\n${r.out}${r.err}")
        }
    }

    /**
     * [flag], an option that takes a value, as the last word: the parser answers that it needs a value, with exit 2, and
     * nothing is sent.
     */
    private fun lastWordNeedsAValue(flag: String) {
        TestServer().use { s ->
            val w = CliWorld(s)
            val before = s.record.mark()
            val r = w.run(w.op, "sync", flag)
            assertEquals(2, r.code, r.out + r.err)
            assertTrue(r.err.contains("$flag needs a value"), "the parser's own answer for a known option with no value: ${r.err}")
            assertEquals(before, s.record.mark(), "nothing was sent: ${s.record.text(since = before)}")
        }
    }

    @Test fun anOptionThatTakesAValueAsTheLastWordStillNeedsAValue() = lastWordNeedsAValue("--email")

    @Test fun thePasswordFileOptionAsTheLastWordStillNeedsAValue() = lastWordNeedsAValue("--password-file")

    /** [e] with every string that is [from] made [to]: the operator's list as a server that names another id sends it. */
    private fun swapped(e: JsonElement, from: String, to: String): JsonElement =
        if (e is JsonObject) JsonObject(e.mapValues { swapped(it.value, from, to) })
        else if (e is JsonArray) JsonArray(e.map { swapped(it, from, to) })
        else if (e is JsonPrimitive && e.isString && e.content == from) JsonPrimitive(to)
        else e

    /** The account id on a kit's first line: the 32 lowercase hex characters after "account ". */
    private fun accountIdOf(line: String): String {
        val hex = "0123456789abcdef"
        var at = line.indexOf("account ")
        while (at >= 0) {
            val id = line.drop(at + "account ".length).take(32)
            if (id.length == 32 && id.all { it in hex }) return id
            at = line.indexOf("account ", at + 1)
        }
        error("no account id on the kit's first line: $line")
    }

    companion object {
        /** 16 bytes in canonical base64url, 22 characters, the first two of them hyphens, as in about one such id in 4,096. */
        const val ID = "--LhZYG7GnSzFQXS4peFCg"
    }
}
