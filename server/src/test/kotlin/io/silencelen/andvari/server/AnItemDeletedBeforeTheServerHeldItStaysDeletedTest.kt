package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.LogEntry
import java.io.File
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The reason of the refusal, compared as the server sends it.
private const val ITEM_DELETED_FIRST = "item_deleted_first"

// The opening and the closing bracket of a JSON array.
private val OPEN = Char(0x5B)
private val CLOSE = Char(0x5D)

/** One push of these mutations, whose request says the client keeps a refused put; it must be answered 200. The results in order. */
private suspend fun QuotaVersionsWorld.pushKeeping(me: Me, vararg mutations: String): List<MutationResult> {
    val body = mutations.joinToString(",", "{\"mutations\":$OPEN", "$CLOSE,\"keepsRefusedPuts\":true}")
    val r = c.call(HttpMethod.Post, "/api/v1/sync/push", body, me.token)
    assertEquals(200, r.status.value, r.bodyAsText())
    return WireJson.json.decodeFromString(PushResponse.serializer(), r.bodyAsText()).results
}

/** A put of the item from the given base, in a push that says the client keeps a refused put: the single result. */
private suspend fun QuotaVersionsWorld.putKeeping(me: Me, vaultId: String, itemId: String, base: Long = 0): MutationResult =
    pushKeeping(me, putJson(vaultId, itemId, base, text('k', 10))).single()

/** That many deletes from revision 0 of fresh ids in the vault, 200 a push, each applied. The ids in the order sent. */
private suspend fun QuotaVersionsWorld.deleteFresh(me: Me, vaultId: String, n: Int): List<String> {
    val ids = List(n) { uuid() }
    for (chunk in ids.chunked(200)) {
        val results = push(me, *chunk.map { deleteJson(vaultId, it, 0) }.toTypedArray())
        assertTrue(results.all { it.status == MutationStatus.APPLIED }, "every delete from revision 0 is applied")
    }
    return ids
}

/** How many `item_unheld_deletes` marks the vault keeps, read from the table. */
private fun QuotaVersionsWorld.unheldMarks(vaultId: String): Long =
    s.db.read { db -> db.count("SELECT COUNT(*) FROM item_unheld_deletes WHERE vaultId=?", vaultId) }

/**
 * A delete, from revision 0, of an item the server has no row for keeps a mark. While the mark is kept, a late put of that
 * id into that vault, one that finds no stored item, stores nothing for a client whose push says it keeps a refused put
 * (`"keepsRefusedPuts":true`); any other client's is answered as any create is. The flagged pushes are JSON text and the
 * reason is compared as a string, so these cases compile on a server without the field. Most claims are read through the
 * push and the pull; cases 1, 2, 12 and 15 also read the stored row or the journal, and 6, 8a and 9 the marks' table.
 */
class AnItemDeletedBeforeTheServerHeldItStaysDeletedTest {
    /**
     * Case 1. Claim: after a delete from revision 0 of an item the server has no row for, a put of that item from 0, from a
     * client that keeps a refused put, is `rejected` `item_deleted_first`: nothing is stored, and a pull serves nothing.
     */
    @Test
    fun aLatePutAfterADeleteFromZero_isRefused_andNothingIsStored() = quotaVersionsTest {
        val me = member("a@example.com")
        val x = uuid()
        val del = push(me, deleteJson(me.personalVaultId, x, 0)).single()
        assertEquals(MutationStatus.APPLIED to null, del.status to del.newItemRev, "the delete is applied and takes no rev")
        val late = putKeeping(me, me.personalVaultId, x)
        assertEquals(MutationStatus.REJECTED to ITEM_DELETED_FIRST, late.status to late.reason, "the late put is refused")
        assertNull(late.serverItem, "no stored item rides the refusal")
        assertNull(storedRow(x), "no item row is stored")
        assertFalse(x in syncText(me), "a pull serves nothing for the item")
    }

    /**
     * Case 2. Claim: the delete writes no journal row, so the same change sent again is answered `applied` afresh; after
     * it, the late put from a client that keeps a refused put is still refused.
     */
    @Test
    fun theDeleteSentAgain_isAnsweredAfresh_andTheLatePutIsStillRefused() = quotaVersionsTest {
        val me = member("a@example.com")
        val x = uuid()
        val del = deleteJson(me.personalVaultId, x, 0)
        val before = journalRows()
        assertEquals(MutationStatus.APPLIED, push(me, del).single().status, "the delete is applied")
        assertEquals(before, journalRows(), "the delete writes no journal row")
        assertEquals(MutationStatus.APPLIED, push(me, del).single().status, "the same change sent again is applied afresh")
        val late = putKeeping(me, me.personalVaultId, x)
        assertEquals(MutationStatus.REJECTED to ITEM_DELETED_FIRST, late.status to late.reason, "the late put is still refused")
    }

    /** Case 3. Claim: a mark is its vault's own: a put of the same id into another vault is applied. */
    @Test
    fun aMarkInOneVault_neverRefusesAPutIntoAnother() = quotaVersionsTest {
        val me = member("a@example.com")
        val other = sharedVault(me)
        val x = uuid()
        push(me, deleteJson(me.personalVaultId, x, 0))
        assertEquals(MutationStatus.APPLIED, putKeeping(me, other, x).status, "the put into the other vault is applied")
    }

    /** Case 4. Claim: a put from 0 over a tombstone conflicts, also from a client that keeps a refused put. */
    @Test
    fun aPutOverATombstone_conflictsAsBefore() = quotaVersionsTest {
        val me = member("a@example.com")
        val y = uuid()
        val r1 = save(me, me.personalVaultId, y, 0, text('a', 10))
        delete(me, me.personalVaultId, y, r1)
        val late = putKeeping(me, me.personalVaultId, y)
        assertEquals(MutationStatus.CONFLICT, late.status, "the put from 0 over the tombstone conflicts: ${late.reason}")
        assertEquals(true, late.serverItem?.deleted, "the answer carries the tombstone")
    }

    /** Case 5. Claim: an item deleted forever keeps its own reason: after a delete from 0, its put is refused `item_purged`. */
    @Test
    fun anItemDeletedForever_keepsItsOwnReason() = quotaVersionsTest {
        val me = member("a@example.com")
        val z = uuid()
        val r1 = save(me, me.personalVaultId, z, 0, text('a', 10))
        delete(me, me.personalVaultId, z, r1)
        assertEquals(200, deleteForever(me, z).status.value, "Delete forever is taken")
        assertEquals(MutationStatus.APPLIED, push(me, deleteJson(me.personalVaultId, z, 0)).single().status, "the delete from 0 is applied")
        val late = putKeeping(me, me.personalVaultId, z)
        assertEquals(MutationStatus.REJECTED to "item_purged", late.status to late.reason, "the put is refused for the delete forever")
    }

    /**
     * Case 6. Claim: a vault keeps at most 1,000 marks. After 1,001 deletes from 0 by one member, the first id's mark is
     * the one that went, so its late put is applied, and the last id's late put is refused. Then the vault holds 1,000.
     */
    @Test
    fun past1000Marks_theOldestGoes() = quotaVersionsTest {
        val me = member("a@example.com")
        val ids = deleteFresh(me, me.personalVaultId, 1_001)
        assertEquals(MutationStatus.APPLIED, putKeeping(me, me.personalVaultId, ids.first()).status, "the first id's mark went: its put is applied")
        val last = putKeeping(me, me.personalVaultId, ids.last())
        assertEquals(MutationStatus.REJECTED to ITEM_DELETED_FIRST, last.status to last.reason, "the last id's mark stays: its put is refused")
        assertEquals(1_000L, unheldMarks(me.personalVaultId), "the vault holds 1,000 marks")
    }

    /**
     * Case 7. Claim: a mark is kept 30 days on the janitor's clock. With the janitor's sweep after every day from the
     * delete on, the late put is refused on day 29 and applied on day 31.
     */
    @Test
    fun aMarkIsKept30Days() = quotaVersionsTest {
        val me = member("a@example.com")
        val x = uuid()
        push(me, deleteJson(me.personalVaultId, x, 0))
        val start = clock.now()
        liveUntil(start + 29 * Clock.DAY_MS)
        val day29 = putKeeping(me, me.personalVaultId, x)
        assertEquals(MutationStatus.REJECTED to ITEM_DELETED_FIRST, day29.status to day29.reason, "on day 29 the late put is refused")
        liveUntil(start + 31 * Clock.DAY_MS)
        assertEquals(MutationStatus.APPLIED, putKeeping(me, me.personalVaultId, x).status, "on day 31 the late put is applied")
    }

    /**
     * Case 8a. Claim: a vault's purge drops its marks: the janitor's purge of a deleted vault, and, as its owner's account
     * is deleted, the purge of a vault whose writer was removed before and had left a mark there.
     */
    @Test
    fun aVaultsPurge_dropsItsMarks() = quotaVersionsTest {
        val a = member("a@example.com")
        val v = SharedVault(c, s, a).create()
        push(a, deleteJson(v.vaultId, uuid(), 0))
        v.ok(v.owner, LogEntry.Delete(v.vaultId, v.next, v.head, v.owner.userId, v.at, b16()))
        s.db.tx { db -> db.exec("UPDATE vaults SET purgeAt=? WHERE vaultId=?", clock.now(), v.vaultId) }
        s.janitor.sweep(clock.now())
        val purgedAt = s.db.read { db -> db.queryOne("SELECT purgedAt FROM vaults WHERE vaultId=?", v.vaultId) { it.longOrNull("purgedAt") } }
        assertNotNull(purgedAt, "the janitor purged the deleted vault")
        assertEquals(0L, unheldMarks(v.vaultId), "the janitor's purge dropped the vault's marks")

        val owner = member("b@example.com")
        val writer = member("c@example.com")
        val w = SharedVault(c, s, owner).create()
        w.add(writer)
        push(writer, deleteJson(w.vaultId, uuid(), 0))
        w.remove(writer)
        assertEquals(1L, unheldMarks(w.vaultId), "the removed writer's mark is still kept")
        s.db.tx { db -> AccountDeletion.deleteRows(s, db, owner.userId, owner.deviceId, null, clock.now()) }
        assertEquals(0L, unheldMarks(w.vaultId), "after the deletion of the owner's account, the vault keeps no mark")
    }

    /**
     * Case 8b. Claim: a member's marks go with the member's account: after a writer's account is deleted, the owner's late
     * put of the item the writer deleted is applied.
     */
    @Test
    fun aMembersMarks_goWithTheirAccount() = quotaVersionsTest {
        val owner = member("a@example.com")
        val writer = member("b@example.com")
        val v = sharedVault(owner, writer)
        val x = uuid()
        push(writer, deleteJson(v, x, 0))
        s.db.tx { db -> AccountDeletion.deleteRows(s, db, writer.userId, writer.deviceId, null, clock.now()) }
        assertEquals(MutationStatus.APPLIED, putKeeping(owner, v, x).status, "the owner's late put is applied")
    }

    /** Case 9. Claim: a database without the marks' table starts with the table and its index, and nothing else is added. */
    @Test
    fun aDatabaseWithoutTheMarksTable_startsWithItAndItsIndex() {
        val path = File(TestKit.tempDir(), "andvari.db").path
        Db(path, durable = false).use { }
        DriverManager.getConnection("jdbc:sqlite:$path").use { raw ->
            raw.createStatement().use { st -> st.executeUpdate("DROP TABLE IF EXISTS item_unheld_deletes") }
        }
        Db(path, durable = false).use { db ->
            assertEquals(listOf("created table item_unheld_deletes"), db.addedAtStart, "the start adds the table and nothing else")
            db.read { c ->
                assertEquals(
                    "CREATE INDEX idx_item_unheld_deletes_vault_user ON item_unheld_deletes(vaultId, userId)",
                    c.queryOne("SELECT sql FROM sqlite_master WHERE type='index' AND name='idx_item_unheld_deletes_vault_user'") { it.getString(1) },
                    "with its index",
                )
                assertTrue(BaselineCatchUp.differences(c).isEmpty(), BaselineCatchUp.differences(c).toString())
            }
        }
    }

    /** Case 10. Claim: another member's put of a fresh item never meets a mark: it is applied. */
    @Test
    fun anotherMembersFreshItem_isApplied() = quotaVersionsTest {
        val a = member("a@example.com")
        val b = member("b@example.com")
        val v = sharedVault(a, b)
        deleteFresh(a, v, 3)
        assertEquals(MutationStatus.APPLIED, putKeeping(b, v, uuid()).status, "the other member's fresh item is applied")
    }

    /** Case 11. Claim: a batch that is thrown back keeps no mark: after it, the late put is applied. */
    @Test
    fun aBatchThrownBack_keepsNoMark() = quotaVersionsTest {
        val me = member("a@example.com")
        val x = uuid()
        val noItem = """{"mutationId":"${uuid()}","op":"put","itemId":"${uuid()}","vaultId":"${me.personalVaultId}","baseItemRev":0}"""
        val body = listOf(deleteJson(me.personalVaultId, x, 0), noItem).joinToString(",", "{\"mutations\":$OPEN", "$CLOSE}")
        val r = c.call(HttpMethod.Post, "/api/v1/sync/push", body, me.token)
        assertEquals(400 to "put_without_item", r.status.value to r.errorCode(), "the batch is thrown back: ${r.bodyAsText()}")
        assertEquals(MutationStatus.APPLIED, putKeeping(me, me.personalVaultId, x).status, "the late put is applied")
    }

    /**
     * Case 12. Claim: a delete from a revision above 0 of an item whose tombstone the janitor cleaned keeps no mark. With
     * the janitor's sweep after every day, the tombstone is gone on day 31; a delete from its rev is applied, and a put
     * from that rev, from a client that keeps a refused put, is applied.
     */
    @Test
    fun aDeleteFromAboveZeroAfterTheCleanUp_keepsNoMark() = quotaVersionsTest {
        val me = member("a@example.com")
        val x = uuid()
        val r1 = save(me, me.personalVaultId, x, 0, text('a', 10))
        val r2 = delete(me, me.personalVaultId, x, r1)
        liveUntil(clock.now() + 31 * Clock.DAY_MS)
        assertNull(storedRow(x), "the janitor cleaned the tombstone")
        assertEquals(MutationStatus.APPLIED, push(me, deleteJson(me.personalVaultId, x, r2)).single().status, "the delete from its rev is applied")
        assertEquals(MutationStatus.APPLIED, putKeeping(me, me.personalVaultId, x, r2).status, "the put from that rev is applied")
    }

    /**
     * Case 13. Claim: the marks' order is the order they were kept, never the clock: in a full vault, a mark kept after the
     * clock went back an hour is not the one that goes, so its late put is refused.
     */
    @Test
    fun aClockSetBack_neverMakesANewMarkTheOldest() = quotaVersionsTest {
        val me = member("a@example.com")
        deleteFresh(me, me.personalVaultId, 1_000)
        clock.advance(-60 * 60 * 1000L)
        val y = uuid()
        push(me, deleteJson(me.personalVaultId, y, 0))
        val late = putKeeping(me, me.personalVaultId, y)
        assertEquals(MutationStatus.REJECTED to ITEM_DELETED_FIRST, late.status to late.reason, "the new mark stays: its late put is refused")
    }

    /**
     * Case 14. Claim: past the cap, the member who holds the most marks loses first: a writer's 1,000 deletes from 0 push
     * out the writer's own oldest mark, not the owner's only one, so the owner's late put is refused.
     */
    @Test
    fun aWritersFlood_pushesOutTheWritersOwnMarks() = quotaVersionsTest {
        val a = member("a@example.com")
        val b = member("b@example.com")
        val v = sharedVault(a, b)
        val x = uuid()
        push(a, deleteJson(v, x, 0))
        deleteFresh(b, v, 1_000)
        val late = putKeeping(a, v, x)
        assertEquals(MutationStatus.REJECTED to ITEM_DELETED_FIRST, late.status to late.reason, "the owner's mark stays: the late put is refused")
    }

    /**
     * Case 15. Claim: the late put of a client that does not say it keeps a refused put is applied, though the mark is kept:
     * the item is stored and pulled, and a later delete from 0 meets the stored row and conflicts.
     */
    @Test
    fun aClientThatDoesNotSayIt_isAnsweredAsBefore() = quotaVersionsTest {
        val me = member("a@example.com")
        val x = uuid()
        push(me, deleteJson(me.personalVaultId, x, 0))
        val late = put(me, me.personalVaultId, x, 0, text('a', 10))
        assertEquals(MutationStatus.APPLIED, late.status, "the late put without the field is applied: ${late.reason}")
        assertNotNull(storedRow(x), "the item is stored")
        assertTrue(x in syncText(me), "a pull serves the item")
        assertEquals(MutationStatus.CONFLICT, push(me, deleteJson(me.personalVaultId, x, 0)).single().status, "a delete from 0 meets the stored row")
    }

    /** Case 16. Claim: a delete from a revision above 0 of an item the server has no row for keeps no mark. */
    @Test
    fun aDeleteFromAboveZeroOfAnUnheldItem_keepsNoMark() = quotaVersionsTest {
        val me = member("a@example.com")
        val x = uuid()
        assertEquals(MutationStatus.APPLIED, push(me, deleteJson(me.personalVaultId, x, 5)).single().status, "the delete from 5 is applied")
        assertEquals(MutationStatus.APPLIED, putKeeping(me, me.personalVaultId, x).status, "the put from 0 is applied")
    }

    /** Case 17. Claim: a push request that does not set the field carries no such key on the wire. */
    @Test
    fun aRequestThatDoesNotSetTheField_carriesNoSuchKey() {
        val m = WireJson.json.decodeFromString(Mutation.serializer(), """{"mutationId":"m","op":"delete","itemId":"i","vaultId":"v","baseItemRev":0}""")
        val text = WireJson.json.encodeToString(PushRequest.serializer(), PushRequest(listOf(m)))
        assertFalse("keepsRefusedPuts" in text, text)
    }
}
