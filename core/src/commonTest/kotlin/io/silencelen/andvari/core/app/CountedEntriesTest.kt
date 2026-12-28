package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a question read, entry by entry ([CountedEntries]), and the field that names a yes's caught logins in the marks an
 * end keeps at rest ([CaughtNamed]).
 */
class CountedEntriesTest {
    private val caught = mapOf("a" to "held-a", "b" to "held-b")
    private val passkeys = mapOf("p" to "held-p")
    private val vaults = setOf("https://h.example|me|family")
    private val changes = mapOf("change|1" to "digest-1", "signed|2" to "digest-2")
    private val asked = CountedEntries(caught, passkeys, vaults, changes)

    @Test fun aReadingOfTheVerySameEntriesIsTheSame() {
        assertTrue(asked.sameAs(CountedEntries(caught.toMap(), passkeys.toMap(), vaults.toSet(), changes.toMap())))
    }

    @Test fun oneDifferentEntryInAnyPartIsAnotherReadingAtTheSameNumber() {
        assertFalse(asked.sameAs(CountedEntries(mapOf("a" to "held-a", "c" to "held-b"), passkeys, vaults, changes)), "another login's id")
        assertFalse(asked.sameAs(CountedEntries(mapOf("a" to "held-a", "b" to "held-c"), passkeys, vaults, changes)), "the same id holds something else")
        assertFalse(asked.sameAs(CountedEntries(caught, mapOf("q" to "held-p"), vaults, changes)), "another passkey's id")
        assertFalse(asked.sameAs(CountedEntries(caught, mapOf("p" to "held-q"), vaults, changes)), "the same passkey's id holds something else")
        assertFalse(asked.sameAs(CountedEntries(caught, passkeys, setOf("https://h.example|me|work"), changes)), "another kept vault")
        assertFalse(asked.sameAs(CountedEntries(caught, passkeys, setOf("https://h.example|you|family"), changes)), "another account's vault of the same id")
        assertFalse(asked.sameAs(CountedEntries(caught, passkeys, vaults, mapOf("change|1" to "digest-1", "signed|3" to "digest-2"))), "another change's id")
        assertFalse(asked.sameAs(CountedEntries(caught, passkeys, vaults, mapOf("change|1" to "digest-1", "signed|2" to "digest-3"))), "the same change's id holds something else")
        assertFalse(asked.sameAs(CountedEntries(caught, passkeys, vaults, mapOf("change|1" to "digest-1", "change|2" to "digest-2"))), "a change of another kind")
    }

    @Test fun aPartThatNeitherReadingCouldTellIsTheSame() {
        assertTrue(CountedEntries(null, passkeys, vaults, changes).sameAs(CountedEntries(null, passkeys, vaults, changes)))
        assertTrue(CountedEntries(caught, null, vaults, changes).sameAs(CountedEntries(caught, null, vaults, changes)))
        assertTrue(CountedEntries(caught, passkeys, null, changes).sameAs(CountedEntries(caught, passkeys, null, changes)))
        assertTrue(CountedEntries(caught, passkeys, vaults, null).sameAs(CountedEntries(caught, passkeys, vaults, null)))
        assertTrue(CountedEntries(null, null, null, null).sameAs(CountedEntries(null, null, null, null)))
    }

    @Test fun aPartThatOnlyOneReadingCouldTellIsAnother() {
        assertFalse(asked.sameAs(CountedEntries(null, passkeys, vaults, changes)))
        assertFalse(asked.sameAs(CountedEntries(caught, null, vaults, changes)))
        assertFalse(asked.sameAs(CountedEntries(caught, passkeys, null, changes)))
        assertFalse(asked.sameAs(CountedEntries(caught, passkeys, vaults, null)))
        assertFalse(CountedEntries(null, passkeys, vaults, changes).sameAs(asked))
        assertFalse(CountedEntries(caught, null, vaults, changes).sameAs(asked))
        assertFalse(CountedEntries(caught, passkeys, null, changes).sameAs(asked))
        assertFalse(CountedEntries(caught, passkeys, vaults, null).sameAs(asked))
        assertFalse(CountedEntries(null, null, null, null).sameAs(CountedEntries(emptyMap(), emptyMap(), emptySet(), emptyMap())), "can't tell isn't none")
    }

    @Test fun aQuestionMadeWithoutAReadingHoldsForNothing() {
        assertFalse(CountedEntries.NOT_READ.sameAs(CountedEntries.NOT_READ), "not even for itself")
        assertFalse(CountedEntries.NOT_READ.sameAs(CountedEntries(null, null, null, null)), "a store that can't be read was read: that is another value")
        assertFalse(CountedEntries(null, null, null, null).sameAs(CountedEntries.NOT_READ))
        assertFalse(asked.sameAs(CountedEntries.NOT_READ))
        assertFalse(CountedEntries.NOT_READ.sameAs(asked))
    }

    @Test fun theIdsAYesNamesAreTheCaughtLoginsOfItsReading() {
        assertEquals(setOf("a", "b"), asked.caughtIds)
        assertEquals(emptySet(), CountedEntries(emptyMap(), null, null, null).caughtIds, "none waited: none is named")
        assertNull(CountedEntries(null, passkeys, vaults, changes).caughtIds, "it couldn't tell: the yes covers every one")
    }

    @Test fun itsTextHoldsNumbersOnly() {
        assertEquals("CountedEntries(caught=2, passkeys=1, vaults=1, changes=2)", asked.toString())
        assertEquals("CountedEntries(caught=null, passkeys=null, vaults=null, changes=null)", CountedEntries(null, null, null, null).toString())
        assertNotEquals(CountedEntries(null, null, null, null).toString(), CountedEntries.NOT_READ.toString())
    }

    // ---- the field of a mark at rest ----

    @Test fun aFieldReadsBackTheIdsItNames() {
        val crypto = createCryptoProvider()
        val ids = List(3) { SaveQueue.newId(crypto) }.toSet()
        val field = CaughtNamed.field(ids)
        assertTrue(CaughtNamed.isField(field))
        assertFalse(field.orEmpty().any { it == '|' || it == '\n' }, "it stands in a line of fields")
        assertEquals(ids, CaughtNamed.ids(field))
        assertEquals(emptySet(), CaughtNamed.ids(CaughtNamed.field(emptySet())), "a yes that named none")
    }

    @Test fun noFieldNamesEveryOneAndAFieldThatDoesNotReadNamesNone() {
        assertNull(CaughtNamed.field(null), "the question couldn't tell: no field")
        assertNull(CaughtNamed.ids(null), "no field, as an earlier build wrote the mark: every one")
        assertEquals(emptySet(), CaughtNamed.ids("something else"), "a field that isn't one keeps the logins")
        assertEquals(emptySet(), CaughtNamed.ids("caught:not an id"), "a damaged field keeps the logins")
    }

    @Test fun anIdThatIsNotAQueuesIsLeftOutOfTheField() {
        val id = SaveQueue.newId(createCryptoProvider())
        assertEquals(setOf(id), CaughtNamed.ids(CaughtNamed.field(setOf(id, "a|b\nc"))), "that login stays")
    }
}
