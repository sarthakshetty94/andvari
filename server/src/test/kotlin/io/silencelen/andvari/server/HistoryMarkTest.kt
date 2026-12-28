package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.core.model.wire.MutationStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The history keeps the conflict mark (spec 03 section 4): whether a version carried the mark when it was kept, on every
 * road that keeps one, as the history route and a repeated push answer say it, and as the room rule of an edit that does
 * not grow its item keeps it (spec 03 section 14.4). The history route says `conflict` for every version: `true` for a
 * marked one, `false` for an unmarked one.
 */
class HistoryMarkTest {
    /**
     * Case 1. Claim: a marked row replaced by an applied put leaves a version that says `conflict: true`; the versions kept
     * from unmarked rows say `conflict: false`, written out in the answer's JSON.
     */
    @Test
    fun aMarkedRowReplacedByAnAppliedPut_itsVersionSaysTrue_andTheUnmarkedOnesSayFalse() = quotaVersionsTest {
        val me = member("a@example.com")
        val x = uuid()
        val (r1, r2, r3) = markedStoredRow(me, me.personalVaultId, x)
        save(me, me.personalVaultId, x, r3, text('d', 1000))
        assertEquals(listOf(r3 to true, r2 to false, r1 to false), versionMarks(me, x), "r3 carried the mark when the save replaced it; r2 and r1 did not")
        assertTrue("\"conflict\":false" in versionsBody(me, x), "an unmarked version's JSON holds \"conflict\":false")
    }

    /**
     * Case 2. Claim: a marked row replaced by a put that conflicts leaves a version that says `conflict: true`, and the
     * repeated answer of that put says what the first one said.
     */
    @Test
    fun aMarkedRowReplacedByAConflictingPut_itsVersionSaysTrue_andTheRepeatedAnswerSaysWhatTheFirstSaid() = quotaVersionsTest {
        val me = member("a@example.com")
        val x = uuid()
        val (_, r2, r3) = markedStoredRow(me, me.personalVaultId, x)
        val fromBelow = putJson(me.personalVaultId, x, r2, text('d', 1000))
        val first = push(me, fromBelow).single()
        assertEquals(MutationStatus.CONFLICT, first.status, "the put from r2 conflicts with r3: ${first.reason}")
        assertEquals(r3 to true, first.serverItem!!.rev to first.serverItem!!.conflict, "the first answer serves r3 with its mark")
        val repeated = push(me, fromBelow).single()
        assertEquals(first.status to first.newItemRev, repeated.status to repeated.newItemRev, "the repeated answer is the first outcome")
        assertEquals(r3 to true, repeated.serverItem!!.rev to repeated.serverItem!!.conflict, "the repeated answer says what the first one said")
        assertEquals(true, saysMarked(me, x, r3), "the history says r3 carried the mark")
    }

    /**
     * Case 3. Claim: a delete over a marked row leaves a version that says `conflict: true`, also while the item is in the
     * trash.
     */
    @Test
    fun aDeleteOverAMarkedRow_itsVersionSaysTrue() = quotaVersionsTest {
        val me = member("a@example.com")
        val x = uuid()
        val (_, _, r3) = markedStoredRow(me, me.personalVaultId, x)
        delete(me, me.personalVaultId, x, r3)
        assertEquals(true, storedRow(x)!!.deleted, "the item is in the trash")
        assertEquals(true, saysMarked(me, x, r3), "the history of the item in the trash says r3 carried the mark")
    }

    /**
     * Case 4. Claim: on a full account, an edit that does not grow its item keeps the marked r3 and r2 right below it,
     * though r4, the row that the edit replaces, is unmarked. It removes r1, the only version that the room rule lets go,
     * with its mark row, and it is taken all the same, although the account is still over its limit.
     */
    @Test
    fun aFullAccount_anEditThatDoesNotGrowItsItem_keepsTheVersionBelowAMarkedOne_andIsTakenAllTheSame() = quotaVersionsTest {
        val me = member("a@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val (r1, r2, r3) = markedStoredRow(me, pv, x)
        val r4 = save(me, pv, x, r3, text('d', 1000))
        assertEquals(listOf(r1, r2, r3), keptVersionsOf(x).map { it.rev }, "before: r1, r2 and the marked r3 are kept")
        setAccountBytes(me, 1)
        save(me, pv, x, r4, text('e', 1000))
        assertEquals(listOf(r2, r3, r4), keptVersionsOf(x).map { it.rev }, "r2 and the marked r3 above it stay; r1 goes; r4 is the content the edit replaced")
        assertEquals(keptVersionsOf(x).size.toLong(), markRowsOf(x), "the mark row of r1 went with it")
    }

    /**
     * Case 9. Claim: on a full account, two edits in a row that do not grow the item both keep the marked r3 and r2 right
     * below it, though the row that a save stored over r3 is unmarked. What goes is r1 and r4, the only versions that the
     * room rule lets go.
     */
    @Test
    fun aFullAccount_afterAnUnmarkedSave_twoEditsThatDoNotGrowTheItem_keepTheVersionBelowAMarkedOne() = quotaVersionsTest {
        val me = member("a@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val (r1, r2, r3) = markedStoredRow(me, pv, x)
        val r4 = save(me, pv, x, r3, text('d', 1000))
        assertEquals(listOf(r1, r2, r3), keptVersionsOf(x).map { it.rev }, "before: r1, r2 and the marked r3 are kept")
        setAccountBytes(me, 1)
        val r5 = save(me, pv, x, r4, text('e', 1000))
        assertTrue(r2 in keptVersionsOf(x).map { it.rev }, "after the first edit, r2, below the marked r3, is still kept")
        save(me, pv, x, r5, text('f', 1000))
        assertEquals(listOf(r2, r3, r5), keptVersionsOf(x).map { it.rev }, "after the second edit, r2 and the marked r3 above it are still kept; r4 goes; r5 is the content the edit replaced")
    }

    /**
     * Case 7, the room rule's edge. Claim: on a full account whose item's stored row carries the mark, an edit that does not
     * grow the item keeps the version right below the stored row: its next newer one is the stored row this same put keeps
     * as a version, whose mark is read from the row (`items.conflict`), not yet from the marks table.
     */
    @Test
    fun aFullAccount_theStoredRowMarked_anEditThatDoesNotGrowItsItem_keepsTheVersionRightBelowIt() = quotaVersionsTest {
        val me = member("a@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val (r1, r2, r3) = markedStoredRow(me, pv, x)
        assertEquals(listOf(r1, r2), keptVersionsOf(x).map { it.rev }, "before: r1 and r2 are kept, and the stored row r3 is marked")
        setAccountBytes(me, 1)
        save(me, pv, x, r3, text('d', 1000))
        assertEquals(listOf(r2, r3), keptVersionsOf(x).map { it.rev }, "r2, right below the marked stored row, stays; r1 goes")
    }

    /**
     * Case 5. Claim: "Delete forever", the trash's 30-day clean-up and a vault's purge (the statements an account's deletion
     * runs, Purge.vault) leave no row of the marks table.
     */
    @Test
    fun deleteForever_theTrashCleanUp_andAVaultsPurge_leaveNoMarkBehind() = quotaVersionsTest {
        val me = member("a@example.com")
        val pv = me.personalVaultId
        val shared = sharedVault(me)
        val forever = uuid()
        val cleaned = uuid()
        val purged = uuid()
        val rf = markedKeptVersion(me, pv, forever)
        val rc = markedKeptVersion(me, pv, cleaned)
        val rp = markedKeptVersion(me, shared, purged)
        assertEquals(
            listOf(true, true, true),
            listOf(saysMarked(me, forever, rf), saysMarked(me, cleaned, rc), saysMarked(me, purged, rp)),
            "each item has a marked version",
        )

        delete(me, pv, forever, storedRow(forever)!!.rev)
        val gone = deleteForever(me, forever)
        assertEquals(200, gone.status.value, gone.bodyAsText())
        assertEquals(0L, markRowsOf(forever), "Delete forever leaves no mark of the item's versions")

        delete(me, pv, cleaned, storedRow(cleaned)!!.rev)
        later(31 * Clock.DAY_MS)
        s.janitor.sweep(clock.now())
        assertNull(storedRow(cleaned), "the trash's clean-up removed the item")
        assertEquals(0L, markRowsOf(cleaned), "the trash's clean-up leaves no mark of the item's versions")

        s.db.tx { db -> Purge.vault(s, db, shared, clock.now(), keepLog = false) }
        assertEquals(0L, markRowsOf(purged), "the vault's purge leaves no mark of the item's versions")
    }

    /**
     * Case 8, the eviction past the ten kept. Claim: of eleven saves and the put that marks r3, the save that keeps an
     * eleventh version pushes the oldest, r1, out of the history, and its mark row with it; the marked r3 still says
     * `conflict: true`, and the other versions say `conflict: false`.
     */
    @Test
    fun theSaveThatKeepsAnEleventhVersion_pushesTheOldestOut_withItsMarkRow() = quotaVersionsTest {
        val me = member("a@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val (_, r2, r3) = markedStoredRow(me, pv, x)
        val stored = mutableListOf(r3)
        repeat(9) { stored += save(me, pv, x, stored.last(), text('d' + it, 1000)) }
        val kept = listOf(r2) + stored.dropLast(1)
        assertEquals(Items.VERSIONS_KEPT, kept.size, "ten versions are expected to stay")
        assertEquals(kept, keptVersionsOf(x).map { it.rev }, "the eleventh version kept pushed r1, the oldest, out of the history")
        assertEquals(
            kept.reversed().map { it to (it == r3) },
            versionMarks(me, x),
            "r3 still says it carried the mark; the other versions say false",
        )
        assertEquals(keptVersionsOf(x).size.toLong(), markRowsOf(x), "the eviction took r1's mark row with it")
    }
}
