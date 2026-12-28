package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/** Which rows of a page stand in the place of a press that is gone, and of which one ([IphoneMeets]). */
class IphoneMeetsTest {
    private val b = RowsBed()
    private var page = "meets:one"

    private fun list(build: () -> List<IphoneRow>): IphoneRowList = b.form.list(page, false, false, false, build)

    /** The page's rows from top to bottom ([row]); answers those that the list names. */
    private fun read(vararg rows: String): List<IphoneMeet> = list { rows.map { row(it) } }.meets

    /**
     * One row of the page being built. A name that starts with "press" is a press, one that starts with "bar" a press in the
     * top bar, and one that starts with "menu" the bar's menu, with a press of that name in it and another one. Any other is a
     * line to meet, with its words after a colon.
     */
    private fun row(name: String): IphoneRow {
        val words = IphoneText.Plain(name.substringAfter(": "))
        return when {
            name.startsWith("press") -> b.form.press(name, words, null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run -> run.done() }
            name.startsWith("bar") -> b.form.barPress(name, words, IphonePressStyle.QUIET, true, IphonePressPlace.BAR_TRAILING, "lock") { _, run -> run.done() }
            name.startsWith("menu") -> b.form.barMenu(
                "menu", words, IphonePressStyle.QUIET, true, IphonePressPlace.BAR_LEADING, "plus",
                listOf(name, "always").map { item -> b.form.menuPress("in the menu: $item", IphoneText.Plain(item), true, "plus") { _, run -> run.done() } },
            )
            else -> name.substringBefore(": ").let { id -> IphoneRow.Line(id, words, IphoneLineLook.PLAIN).also { b.form.toMeet(id, listOf(it)) } }
        }
    }

    /** A notice to meet, drawn as two lines of the page being built. The keys that they are said once by start with [said]. */
    private fun notice(said: String): List<IphoneRow> = listOf("line 1", "line 2")
        .map { IphoneRow.Line(it, IphoneText.Plain(it), IphoneLineLook.PLAIN, onceKey = "$said.$it") }
        .also { b.form.toMeet("line 1", it) }

    /** Each row that the list names, with the presses in whose place it stands. */
    private fun List<IphoneMeet>.places(): Map<String, List<String>> = associate { it.row to it.presses }

    /** The one row that the list names. */
    private fun List<IphoneMeet>.only(): IphoneMeet = assertNotNull(singleOrNull(), "the bed: one row is named")

    private fun List<IphoneMeet>.key(): String = only().key

    @Test
    fun onlyTheLineInThePlaceOfThePressIsNamed() {
        read("press 1", "line 1", "press 2", "line 2")
        assertEquals(mapOf("line 1" to listOf("press 1")), read("line 1", "press 2", "line 2").places())
    }

    @Test
    fun aLineWhosePlaceAnotherPressTakesIsNotNamed() {
        read("press 1", "line")
        assertEquals(emptyMap(), read("press 2", "line").places())
    }

    @Test
    fun aPressThatGoesUnderALineChangesNothing() {
        read("line", "press 1", "press 2")
        assertEquals(emptyMap(), read("line", "press 2").places())
    }

    /** Sync now leaves the top bar whenever a sync runs. */
    @Test
    fun aPressInTheTopBarThatGoesChangesNothing() {
        read("bar", "line")
        assertEquals(emptyMap(), read("line").places())
    }

    @Test
    fun aMenusPressThatGoesChangesNothing() {
        read("menu 1", "line")
        assertEquals(emptyMap(), read("menu 2", "line").places())
    }

    @Test
    fun aNewPageNamesNoLine() {
        read("press", "line")
        page = "meets:two"
        assertEquals(emptyMap(), read("line").places())
    }

    @Test
    fun aLineThatComesWithinASecondOfThePressIsNamed() {
        read("press")
        read()
        b.now += 999
        assertEquals(mapOf("line" to listOf("press")), read("line").places())
    }

    @Test
    fun aLineThatComesASecondAfterThePressIsNotNamed() {
        read("press")
        read()
        b.now += 1_000
        assertEquals(emptyMap(), read("line").places())
    }

    @Test
    fun aLineThatSaysSomethingElseIsNamedWithThePressUnderIt() {
        read("line: one", "press 1", "press 2")
        assertEquals(mapOf("line" to listOf("press 1")), read("line: two", "press 1", "press 2").places())
    }

    /** As above, with a touch on the press after the engine has something else to say and before the app reads the list again. */
    @Test
    fun aLineThatSaysSomethingElseIsNamedThoughATouchCameFirst() {
        var line = "line: one"
        fun read() = list { listOf(row(line), row("press 1")) }
        val press = assertIs<IphoneRow.Press>(read().rows.last(), "the bed: the press")
        line = "line: two"
        press.tap.press(emptyMap())
        assertEquals(mapOf("line" to listOf("press 1")), read().meets.places())
    }

    /** The same words can tell of something new. The press under them is another one then. */
    @Test
    fun aNoticeThatIsSaidAnewIsNamedWithThePressThatWentFromUnderIt() {
        list { notice("first") + row("press 1") }
        assertEquals(mapOf("line 1" to listOf("press 1", "press 2")), list { notice("second") + row("press 2") }.meets.places())
    }

    @Test
    fun aNoticeIsNamedWithAllItsLines() {
        list { listOf(row("press")) + notice("first") }
        assertEquals(listOf("line 1", "line 2"), list { notice("first") }.meets.only().rows)
    }

    /** The list gives the press that goes with a notice for all its words, whether it is drawn in a frame or as lines. */
    @Test
    fun theWordsOfANoticeStandForItsPress() {
        val closes = list {
            val framed = IphoneRow.Notice("framed", IphoneText.Plain("framed"), IphoneTone.PLAIN, true, row("press 1") as IphoneRow.Press, null)
            val lines = notice("first")
            b.form.toldOnce("press 2", lines)
            listOf(framed) + lines + row("press 2") + row("line 3")
        }.closes
        assertEquals(mapOf("framed" to "press 1", "line 1" to "press 2", "line 2" to "press 2"), closes)
    }

    @Test
    fun aLineKeepsItsKeyForAsLongAsItStands() {
        read("press", "line")
        val key = read("line").key()
        b.now += 10_000
        assertEquals(key, read("line").key())
    }

    @Test
    fun eachTimeItComesUpTheKeyIsAnotherOne() {
        read("press 1", "line")
        val first = read("line").key()
        read("press 2", "line")
        assertNotEquals(first, read("line").key())
    }
}
