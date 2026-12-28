package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.UnsavedAtLock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The confirmation of forgetting the earlier account over a kept copy with nothing unsent: while that account's note
 * still has something to tell, no line says that every change was synced, and the note's lines come last, after the
 * caught logins' line too. With nothing noted, the confirmation says that every change was synced, and nothing more
 * comes after its usual last line.
 */
class EarlierAccountNotedLinesTest {
    private val email = "alice@example.com"
    private val label = InstanceLabel("https://h.example", "https://h.example", ServerKind.PRIVATE_SERVER, selfNamed = true)

    /** The second step over a kept copy with nothing unsent, its note holding [untold], with [held] kept vaults. */
    private fun confirming(untold: Set<UnsavedAtLock.UntoldKind>, held: Int? = 0) = EarlierAccountKnown(
        email, label, true, 0, true, "https://h.example", email, "earlier", Any(), "served", heldCopies = held, untold = untold,
    )

    @Test fun whileTheNoteHasSomethingToTellTheCopysLineNeverSaysThatEveryChangeWasSynced() {
        assertEquals(
            listOf(CopyKey.REMADE_ACCOUNT_CONFIRM, CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_DELETED, CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS, CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_GOES),
            confirming(setOf(UnsavedAtLock.UntoldKind.NOT_SAVED)).confirmLines.map { it.key },
            "the copy's line says only that it is deleted, and the note's lines come last",
        )
    }

    @Test fun withKeptVaultsToo_noLineSaysThatEveryChangeWasSynced() {
        val keys = confirming(setOf(UnsavedAtLock.UntoldKind.DELETION), held = 1).confirmLines.map { it.key }
        assertFalse(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT_KEPT in keys || CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT in keys, "no line says that every change was synced: $keys")
        assertEquals(listOf(CopyKey.UNTOLD_DELETION, CopyKey.UNTOLD_GOES), keys.takeLast(2), "and the note's lines come last")
    }

    @Test fun withACaughtLoginTheNotesLinesStayLast() {
        assertEquals(
            listOf(
                CopyKey.REMADE_ACCOUNT_CONFIRM, CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_DELETED, CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_LOST_ONE,
                CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS, CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_GOES,
            ),
            confirming(setOf(UnsavedAtLock.UntoldKind.NOT_SAVED)).confirmLinesWith(1).map { it.key },
            "the caught login's line before the closing line, the note's lines after it",
        )
    }

    @Test fun nothingNoted_theLinesAreAsBefore() {
        assertEquals(
            listOf(CopyKey.REMADE_ACCOUNT_CONFIRM, CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT, CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS),
            confirming(emptySet()).confirmLines.map { it.key },
            "nothing noted: every change was synced, and nothing more is said",
        )
    }
}
