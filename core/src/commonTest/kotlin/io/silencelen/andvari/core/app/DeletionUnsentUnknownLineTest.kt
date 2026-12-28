package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Where this device can't tell whether its changes have synced (the unsent count is null), the account deletion's
 * question says so in the unsent line's place. A held line may come next, and the closing line is always last.
 */
class DeletionUnsentUnknownLineTest {
    private fun screen(unsent: Int?, held: Int?) = DeletionScreen("a@h.example", null, false, false, unsent, held)

    private fun keys(lines: List<CopyLine>): List<String> = lines.map { it.key.name }

    @Test fun theDeletionThatCannotCountItsUnsentChangesSaysSoAndEndsWithItsClosingLine() {
        assertEquals(listOf("DELETION_UNSENT_UNKNOWN", "DELETION_COUNTS_CLOSE"), keys(screen(null, 0).countLines))
        assertEquals(listOf("DELETION_UNSENT_UNKNOWN", "DELETION_HELD", "DELETION_COUNTS_CLOSE"), keys(screen(null, 2).countLines))
    }

    @Test fun twin_aCountThatCanBeToldKeepsItsLines() {
        assertEquals(emptyList(), keys(screen(0, 0).countLines))
        assertEquals(listOf("DELETION_UNSENT", "DELETION_COUNTS_CLOSE"), keys(screen(2, 0).countLines))
        assertEquals(listOf("DELETION_UNSENT_ONE", "DELETION_COUNTS_CLOSE"), keys(screen(1, 0).countLines))
    }
}
