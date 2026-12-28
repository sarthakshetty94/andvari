package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.client.OriginCanon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The questions that delete logins autofill caught (Forget this server, the forgetting after an unanswered deletion, the
 * earlier account's forgetting, the held operator account's removal, the account's deletion) count them with core's own
 * count, name them last, and never say that every change synced while any wait or while that can't be told. Over a
 * stopped copy the held lines of Forget this server end before their pointer, and the operator card's "kept none" names
 * the vaults kept under Recently removed. Direct construction; none of these calls or keys is at the base.
 */
class ForgetRoadsCaughtLoginsTest {
    private val origin = "https://vault.example.test"
    private val other = "https://other.example.test"
    private val email = "a@example.test"
    private val label = InstanceLabel("Example", origin, ServerKind.PRIVATE_SERVER, false)

    private fun queue(vararg entries: Pair<String, String>): InMemorySaveQueue = InMemorySaveQueue().also { q ->
        entries.forEachIndexed { i, (user, at) ->
            val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(at), userId = user, sealed = "sealed"))
            assertTrue(q.add("entry-$i", bytes), "rig: the entry is filed")
        }
    }

    /** A queue that cannot be read now. */
    private val unreadable = object : SaveQueueStore {
        override fun publication(): ByteArray? = null
        override fun publish(bytes: ByteArray?) {}
        override fun entries(): Map<String, ByteArray> = throw IllegalStateException("cannot be read now")
        override fun add(id: String, bytes: ByteArray): Boolean = false
        override fun remove(id: String) {}
        override fun clear() {}
        override fun count(): Int = throw IllegalStateException("cannot be read now")
    }

    private fun synced(lines: List<CopyLine?>): List<String> = lines.filterNotNull().map { it.key.english }.filter { it.contains("Every change") }

    private fun earlier(unsent: Int?, stopped: Boolean = false, held: Int? = 0, confirming: Boolean = true) = EarlierAccountKnown(
        email = email, instance = label, keptCopy = true, unsentChanges = unsent, confirming = confirming, origin = origin,
        emailNorm = email, earlierUserId = "u1", on = Any(), servedUserId = "u2", restoredStop = stopped, heldCopies = held,
    )

    @Test
    fun forgetThisServerCountsEveryAccountOfThatServerAndAsksForThem() {
        val check = ForgetServerCheck(origin = origin, restoredStop = false, unsentChanges = 0, open = false)
        assertFalse(check.needsConfirmation, "rig: nothing else to ask about")
        assertEquals(2, check.caughtLoginsWaiting(queue("u1" to origin, "u2" to origin, "u1" to other)), "this server's accounts, not the other's")
        assertTrue(check.needsConfirmation(2))
        assertTrue(check.needsConfirmation(null), "can't tell asks")
        assertFalse(check.needsConfirmation(0))
        val many = check.caughtLine(2)
        assertEquals(CopyKey.FORGET_CAUGHT_LOGINS_LOST_MANY, many?.key)
        assertEquals(listOf("2"), many?.values?.toList())
        assertEquals(CopyKey.FORGET_CAUGHT_LOGINS_LOST_ONE, check.caughtLine(1)?.key)
        assertEquals(CopyKey.FORGET_CAUGHT_LOGINS_UNKNOWN, check.caughtLine(null)?.key)
        assertNull(check.caughtLine(0))
        assertNull(check.caughtLoginsWaiting(unreadable))
        assertEquals(0, check.caughtLoginsWaiting(InMemorySaveQueue()))
    }

    @Test
    fun forgetThisServerOverAStoppedCopyEndsTheHeldLinesBeforeThePointer() {
        fun held(n: Int?, stopped: Boolean) = ForgetServerCheck(origin = origin, restoredStop = stopped, unsentChanges = 0, open = false, heldCopies = n).heldLine
        assertEquals(CopyKey.FORGET_HELD_LOST_ONE_STOPPED, held(1, true)?.key)
        assertEquals(CopyKey.FORGET_HELD_LOST_STOPPED, held(3, true)?.key)
        assertEquals(listOf("3"), held(3, true)?.values?.toList())
        assertEquals(CopyKey.FORGET_HELD_UNKNOWN_STOPPED, held(null, true)?.key)
        assertNull(held(0, true))
        // The twin: over a copy that is not stopped the lines keep their pointer.
        assertEquals(CopyKey.FORGET_HELD_LOST_ONE, held(1, false)?.key)
        assertEquals(CopyKey.FORGET_HELD_LOST, held(3, false)?.key)
        assertEquals(CopyKey.FORGET_HELD_UNKNOWN, held(null, false)?.key)
        assertEquals(
            "Forgetting this server deletes the vault kept on this device under Recently removed, with any changes in it that aren't saved anywhere else.",
            CopyKey.FORGET_HELD_LOST_ONE_STOPPED.english,
        )
        assertEquals(
            "Forgetting this server deletes the {0} vaults kept on this device under Recently removed, with any changes in them that aren't saved anywhere else.",
            CopyKey.FORGET_HELD_LOST_STOPPED.english,
        )
        assertEquals(
            "andvari can't tell whether vaults are kept on this device under Recently removed. Forgetting this server deletes any that are, with any changes in them that aren't saved anywhere else.",
            CopyKey.FORGET_HELD_UNKNOWN_STOPPED.english,
        )
    }

    @Test
    fun forgettingAfterAnUnansweredDeletionLeavesOutAllSyncedWhileCaughtLoginsGo() {
        val check = ForgetUnknownDeletion(email, label, origin, "u1", unsentChanges = 0)
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT, check.unsentLine.key, "rig: the line without caught logins")
        assertEquals(1, check.caughtLoginsWaiting(queue("u1" to origin, "u2" to origin, "u1" to other)))
        assertNull(check.unsentLineWith(1))
        assertNull(check.unsentLineWith(null))
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT, check.unsentLineWith(0)?.key)
        assertEquals(CopyKey.CAUGHT_LOGINS_LOST_ONE, check.caughtLine(1)?.key)
        assertEquals(CopyKey.CAUGHT_LOGINS_LOST_MANY, check.caughtLine(4)?.key)
        assertEquals(listOf("4"), check.caughtLine(4)?.values?.toList())
        assertEquals(CopyKey.CAUGHT_LOGINS_UNKNOWN, check.caughtLine(null)?.key)
        assertNull(check.caughtLine(0))
        val kept = ForgetUnknownDeletion(email, label, origin, "u1", unsentChanges = 0, heldCopies = 2)
        assertNull(kept.unsentLineWith(3), "nor its twin for kept vaults")
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT_KEPT, kept.unsentLineWith(0)?.key)
        val waiting = ForgetUnknownDeletion(email, label, origin, "u1", unsentChanges = 2)
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_UNSENT, waiting.unsentLineWith(1)?.key, "a count of changes stands")
        assertNull(check.caughtLoginsWaiting(unreadable))
        // Over a stopped copy the logins wait on for the next sign-in: none goes, and the queue is not read.
        val stopped = ForgetUnknownDeletion(email, label, origin, "u1", unsentChanges = 0, restoredStop = true)
        assertEquals(0, stopped.caughtLoginsWaiting(unreadable))
    }

    @Test
    fun forgettingTheEarlierAccountNamesItsCaughtLoginsLastAndNeverSaysNothingIsLost() {
        val plain = earlier(0)
        assertEquals(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT, plain.confirmLines[1].key, "rig: the copy's line without caught logins")
        assertEquals(1, plain.caughtLoginsWaiting(queue("u1" to origin, "u2" to origin)), "the old account's, not the one served now")
        assertEquals(
            listOf(CopyKey.REMADE_ACCOUNT_CONFIRM, CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_DELETED, CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_LOST_ONE, CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS),
            plain.confirmLinesWith(1).map { it.key },
        )
        assertEquals(plain.confirmLines.map { it.key }, plain.confirmLinesWith(0).map { it.key })
        assertEquals(
            listOf(
                CopyKey.REMADE_ACCOUNT_CONFIRM, CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_DELETED, CopyKey.REMADE_ACCOUNT_CONFIRM_HELD,
                CopyKey.REMADE_ACCOUNT_CONFIRM_STOPPED_COPY, CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_UNKNOWN, CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS,
            ),
            earlier(0, stopped = true, held = 2).confirmLinesWith(null).map { it.key },
        )
        val many = earlier(3).confirmLinesWith(5)
        assertEquals(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_UNSENT, many[1].key, "a count of changes stands")
        assertEquals(CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_LOST_MANY, many[many.size - 2].key)
        assertEquals(listOf("5"), many[many.size - 2].values.toList())
        assertTrue(earlier(0, confirming = false).confirmLinesWith(2).isEmpty())
        assertNull(plain.caughtLoginsWaiting(unreadable))
    }

    @Test
    fun removingTheHeldOperatorAccountNamesItsCaughtLoginsAndNeverSaysAllSynced() {
        val held = HeldOperatorAccount(email, label, 0, false, 1, origin, "u1")
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_ALL_SENT_KEPT, held.removeLine.key, "rig: the line without caught logins")
        assertEquals(1, held.caughtLoginsWaiting(queue("u1" to origin, "u9" to origin, "u1" to other)))
        val deletes = held.removeLineWith(1)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_DELETES_COPY, deletes.key)
        assertEquals(listOf(email), deletes.values.toList())
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_DELETES_COPY, held.removeLineWith(null).key)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_ALL_SENT_KEPT, held.removeLineWith(0).key)
        assertEquals(CopyKey.CAUGHT_LOGINS_LOST_ONE, held.caughtLine(1)?.key)
        // "It kept no copy of it." stays true; the caught line follows it.
        val noCopy = HeldOperatorAccount(email, label, 0, true, 0, origin, "u1")
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_NO_COPY, noCopy.removeLineWith(2).key)
        assertEquals(CopyKey.CAUGHT_LOGINS_LOST_MANY, noCopy.caughtLine(2)?.key)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_LOSES_KEPT, HeldOperatorAccount(email, label, 2, false, 1, origin, "u1").removeLineWith(1).key)
        assertNull(held.caughtLoginsWaiting(unreadable))
        // A card made without the account: 0 over an empty queue, can't tell over any entry.
        val bare = HeldOperatorAccount(email, label, 0, false, 0)
        assertEquals(0, bare.caughtLoginsWaiting(InMemorySaveQueue()))
        assertNull(bare.caughtLoginsWaiting(queue("u1" to origin)))
    }

    @Test
    fun theOperatorCardNamesKeptVaultsAsTheExceptionToKeptNone() {
        val before = "This server doesn't allow a copy on devices, so this phone kept none."
        val after = "This server doesn't allow a copy on devices, so this phone kept none, except any vaults under Recently removed."
        val pairs = listOf(
            Triple(0, CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY, CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_KEPT),
            Triple(1, CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_ONE, CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_ONE_KEPT),
            Triple(4, CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_MANY, CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_MANY_KEPT),
            Triple(null, CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_UNKNOWN, CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_UNKNOWN_KEPT),
        )
        for ((unsent, plain, twin) in pairs) {
            assertEquals(twin, HeldOperatorAccount(email, label, unsent, true, 1).line.key, "kept vaults: ${twin.name}")
            assertEquals(twin, HeldOperatorAccount(email, label, unsent, true, null).line.key, "can't tell: ${twin.name}")
            assertEquals(plain, HeldOperatorAccount(email, label, unsent, true, 0).line.key, "none kept: ${plain.name}")
            assertTrue(plain.english.contains(before), "rig: ${plain.name}")
            assertEquals(plain.english.replace(before, after), twin.english, "only that sentence changes: ${twin.name}")
            assertFalse(twin.awaitingOwner, twin.name)
        }
        assertEquals(listOf(email, "Example", origin, "4"), HeldOperatorAccount(email, label, 4, true, 2).line.values.toList())
        assertEquals(
            "{0} is now the admin account of {1} ({2}), and the admin account can't be used on a phone. This phone stopped using it and sends nothing with it. This server doesn't allow a copy on devices, so this phone kept none, except any vaults under Recently removed. Use the account in the andvari desktop app.",
            CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_KEPT.english,
        )
        assertEquals(
            "{0} is now the admin account of {1} ({2}), and the admin account can't be used on a phone. This phone stopped using it and sends nothing with it. This server doesn't allow a copy on devices, so this phone kept none, except any vaults under Recently removed. {3} changes made on this phone hadn't synced when it stopped. Any the server doesn't have are lost. Use the account in the andvari desktop app.",
            CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_MANY_KEPT.english,
        )
        assertEquals(
            "{0} is now the admin account of {1} ({2}), and the admin account can't be used on a phone. This phone stopped using it and sends nothing with it. This server doesn't allow a copy on devices, so this phone kept none, except any vaults under Recently removed. 1 change made on this phone hadn't synced when it stopped. If the server doesn't have it, it's lost. Use the account in the andvari desktop app.",
            CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_ONE_KEPT.english,
        )
        assertEquals(
            "{0} is now the admin account of {1} ({2}), and the admin account can't be used on a phone. This phone stopped using it and sends nothing with it. This server doesn't allow a copy on devices, so this phone kept none, except any vaults under Recently removed. This phone can't tell whether changes made on it had synced when it stopped. Any the server doesn't have are lost. Use the account in the andvari desktop app.",
            CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_UNKNOWN_KEPT.english,
        )
    }

    @Test
    fun deletingTheAccountNamesItsCaughtLoginsAfterTheClosingLine() {
        val none = DeletionScreen(email, null, false, false, 0, 0, origin, "u1")
        assertTrue(none.countLines.isEmpty(), "rig: nothing else is lost")
        assertEquals(2, none.caughtLoginsWaiting(queue("u1" to origin, "u1" to origin, "u2" to origin, "u1" to other)))
        assertEquals(listOf(CopyKey.CAUGHT_LOGINS_LOST_ONE), none.countLinesWith(1).map { it.key }, "the closing line still comes only with a count")
        assertTrue(none.countLinesWith(0).isEmpty())
        val counted = DeletionScreen(email, null, false, false, 2, 1, origin, "u1")
        assertEquals(
            listOf(CopyKey.DELETION_UNSENT, CopyKey.DELETION_HELD_ONE, CopyKey.DELETION_COUNTS_CLOSE, CopyKey.CAUGHT_LOGINS_UNKNOWN),
            counted.countLinesWith(null).map { it.key },
        )
        assertNull(none.caughtLoginsWaiting(unreadable))
        assertNull(DeletionScreen(email, null, false, false).caughtLoginsWaiting(queue("u1" to origin)), "made without the account")
    }

    @Test
    fun theCaughtLoginWordsAreTakenByteForByte() {
        val words = listOf(
            CopyKey.FORGET_CAUGHT_LOGINS_LOST_ONE to "1 login from autofill hasn't been saved yet. If you continue, it's lost.",
            CopyKey.FORGET_CAUGHT_LOGINS_LOST_MANY to "{0} logins from autofill haven't been saved yet. If you continue, they're lost.",
            CopyKey.FORGET_CAUGHT_LOGINS_UNKNOWN to "andvari can't tell whether logins from autofill are still waiting to be saved. If you continue, any that are waiting are lost.",
            CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_LOST_ONE to "1 login from autofill for the old account hasn't been saved yet. If you continue, it's lost.",
            CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_LOST_MANY to "{0} logins from autofill for the old account haven't been saved yet. If you continue, they're lost.",
            CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_UNKNOWN to "andvari can't tell whether logins from autofill for the old account are still waiting to be saved. If you continue, any that are waiting are lost.",
            CopyKey.CAUGHT_LOGINS_LOST_ONE to "1 login from autofill for this account hasn't been saved yet. If you continue, it's lost.",
            CopyKey.CAUGHT_LOGINS_LOST_MANY to "{0} logins from autofill for this account haven't been saved yet. If you continue, they're lost.",
            CopyKey.CAUGHT_LOGINS_UNKNOWN to "andvari can't tell whether logins from autofill for this account are still waiting to be saved. If you continue, any that are waiting are lost.",
            CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_DELETED to "This device's copy of the old account is deleted.",
            CopyKey.OPERATOR_HELD_REMOVE_DELETES_COPY to "This deletes this phone's copy of {0}. The account itself stays on the server.",
            CopyKey.OPERATOR_HELD_REMOVE_STOPPED_COPY to "This phone's copy may hold saves the server no longer has. If you continue, they're lost with it.",
        )
        for ((key, text) in words) {
            assertEquals(text, key.english, key.name)
            assertFalse(key.awaitingOwner, key.name)
        }
    }

    @Test
    fun noRoadSaysEveryChangeSyncedWhileCaughtLoginsGoOrThatCannotBeTold() {
        fun lines(caught: Int?, held: Int?): List<CopyLine?> {
            val forget = ForgetUnknownDeletion(email, label, origin, "u1", unsentChanges = 0, heldCopies = held)
            val operator = HeldOperatorAccount(email, label, 0, false, held, origin, "u1")
            return listOf(
                forget.confirmLine, forget.unsentLineWith(caught), forget.heldLine, forget.caughtLine(caught),
                operator.removeLineWith(caught), operator.heldLine, operator.caughtLine(caught),
            ) + earlier(0, held = held).confirmLinesWith(caught)
        }
        for (caught in listOf<Int?>(1, 3, null)) for (held in listOf<Int?>(0, 1, null)) {
            assertEquals(emptyList<String>(), synced(lines(caught, held)), "caught $caught, held $held")
        }
        // The twins: with no caught login the all-synced lines stand (two at 0 held; three where vaults are kept).
        assertEquals(2, synced(lines(0, 0)).size)
        assertEquals(3, synced(lines(0, 1)).size)
    }
}
