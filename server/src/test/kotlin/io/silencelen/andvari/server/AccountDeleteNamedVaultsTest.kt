package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.client.net.ResponseCaps
import io.silencelen.andvari.core.model.wire.AccountDeletePreview
import io.silencelen.andvari.core.model.wire.TotpSetupResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.sql.Connection
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An account deletion takes exactly the vaults its page named. The page sends back the preview's two lists as it
 * showed them: the vaults that go with the account, and the shared vaults the account leaves. The server compares
 * them, as sets, with what its own transaction purges and drops. On any difference nothing is deleted: the answer is
 * `409 account_delete_vaults_changed`, naming the vaults whose fate differs (the first 1,000 in order, so that every
 * client can read the answer), and the page plans the deletion again. The cases have a vault made, a shared vault
 * handed over to the account, a page that names too few or too many vaults, lists in a shape no page sends, and lists
 * as long as the body cap allows. A body without the two lists, from a client that does not send them, is answered as
 * before.
 */
class AccountDeleteNamedVaultsTest {
    private val post = HttpMethod.Post
    private val get = HttpMethod.Get

    /** A test on a set-up instance whose clock moves only when the test moves it. */
    private fun bed(test: suspend (Services, HttpClient, MutableClock) -> Unit) = testApplication {
        val clock = MutableClock(1_800_000_000_000L)
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        Flow.finishSetup(client, s)
        test(s, client, clock)
    }

    /** The page's body: the typed address, the proof's key, [totp] when given, [leaves], and each list when given. */
    private fun body(me: Me, leaves: List<String> = emptyList(), deleted: List<String>? = null, left: List<String>? = null, totp: String? = null): String {
        fun list(ids: List<String>) = ids.joinToString(",", "[", "]") { "\"$it\"" }
        val fields = ArrayList<String>()
        fields += "\"confirmEmail\":\"${me.email}\""
        fields += "\"currentAuthKey\":\"${me.authKey}\""
        if (totp != null) fields += "\"totp\":\"$totp\""
        fields += "\"leaves\":${list(leaves)}"
        if (deleted != null) fields += "\"deletedVaults\":${list(deleted)}"
        if (left != null) fields += "\"leftVaults\":${list(left)}"
        return fields.joinToString(",", "{", "}")
    }

    /** How many bytes of [b] the server receives: the proof's key travels in a header, not in the body. */
    private fun sentBytes(b: String): Int = ProofKit.strip(b, "currentAuthKey").second.encodeToByteArray().size

    /** The preview, as the page reads it before it asks. */
    private suspend fun preview(c: HttpClient, me: Me): AccountDeletePreview {
        val r = c.call(get, "/api/v1/account/delete/preview", token = me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.decodeFromString(AccountDeletePreview.serializer(), r.bodyAsText())
    }

    /** The deletion as the page sends it, on the session of [me], with the proof. */
    private suspend fun delete(c: HttpClient, me: Me, body: String): HttpResponse = c.proved(post, "/api/v1/account/delete", body, me.token)

    /** The vaults a refusal names. */
    private suspend fun vaultIdsIn(r: HttpResponse): List<String> =
        WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject["vaultIds"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()

    /**
     * Runs [changes] once, each in a transaction of its own as a request of its own commits it, at the deletion's race
     * point: after its gate and before its transaction.
     */
    private fun Services.atTheDeletionsRacePoint(vararg changes: (Connection) -> Unit): AtomicBoolean {
        val ran = AtomicBoolean(false)
        raceHook = { p -> if (p == "delete.afterGate" && ran.compareAndSet(false, true)) changes.forEach { change -> db.tx { change(it) } } }
        return ran
    }

    /**
     * [e] appended to [v]'s log by [by], in [db], through the log route's own function as the route calls it, free of the
     * limits per device as the deletion's own leaves are; [v] then follows the new head.
     */
    private fun appendIn(db: Connection, s: Services, v: SharedVault, by: Me, e: LogEntry, wrappedVk: String? = null, metaBlob: String? = null) {
        val h = VaultLogs.append(s, db, null, by.userId, by.deviceId, null, v.vaultId, v.sign(by, e), null, wrappedVk, metaBlob, exemptFromBuckets = true)!!
        v.seq = h.seq
        v.head = h.hash
        v.lastAt = h.at
    }

    /** Vault [n] made by [me], its genesis with its name and its key, as the log route makes a vault. */
    private fun make(db: Connection, s: Services, n: SharedVault, me: Me) =
        appendIn(db, s, n, me, LogEntry.Genesis(n.vaultId, me.userId, n.at, me.identity.identityPubB64, "a".repeat(64)), wrappedVk = "AAAA", metaBlob = "AAAA")

    /** Nothing was done to [vaultId]: it is not purged, and [itemId] in it still holds its content. */
    private fun assertKept(s: Services, vaultId: String, itemId: String) {
        assertEquals(1L, s.db.read { it.count("SELECT COUNT(*) FROM vaults WHERE vaultId=? AND purgedAt IS NULL", vaultId) }, "the vault is not purged")
        assertEquals(1L, s.db.read { it.count("SELECT COUNT(*) FROM items WHERE itemId=? AND vaultId=? AND deleted=0 AND blob IS NOT NULL", itemId, vaultId) }, "its item still holds its content")
    }

    /**
     * A vault made while the page is open, here after the deletion has passed its gate and before its transaction, as a
     * request from another device could make it. The deletion is refused, naming that vault, and nothing is deleted: the
     * vault keeps its name, the account keeps its key to it, and the account can still sign in.
     */
    @Test
    fun aVaultMadeWhileThePageWasOpen_isNamedAndKept() = bed { s, c, _ ->
        val me = Flow.member(c, s, "me@example.com")
        val page = preview(c, me)
        assertEquals(listOf(me.personalVaultId), page.deletedVaults)
        assertEquals(emptyList<String>(), page.leftVaults)
        val n = SharedVault(c, s, me)
        val ran = s.atTheDeletionsRacePoint({ db -> make(db, s, n, me) })
        val r = try {
            delete(c, me, body(me, deleted = page.deletedVaults, left = page.leftVaults))
        } finally {
            s.raceHook = null
        }
        assertTrue(ran.get(), "the vault was made at the race point")
        assertEquals(409, r.status.value, "a vault made while the page was open stops the deletion")
        assertEquals("account_delete_vaults_changed", r.errorCode())
        assertEquals(listOf(n.vaultId), vaultIdsIn(r))
        // Nothing was deleted: the vault keeps its name and the account its key to it, and the account still signs in.
        assertEquals(1L, s.db.read { it.count("SELECT COUNT(*) FROM vaults WHERE vaultId=? AND purgedAt IS NULL AND metaBlob<>''", n.vaultId) }, "the vault keeps its name")
        assertEquals(1L, s.db.read { it.count("SELECT COUNT(*) FROM grants WHERE vaultId=? AND userId=? AND role='owner' AND wrappedVk<>''", n.vaultId, me.userId) }, "the account keeps the vault's key")
        c.login(me)
    }

    /**
     * A vault made, and an item saved in it, while the page is open: after the preview and before the deletion, both
     * through the server's own routes on the account's session (the log route and the push route), as another of its
     * devices would send them. The deletion is refused, naming that vault. The vault is not purged, its item still holds
     * its content, and the account can still sign in.
     */
    @Test
    fun aVaultAndItsItemSavedWhileThePageWasOpen_areNamedAndKept() = bed { s, c, _ ->
        val me = Flow.member(c, s, "me@example.com")
        val page = preview(c, me)
        assertEquals(listOf(me.personalVaultId), page.deletedVaults)
        assertEquals(emptyList<String>(), page.leftVaults)
        // While the page is open: a vault made through the log route, and an item saved in it through the push route.
        val n = SharedVault(c, s, me).create()
        val item = uuid()
        c.putItem(me, n.vaultId, itemId = item)
        val r = delete(c, me, body(me, deleted = page.deletedVaults, left = page.leftVaults))
        assertEquals(409, r.status.value, "a vault and its item saved while the page was open stop the deletion")
        assertEquals("account_delete_vaults_changed", r.errorCode())
        assertEquals(listOf(n.vaultId), vaultIdsIn(r))
        assertKept(s, n.vaultId, item)
        c.login(me)
    }

    /**
     * A shared vault the page called left becomes the account's alone while the page is open: its owner offers it, the
     * account accepts, and the owner leaves. The deletion then needs no leave for that vault, and the page sends none.
     * It is refused, naming the vault. The vault is not purged, and its item still holds its content.
     */
    @Test
    fun aVaultThatBecameTheAccountsAloneWhileThePageWasOpen_isNamedAndKept() = bed { s, c, clock ->
        val owner = Flow.member(c, s, "owner@example.com")
        val me = Flow.member(c, s, "me@example.com")
        val f = SharedVault(c, s, owner).create()
        f.add(me, MemberRole.WRITER)
        val item = uuid()
        c.putItem(owner, f.vaultId, itemId = item)
        val page = preview(c, me)
        assertEquals(listOf(f.vaultId), page.leftVaults)
        // While the page is open: the owner offers the vault, the account accepts it, and the owner leaves.
        val offerId = b16()
        f.ok(owner, LogEntry.Offer(f.vaultId, f.next, f.head, owner.userId, f.at, me.userId, me.identity.identityPubB64, offerId, clock.now() + 60_000))
        f.ok(me, LogEntry.Accept(f.vaultId, f.next, f.head, me.userId, f.at, offerId), ""","wrappedVk":"AAAA"""")
        f.ok(owner, LogEntry.Leave(f.vaultId, f.next, f.head, owner.userId, f.at))
        val r = delete(c, me, body(me, deleted = page.deletedVaults, left = page.leftVaults))
        assertEquals(409, r.status.value, "a vault that became the account's alone stops the deletion")
        assertEquals("account_delete_vaults_changed", r.errorCode())
        assertEquals(listOf(f.vaultId), vaultIdsIn(r))
        assertKept(s, f.vaultId, item)
    }

    /**
     * The same hand-over inside the deletion's own request, after it has passed its gate, with the leave the page signed
     * at the preview's head. By then the account needs no leave for that vault, and such a leave is `400 bad_leaves`.
     * The vaults are compared before the leaves, so the answer is the refusal that names the vault, which the page can
     * plan again on. Nothing is deleted.
     */
    @Test
    fun aVaultHandedOverDuringTheRequest_isNamedBeforeTheLeaves() = bed { s, c, clock ->
        val owner = Flow.member(c, s, "owner@example.com")
        val me = Flow.member(c, s, "me@example.com")
        val f = SharedVault(c, s, owner).create()
        f.add(me, MemberRole.WRITER)
        val item = uuid()
        c.putItem(owner, f.vaultId, itemId = item)
        val page = preview(c, me)
        val head = page.memberships.single().head
        val leave = f.sign(me, LogEntry.Leave(f.vaultId, head.seq + 1, head.hash, me.userId, maxOf(clock.now(), head.at)))
        val offerId = b16()
        val ran = s.atTheDeletionsRacePoint(
            { db -> appendIn(db, s, f, owner, LogEntry.Offer(f.vaultId, f.next, f.head, owner.userId, f.at, me.userId, me.identity.identityPubB64, offerId, clock.now() + 60_000)) },
            { db -> appendIn(db, s, f, me, LogEntry.Accept(f.vaultId, f.next, f.head, me.userId, f.at, offerId), wrappedVk = "AAAA") },
            { db -> appendIn(db, s, f, owner, LogEntry.Leave(f.vaultId, f.next, f.head, owner.userId, f.at)) },
        )
        val r = try {
            delete(c, me, body(me, leaves = listOf(leave), deleted = page.deletedVaults, left = page.leftVaults))
        } finally {
            s.raceHook = null
        }
        assertTrue(ran.get(), "the vault was handed over at the race point")
        assertEquals(409, r.status.value, "a vault handed over during the request is named before the leaves")
        assertEquals("account_delete_vaults_changed", r.errorCode())
        assertEquals(listOf(f.vaultId), vaultIdsIn(r))
        assertKept(s, f.vaultId, item)
    }

    /**
     * A body without the lists, from a client that does not send them, is answered as before. The largest one a client
     * builds, 500 leaves of 1,500 characters each, gets the same answer byte for byte: none of its leaves is one the
     * account's memberships need, so it is `400 bad_leaves`, as it was under the old 1 MiB body cap. And a deletion that
     * names no lists is compared with nothing: a vault made after its gate goes with the account.
     */
    @Test
    fun aBodyWithoutTheLists_isAnsweredAsBefore() = bed { s, c, _ ->
        val me = Flow.member(c, s, "me@example.com")
        val largest = body(me, leaves = List(AccountDeletion.MAX_LEAVES) { "A".repeat(VaultLogs.ENTRY_MAX) })
        val sent = sentBytes(largest)
        assertTrue(sent in 700_000..1024 * 1024, "the largest body without the lists fits the old 1 MiB cap: $sent bytes")
        val refused = delete(c, me, largest)
        assertEquals(400, refused.status.value, "the largest body without the lists gets the same status as before")
        assertEquals("""{"error":"bad_leaves","message":"bad request"}""", refused.bodyAsText(), "and the same body, byte for byte")
        val n = SharedVault(c, s, me)
        val ran = s.atTheDeletionsRacePoint({ db -> make(db, s, n, me) })
        val r = try {
            delete(c, me, body(me))
        } finally {
            s.raceHook = null
        }
        assertTrue(ran.get(), "the vault was made at the race point")
        assertEquals(200, r.status.value, "a body without the lists is answered as before")
        assertEquals(1L, s.db.read { it.count("SELECT COUNT(*) FROM vaults WHERE vaultId=? AND purgedAt IS NOT NULL", n.vaultId) }, "the vault made at the race point went with the account")
    }

    /** A deletion whose lists match what the account holds goes through as before: its own vault purged, its shared vault left. */
    @Test
    fun aBodyWhoseListsMatch_isDeletedAsBefore() = bed { s, c, clock ->
        val owner = Flow.member(c, s, "owner@example.com")
        val me = Flow.member(c, s, "me@example.com")
        val f = SharedVault(c, s, owner).create()
        f.add(me, MemberRole.WRITER)
        val page = preview(c, me)
        val head = page.memberships.single().head
        val leave = f.sign(me, LogEntry.Leave(f.vaultId, head.seq + 1, head.hash, me.userId, maxOf(clock.now(), head.at)))
        val r = delete(c, me, body(me, leaves = listOf(leave), deleted = page.deletedVaults, left = page.leftVaults))
        assertEquals(200, r.status.value, "a deletion whose lists match goes through")
        assertEquals(1L, s.db.read { it.count("SELECT COUNT(*) FROM vaults WHERE vaultId=? AND purgedAt IS NOT NULL", me.personalVaultId) }, "the account's own vault is purged")
        assertEquals(1L, s.db.read { it.count("SELECT COUNT(*) FROM vaults WHERE vaultId=? AND purgedAt IS NULL AND logSeq=?", f.vaultId, head.seq + 1) }, "the shared vault stays, its log ending at the account's leave")
    }

    /**
     * A refusal because the account's vaults are not the ones named costs the person nothing, as one for a moved log
     * does: the try's draws on the limits per device come back, the account's ceiling keeps them, and the refusals leave
     * one trace an hour under the moved log's own type, its detail a count with no ids.
     */
    @Test
    fun refusalsForVaultsNotNamed_spendNoDraw_butTheCeilingKeepsThem() = bed { s, c, clock ->
        val me = Flow.member(c, s, "me@example.com")
        val secret = WireJson.json.decodeFromString(TotpSetupResponse.serializer(), c.proved(post, "/api/v1/account/totp/setup", """{"currentAuthKey":"${me.authKey}"}""", me.token).bodyAsText()).secretBase32
        assertEquals(200, c.proved(post, "/api/v1/account/totp/confirm", """{"code":"${Flow.totp(secret, clock.now())}"}""", me.token).status.value)
        clock.advance(30_000)
        val code = Flow.totp(secret, clock.now())
        repeat(6) { i ->
            val r = delete(c, me, body(me, deleted = emptyList(), left = emptyList(), totp = code))
            assertEquals(409, r.status.value, "try ${i + 1} names no vault, and the account holds one")
            assertEquals("account_delete_vaults_changed", r.errorCode())
        }
        assertEquals(0, s.limiter.count(Bucket.deviceKey(ACCOUNT_DELETE_BUCKET, me.deviceId)))
        assertEquals(0, s.limiter.count(Bucket.deviceKey(SharedBuckets.TOTP_VERIFY, me.deviceId)))
        // The account's ceiling keeps them (it is never given back): six of its twenty.
        assertEquals(6, s.limiter.count(Bucket.accountKey(ACCOUNT_DELETE_BUCKET, me.userId)))
        assertEquals(1L, s.db.read { it.count("SELECT COUNT(*) FROM audit WHERE userId=? AND type='account_delete_stale' AND meta='vaults_changed=1'", me.userId) }, "one trace for the six, with a count and no ids")
        // The page planned again names the account's vault, and the deletion is taken within the same minute and hour.
        val done = delete(c, me, body(me, deleted = listOf(me.personalVaultId), left = emptyList(), totp = code))
        assertEquals(200, done.status.value, done.bodyAsText())
    }

    /** A blocker is answered first, as before, here to a page that names no vault for an account that must first hand one over. */
    @Test
    fun aBlocker_isAnsweredBeforeVaultsNotNamed() = bed { s, c, _ ->
        val me = Flow.member(c, s, "me@example.com")
        val other = Flow.member(c, s, "other@example.com")
        SharedVault(c, s, me).create().add(other, MemberRole.WRITER)
        val r = delete(c, me, body(me, deleted = emptyList(), left = emptyList()))
        assertEquals(409, r.status.value, r.bodyAsText())
        assertEquals("account_delete_blocked", r.errorCode(), "the blocker comes before the vaults the page named")
    }

    /**
     * A body that names the vaults in a shape no page sends is a bad request, and nothing is deleted: one list without the
     * other, an id twice, or an id not in the form the preview gives.
     */
    @Test
    fun aMalformedNamingOfTheVaults_isABadRequest() = bed { s, c, _ ->
        val me = Flow.member(c, s, "me@example.com")
        val pv = me.personalVaultId
        val bodies = listOf(
            "one list alone" to body(me, deleted = listOf(pv)),
            "an id twice" to body(me, deleted = listOf(pv, pv), left = emptyList()),
            "an id not in the preview's form" to body(me, deleted = listOf(pv.dropLast(1) + "Z"), left = emptyList()),
        )
        for ((shape, b) in bodies) {
            val r = delete(c, me, b)
            assertEquals(400, r.status.value, "$shape is a bad request")
            assertEquals("bad_request", r.errorCode(), shape)
        }
        assertEquals(listOf(pv), preview(c, me).deletedVaults, "the account and its vault are still there")
    }

    /** A page whose lists match, but whose leave meets a log that moved on, is refused for the moved log, as before. */
    @Test
    fun matchingListsWithALeaveForAMovedLog_areAnsweredLogStale() = bed { s, c, clock ->
        val owner = Flow.member(c, s, "owner@example.com")
        val me = Flow.member(c, s, "me@example.com")
        val third = Flow.member(c, s, "third@example.com")
        val f = SharedVault(c, s, owner).create()
        f.add(me, MemberRole.WRITER)
        val page = preview(c, me)
        val head = page.memberships.single().head
        val leave = f.sign(me, LogEntry.Leave(f.vaultId, head.seq + 1, head.hash, me.userId, maxOf(clock.now(), head.at)))
        f.add(third, MemberRole.READER)
        val r = delete(c, me, body(me, leaves = listOf(leave), deleted = page.deletedVaults, left = page.leftVaults))
        assertEquals(409, r.status.value, r.bodyAsText())
        assertEquals("account_delete_log_stale", r.errorCode(), "the leaves are still checked once the vaults match")
        assertEquals(listOf(f.vaultId), vaultIdsIn(r))
    }

    /**
     * A refusal names at most the first 1,000 vaults whose fate differs, in order, so that every client can read it: a
     * native client and the CLI read a refusal to 64 KiB, and the web reads it whole. A client that cannot read it does
     * not know to plan the page again. Here the page names the account's vault and 1,001 ids of no vault the account holds.
     */
    @Test
    fun aRefusalNamesAtMostTheFirstThousandVaults_soEveryClientReadsIt() = bed { s, c, _ ->
        val me = Flow.member(c, s, "me@example.com")
        val pv = me.personalVaultId
        val foreign = List(1_001) { uuid() }
        val r = delete(c, me, body(me, deleted = listOf(pv) + foreign, left = emptyList()))
        assertEquals(409, r.status.value, "a page naming 1,001 vaults the account does not hold stops the deletion")
        assertEquals("account_delete_vaults_changed", r.errorCode())
        val named = vaultIdsIn(r)
        assertEquals(1_000, named.size, "the refusal names at most 1,000 vaults")
        assertEquals(foreign.sorted().take(1_000), named, "the refusal names the first 1,000 in order")
        val size = r.bodyAsText().encodeToByteArray().size.toLong()
        assertTrue(size <= ResponseCaps.ofRefusal(WireRoute.ACCOUNT_DELETE), "a client reads the whole refusal: $size bytes")
        assertEquals(listOf(pv), preview(c, me).deletedVaults, "the account and its vault are still there")
    }

    /**
     * The lists are bounded by the route's body cap, 2 MiB, and by no count of their own, since no fixed number bounds the
     * vaults a preview names. A body of exactly 2 MiB as the server receives it, its list naming this account's vault and
     * as many other ids as fit, passes the shape check and gets the comparison's answer, which names the first 1,000 of
     * those ids and stays within what a client reads of a refusal; one byte more is the body cap's own refusal, as for
     * any body. The cap is written here as a number, so that a server with any other cap fails this case.
     */
    @Test
    fun listsAsLongAsTheBodyCapAllows_reachTheComparison() = bed { s, c, _ ->
        val me = Flow.member(c, s, "me@example.com")
        val pv = me.personalVaultId
        val cap = 2 * 1024 * 1024
        fun padded(ids: List<String>, pad: Int) =
            """{"confirmEmail":"${me.email}","currentAuthKey":"${me.authKey}","leaves":[],"leftVaults":[],"deletedVaults":[${ids.joinToString(",") { "\"$it\"" }}${" ".repeat(pad)}]}"""
        // Each further id takes 39 bytes: a comma, two quotes and its 36 characters.
        val others = List((cap - sentBytes(padded(listOf(pv), 0))) / 39) { uuid() }
        val ids = listOf(pv) + others
        val room = cap - sentBytes(padded(ids, 0))
        assertEquals(cap, sentBytes(padded(ids, room)), "the body is exactly 2 MiB")
        val over = delete(c, me, padded(ids, room + 1))
        assertEquals(413, over.status.value, "one byte over the cap is the body cap's refusal")
        assertEquals("body_too_large", over.errorCode())
        val r = delete(c, me, padded(ids, room))
        assertEquals(409, r.status.value, "a list as long as the body cap allows passes the shape check")
        assertEquals("account_delete_vaults_changed", r.errorCode())
        assertEquals(others.sorted().take(1_000), vaultIdsIn(r), "the refusal names the first 1,000 ids that are not this account's")
        val size = r.bodyAsText().encodeToByteArray().size.toLong()
        assertTrue(size <= ResponseCaps.ofRefusal(WireRoute.ACCOUNT_DELETE), "a client reads the whole refusal: $size bytes")
        assertEquals(listOf(pv), preview(c, me).deletedVaults, "the account and its vault are still there")
    }
}
