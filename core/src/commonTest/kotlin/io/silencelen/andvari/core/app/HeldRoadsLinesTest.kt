package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Three more questions delete the vaults kept on this device under Recently removed with the account's data, and name
 * them as "Forget this server" does: forgetting the account after a deletion whose outcome is not known, forgetting the
 * earlier account, and removing the account held as its server's operator. Each counts them (one, many, or cannot tell);
 * none draws a held line at 0, where its old words stand. Where kept vaults go, or it cannot be told, a line that says that
 * every change synced leaves out any in those vaults, and none of its lines says that nothing is lost, that the account is
 * still on the server as it was, that everything already on the server stays, or that the phone kept no copy. The new keys
 * are named as text.
 */
class HeldRoadsLinesTest {
    private val label = InstanceLabel("Home", "https://h.example", ServerKind.PRIVATE_SERVER, false)
    private val email = "a@h.example"

    private fun keyOf(line: CopyLine?): String? = line?.key?.name
    private fun keysOf(lines: List<CopyLine>): List<String> = lines.map { it.key.name }

    private fun unknownDeletion(unsent: Int?, held: Int?, stopped: Boolean = false) =
        ForgetUnknownDeletion(email, label, "https://h.example", "u1", unsent, stopped, heldCopies = held)

    private fun earlier(keptCopy: Boolean, unsent: Int?, held: Int?, stopped: Boolean = false, confirming: Boolean = true) =
        EarlierAccountKnown(email, label, keptCopy, unsent, confirming, "https://h.example", email, "earlier", Any(), "served", stopped, heldCopies = held)

    private fun operator(unsent: Int?, noCopy: Boolean, held: Int?) = HeldOperatorAccount(email, label, unsent, noCopy, heldCopies = held)

    /** What no line may say where kept vaults go. The first counts only with its full stop: a line that goes on with the exception is true. */
    private val falseOfKept = listOf(
        "Every change on this device has synced.", "is still on the server", "so nothing is lost", "everything already on the server", "It kept no copy",
    )

    private fun assertNothingFalse(lines: List<CopyLine?>, what: String) {
        for (l in lines.filterNotNull()) for (f in falseOfKept) {
            assertFalse(f in l.key.english, "$what: ${l.key.name} must not say \"$f\" where kept vaults go")
        }
    }

    // ---- Forget the account after a deletion whose outcome is not known ----

    @Test fun unknownDeletionOneKeptVaultNothingUnsent() {
        val c = unknownDeletion(0, 1)
        assertEquals("DELETION_UNKNOWN_FORGET_HELD_ONE", keyOf(c.heldLine))
        assertEquals("DELETION_UNKNOWN_FORGET_ALL_SENT_KEPT", keyOf(c.unsentLine), "never every change synced over a kept vault")
        assertEquals("DELETION_UNKNOWN_FORGET_CONFIRM_KEPT", keyOf(c.confirmLine), "never still on the server over a kept vault")
        assertEquals(listOf(email, "Home", "https://h.example"), c.confirmLine.values)
        assertNothingFalse(listOf(c.confirmLine, c.unsentLine, c.heldLine), "kept 1")
    }

    @Test fun unknownDeletionThreeKeptVaults() {
        val c = unknownDeletion(0, 3)
        assertEquals("DELETION_UNKNOWN_FORGET_HELD", keyOf(c.heldLine))
        assertEquals(listOf("3"), c.heldLine?.values)
        assertEquals("DELETION_UNKNOWN_FORGET_ALL_SENT_KEPT", keyOf(c.unsentLine))
        assertNothingFalse(listOf(c.confirmLine, c.unsentLine, c.heldLine), "kept 3")
    }

    @Test fun unknownDeletionKeptCountUnknown() {
        val c = unknownDeletion(0, null)
        assertEquals("DELETION_UNKNOWN_FORGET_HELD_UNKNOWN", keyOf(c.heldLine))
        assertEquals("DELETION_UNKNOWN_FORGET_ALL_SENT_KEPT", keyOf(c.unsentLine), "a count that cannot be told is not none")
        assertEquals("DELETION_UNKNOWN_FORGET_CONFIRM_KEPT", keyOf(c.confirmLine))
        assertNothingFalse(listOf(c.confirmLine, c.unsentLine, c.heldLine), "kept unknown")
    }

    @Test fun unknownDeletionWithUnsentChanges() {
        val many = unknownDeletion(2, 3)
        assertEquals("DELETION_UNKNOWN_FORGET_UNSENT", keyOf(many.unsentLine))
        assertEquals(listOf("2"), many.unsentLine.values)
        assertEquals("DELETION_UNKNOWN_FORGET_HELD", keyOf(many.heldLine))
        assertEquals(listOf("3"), many.heldLine?.values)
        val one = unknownDeletion(1, 1)
        assertEquals("DELETION_UNKNOWN_FORGET_ONE_UNSENT", keyOf(one.unsentLine))
        assertEquals("DELETION_UNKNOWN_FORGET_HELD_ONE", keyOf(one.heldLine))
        val neither = unknownDeletion(null, null)
        assertEquals("DELETION_UNKNOWN_FORGET_UNSENT_CANNOT_TELL", keyOf(neither.unsentLine))
        assertEquals("DELETION_UNKNOWN_FORGET_HELD_UNKNOWN", keyOf(neither.heldLine))
        val stopped = unknownDeletion(2, 1, stopped = true)
        assertEquals("RESTORED_KEEP_SAVES_FORGET_ACCOUNT", keyOf(stopped.restoredLine))
        assertEquals("DELETION_UNKNOWN_FORGET_HELD_ONE", keyOf(stopped.heldLine))
    }

    @Test fun twin_unknownDeletionNothingKeptDrawsNoLineAndTheOldWordsStand() {
        val c = unknownDeletion(0, 0)
        assertNull(c.heldLine)
        assertEquals("DELETION_UNKNOWN_FORGET_ALL_SENT", keyOf(c.unsentLine))
        assertEquals("DELETION_UNKNOWN_FORGET_CONFIRM", keyOf(c.confirmLine))
        val made = ForgetUnknownDeletion(email, label, "https://h.example", "u1", 0)
        assertEquals(0, made.heldCopies, "a check made without the count counts none")
        assertNull(made.heldLine)
        assertEquals("DELETION_UNKNOWN_FORGET_UNSENT", keyOf(unknownDeletion(2, 0).unsentLine))
        assertNull(unknownDeletion(2, 0).heldLine)
    }

    // ---- Forget the earlier account: the held line inside confirmLines, right after the line about the copy ----

    @Test fun earlierAccountOneKeptVaultRightAfterTheCopyLine() {
        val c = earlier(true, 0, 1)
        assertEquals(
            listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT_KEPT", "REMADE_ACCOUNT_CONFIRM_HELD_ONE", "REMADE_ACCOUNT_CONFIRM_ALWAYS"),
            keysOf(c.confirmLines),
        )
        assertNothingFalse(c.confirmLines, "kept 1")
    }

    @Test fun earlierAccountThreeKeptVaults() {
        val c = earlier(true, 0, 3)
        assertEquals(
            listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT_KEPT", "REMADE_ACCOUNT_CONFIRM_HELD", "REMADE_ACCOUNT_CONFIRM_ALWAYS"),
            keysOf(c.confirmLines),
        )
        assertEquals(listOf(email, "3"), c.confirmLines[2].values)
        assertNothingFalse(c.confirmLines, "kept 3")
    }

    @Test fun earlierAccountKeptCountUnknown() {
        assertEquals(
            listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_COPY_CANNOT_TELL", "REMADE_ACCOUNT_CONFIRM_HELD_UNKNOWN", "REMADE_ACCOUNT_CONFIRM_ALWAYS"),
            keysOf(earlier(true, null, null).confirmLines),
        )
        val noneUnsent = earlier(true, 0, null)
        assertEquals(
            listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT_KEPT", "REMADE_ACCOUNT_CONFIRM_HELD_UNKNOWN", "REMADE_ACCOUNT_CONFIRM_ALWAYS"),
            keysOf(noneUnsent.confirmLines),
        )
        assertNothingFalse(noneUnsent.confirmLines, "kept unknown")
    }

    @Test fun earlierAccountWithUnsentChangesAndAStop() {
        assertEquals(
            listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_COPY_UNSENT", "REMADE_ACCOUNT_CONFIRM_HELD", "REMADE_ACCOUNT_CONFIRM_STOPPED_COPY", "REMADE_ACCOUNT_CONFIRM_ALWAYS"),
            keysOf(earlier(true, 2, 3, stopped = true).confirmLines),
            "the held line comes right after the line about the copy, before the stopped copy's",
        )
        assertEquals(
            listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_COPY_ONE_UNSENT", "REMADE_ACCOUNT_CONFIRM_HELD_ONE", "REMADE_ACCOUNT_CONFIRM_ALWAYS"),
            keysOf(earlier(true, 1, 1).confirmLines),
        )
    }

    @Test fun earlierAccountKeptVaultsApartFromAnyCopy() {
        assertEquals(
            listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_HELD", "REMADE_ACCOUNT_CONFIRM_ALWAYS"),
            keysOf(earlier(false, 0, 2).confirmLines),
        )
        assertEquals(
            listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_SHARED_ONE_UNSENT", "REMADE_ACCOUNT_CONFIRM_HELD_ONE", "REMADE_ACCOUNT_CONFIRM_ALWAYS"),
            keysOf(earlier(false, 1, 1).confirmLines),
        )
    }

    @Test fun twin_earlierAccountNothingKeptDrawsNoLineAndTheOldWordsStand() {
        val old = listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT", "REMADE_ACCOUNT_CONFIRM_ALWAYS")
        assertEquals(old, keysOf(earlier(true, 0, 0).confirmLines))
        val made = EarlierAccountKnown(email, label, true, 0, true, "https://h.example", email, "earlier", Any(), "served")
        assertEquals(0, made.heldCopies, "an offer made without the count counts none")
        assertEquals(old, keysOf(made.confirmLines))
        assertTrue(earlier(true, 0, 3, confirming = false).confirmLines.isEmpty(), "nothing before the second step")
    }

    // ---- Remove the account held as its server's operator: the held line after removeLine ----

    @Test fun operatorOneKeptVaultWhereNoCopyIsAllowed() {
        val c = operator(0, noCopy = true, held = 1)
        assertEquals("OPERATOR_HELD_REMOVE_NO_COPY_KEPT", keyOf(c.removeLine), "never that it kept no copy over a kept vault")
        assertEquals("OPERATOR_HELD_REMOVE_HELD_ONE", keyOf(c.heldLine))
        assertEquals(listOf(email), c.heldLine?.values)
        assertNothingFalse(listOf(c.removeLine, c.heldLine), "kept 1")
    }

    @Test fun operatorThreeKeptVaults() {
        val c = operator(0, noCopy = false, held = 3)
        assertEquals("OPERATOR_HELD_REMOVE_ALL_SENT_KEPT", keyOf(c.removeLine))
        assertEquals(listOf(email), c.removeLine.values)
        assertEquals("OPERATOR_HELD_REMOVE_HELD", keyOf(c.heldLine))
        assertEquals(listOf(email, "3"), c.heldLine?.values)
        assertNothingFalse(listOf(c.removeLine, c.heldLine), "kept 3")
    }

    @Test fun operatorKeptCountUnknown() {
        val c = operator(null, noCopy = false, held = null)
        assertEquals("OPERATOR_HELD_REMOVE_UNKNOWN_KEPT", keyOf(c.removeLine))
        assertEquals("OPERATOR_HELD_REMOVE_HELD_UNKNOWN", keyOf(c.heldLine))
        assertEquals("OPERATOR_HELD_REMOVE_NO_COPY_KEPT", keyOf(operator(null, noCopy = true, held = null).removeLine))
        assertNothingFalse(listOf(c.removeLine, c.heldLine), "kept unknown")
    }

    @Test fun operatorWithUnsentChanges() {
        val c = operator(2, noCopy = false, held = 1)
        assertEquals("OPERATOR_HELD_REMOVE_LOSES_KEPT", keyOf(c.removeLine))
        assertEquals(listOf(email, "2"), c.removeLine.values)
        assertEquals("OPERATOR_HELD_REMOVE_HELD_ONE", keyOf(c.heldLine))
    }

    @Test fun twin_operatorNothingKeptDrawsNoLineAndTheOldWordsStand() {
        assertEquals("OPERATOR_HELD_REMOVE_NO_COPY", keyOf(operator(0, noCopy = true, held = 0).removeLine))
        assertEquals("OPERATOR_HELD_REMOVE_LOSES", keyOf(operator(2, noCopy = false, held = 0).removeLine))
        assertEquals("OPERATOR_HELD_REMOVE_UNKNOWN", keyOf(operator(null, noCopy = false, held = 0).removeLine))
        assertNull(operator(2, noCopy = false, held = 0).heldLine)
        val made = HeldOperatorAccount(email, label, 2)
        assertEquals(0, made.heldCopies, "a card made without the count counts none")
        assertEquals("OPERATOR_HELD_REMOVE_LOSES", keyOf(made.removeLine))
        assertNull(made.heldLine)
    }

    // ---- The words ----

    @Test fun theNewLinesNameThePlaceStandAloneAndSayNothingFalse() {
        val held = listOf(
            "DELETION_UNKNOWN_FORGET_HELD_ONE", "DELETION_UNKNOWN_FORGET_HELD", "DELETION_UNKNOWN_FORGET_HELD_UNKNOWN",
            "REMADE_ACCOUNT_CONFIRM_HELD_ONE", "REMADE_ACCOUNT_CONFIRM_HELD", "REMADE_ACCOUNT_CONFIRM_HELD_UNKNOWN",
            "OPERATOR_HELD_REMOVE_HELD_ONE", "OPERATOR_HELD_REMOVE_HELD", "OPERATOR_HELD_REMOVE_HELD_UNKNOWN",
            "FORGET_HELD_LOST_ONE", "FORGET_HELD_LOST", "FORGET_HELD_UNKNOWN",
        )
        val kept = listOf(
            "DELETION_UNKNOWN_FORGET_ALL_SENT_KEPT", "DELETION_UNKNOWN_FORGET_CONFIRM_KEPT", "REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT_KEPT",
            "OPERATOR_HELD_REMOVE_NO_COPY_KEPT", "OPERATOR_HELD_REMOVE_LOSES_KEPT", "OPERATOR_HELD_REMOVE_UNKNOWN_KEPT",
        )
        for (name in held + kept) {
            val key = assertNotNull(CopyKey.entries.firstOrNull { it.name == name }, "$name: a line of its own")
            assertFalse(" also " in key.english, "$name: stands alone with only the title above it, never also")
            assertFalse(key.awaitingOwner, name)
            for (f in falseOfKept) assertFalse(f in key.english, "$name: never \"$f\"")
        }
        for (name in held) assertTrue("Recently removed" in CopyKey.valueOf(name).english, "$name: names the place the vaults are kept")
        assertTrue("{0}" in CopyKey.DELETION_UNKNOWN_FORGET_HELD.english)
        assertTrue("{1}" in CopyKey.REMADE_ACCOUNT_CONFIRM_HELD.english)
        assertTrue("{1}" in CopyKey.OPERATOR_HELD_REMOVE_HELD.english)
        assertTrue("has synced, except any in vaults kept under Recently removed." in CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT_KEPT.english, "the synced line over kept vaults leaves them out")
    }
}
