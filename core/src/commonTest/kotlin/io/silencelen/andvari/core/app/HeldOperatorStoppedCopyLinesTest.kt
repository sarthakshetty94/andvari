package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The card of an account held as its server's operator: the line that this phone's copy may hold saves the server no
 * longer has, and the confirmation before the removal on each of its roads, where no vault kept under Recently removed
 * goes, and where some go or this phone cannot tell how many.
 */
class HeldOperatorStoppedCopyLinesTest {
    private val label = InstanceLabel("Home", "https://h.example", ServerKind.PRIVATE_SERVER, false)
    private val email = "a@h.example"

    /** Changes not sent: not known, none, one, many. */
    private val unsentCounts = listOf(null, 0, 1, 3)

    /** Vaults kept under Recently removed that go with the account: none, two, and a count this phone cannot tell. */
    private val heldCounts = listOf(0, 2, null)

    private fun card(unsent: Int?, noCopy: Boolean = false, held: Int? = 0, stopped: Boolean) =
        HeldOperatorAccount(email, label, unsent, noCopy, heldCopies = held, stopped = stopped)

    @Test fun aStoppedCopyKeptHereHasTheLineThatItMayHoldSavesTheServerNoLongerHas() {
        for (unsent in unsentCounts) for (held in heldCounts) {
            val line = card(unsent, held = held, stopped = true).stoppedLine
            assertEquals(CopyKey.OPERATOR_HELD_REMOVE_STOPPED_COPY, line?.key, "stopped, unsent $unsent, kept vaults $held")
            assertEquals(emptyList<String>(), line?.values, "stopped, unsent $unsent, kept vaults $held: the line has no values")
        }
    }

    @Test fun noCopyKeptHereHasNoStopLineEvenWhereStopped() {
        for (unsent in unsentCounts) for (held in heldCounts) {
            assertNull(card(unsent, noCopy = true, held = held, stopped = true).stoppedLine, "no copy kept, stopped, unsent $unsent, kept vaults $held")
        }
    }

    @Test fun aCopyNotStoppedHasNoStopLine() {
        for (unsent in unsentCounts) for (held in heldCounts) {
            assertNull(card(unsent, held = held, stopped = false).stoppedLine, "not stopped, unsent $unsent, kept vaults $held")
            assertNull(card(unsent, noCopy = true, held = held, stopped = false).stoppedLine, "no copy kept, not stopped, unsent $unsent, kept vaults $held")
        }
    }

    /** The confirmation's key and its values. */
    private fun removeSaid(unsent: Int?, noCopy: Boolean, held: Int?, stopped: Boolean): Pair<CopyKey, List<String>> =
        card(unsent, noCopy, held, stopped).removeLine.let { it.key to it.values }

    /**
     * One road of the confirmation: the first answer where no kept vault goes, the second where two go and where this phone
     * cannot tell how many.
     */
    private fun assertRoad(unsent: Int?, noCopy: Boolean, stopped: Boolean, none: Pair<CopyKey, List<String>>, some: Pair<CopyKey, List<String>>) {
        val road = "unsent $unsent, no copy kept $noCopy, stopped $stopped"
        assertEquals(none, removeSaid(unsent, noCopy, 0, stopped), "$road, no kept vault goes")
        for (held in listOf(2, null)) assertEquals(some, removeSaid(unsent, noCopy, held, stopped), "$road, kept vaults $held")
    }

    @Test fun noCopyKept_theKeptLineOnlyWhereKeptVaultsGo() {
        for (stopped in listOf(true, false)) for (unsent in unsentCounts) {
            assertRoad(
                unsent, noCopy = true, stopped = stopped,
                none = CopyKey.OPERATOR_HELD_REMOVE_NO_COPY to listOf(email),
                some = CopyKey.OPERATOR_HELD_REMOVE_NO_COPY_KEPT to listOf(email),
            )
        }
    }

    @Test fun unsentNotKnown_theKeptLineOnlyWhereKeptVaultsGo() {
        for (stopped in listOf(true, false)) {
            assertRoad(
                null, noCopy = false, stopped = stopped,
                none = CopyKey.OPERATOR_HELD_REMOVE_UNKNOWN to listOf(email),
                some = CopyKey.OPERATOR_HELD_REMOVE_UNKNOWN_KEPT to listOf(email),
            )
        }
    }

    @Test fun nothingUnsentOverAStoppedCopy_onlyWhatIsDeletedWhetherKeptVaultsGoOrNot() {
        assertRoad(
            0, noCopy = false, stopped = true,
            none = CopyKey.OPERATOR_HELD_REMOVE_DELETES_COPY to listOf(email),
            some = CopyKey.OPERATOR_HELD_REMOVE_DELETES_COPY to listOf(email),
        )
    }

    @Test fun nothingUnsentOverACopyNotStopped_theLinesOfACopyNotStoppedStand() {
        assertRoad(
            0, noCopy = false, stopped = false,
            none = CopyKey.OPERATOR_HELD_REMOVE_LOSES to listOf(email, "0"),
            some = CopyKey.OPERATOR_HELD_REMOVE_ALL_SENT_KEPT to listOf(email),
        )
    }

    @Test fun oneUnsent_theKeptLineOnlyWhereKeptVaultsGo() {
        for (stopped in listOf(true, false)) {
            assertRoad(
                1, noCopy = false, stopped = stopped,
                none = CopyKey.OPERATOR_HELD_REMOVE_LOSES to listOf(email, "1"),
                some = CopyKey.OPERATOR_HELD_REMOVE_LOSES_ONE_KEPT to listOf(email),
            )
        }
    }

    @Test fun manyUnsent_theKeptLineOnlyWhereKeptVaultsGo() {
        for (stopped in listOf(true, false)) {
            assertRoad(
                3, noCopy = false, stopped = stopped,
                none = CopyKey.OPERATOR_HELD_REMOVE_LOSES to listOf(email, "3"),
                some = CopyKey.OPERATOR_HELD_REMOVE_LOSES_KEPT to listOf(email, "3"),
            )
        }
    }
}
