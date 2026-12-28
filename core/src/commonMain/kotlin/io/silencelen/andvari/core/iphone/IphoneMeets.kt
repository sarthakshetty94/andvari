package io.silencelen.andvari.core.iphone

/**
 * A row that came up in the place of presses ([IphoneRowList.meets]). VoiceOver has to meet it if one of those presses was
 * the one in use. [row]: the row's id; [presses]: theirs; [key]: a new one each time that the row comes up like that. [rows]:
 * the ids of all the rows of its notice, from top to bottom, with [row] as the first. If VoiceOver doesn't get there in time,
 * all of them are said.
 */
class IphoneMeet internal constructor(val row: String, val presses: List<String>, val key: String, val rows: List<String>)

/**
 * The rows that VoiceOver has to meet where they come up in the place of a press ([IphoneForm.toMeet]), such as a notice
 * that is the only one to say what it says. The list names such a row with the presses that went from its place, however
 * they went ([IphoneMeet]). A row that now says something else is also named with the press right under it, as a rule its
 * Close, and with those that went from under it.
 *
 * A press was in a row's place if nothing that still stands is between them: no other press, and no other row to meet. The
 * presses in the top bar and those in a menu are not among the page's rows, so they are in no row's place. The engine can
 * say its next notice a moment after the last one went, while VoiceOver is still on its way, so a press that went within
 * the last second counts too. On a new page no row is named: there VoiceOver goes through the page in its own order.
 */
internal class IphoneMeets(private val clock: () -> Long) {
    /**
     * A list that was read: its page; the ids of all its rows ([stood]); those of its presses and its rows to meet, from top
     * to bottom ([places]); its rows to meet, as the build gave them ([named]); and those that the list then names ([meets]).
     */
    private class Read(val page: String, val stood: Set<String>, val places: Set<String>, val named: Map<String, Named>, val meets: Map<String, IphoneMeet>)

    /** A row to meet: the ids of its notice's [rows], and what they say ([words]). */
    private class Named(val rows: List<String>, val words: List<String>)

    /** A [press] that went at [ms]. [under]: the nearest place above it that still stood then; null is the top of the page. */
    private class Gone(val press: String, val under: String?, val ms: Long)

    private var last: Read? = null
    private var gone: List<Gone> = emptyList()
    private var made = HashMap<String, Named>()
    private var keys = 0

    /** A list is being built: it has no row to meet yet. */
    fun begin() {
        made = HashMap()
    }

    /**
     * The row [id] of the list being built has to be met where it comes up in the place of a press. [rows]: the ids of all the
     * rows of its notice; [words]: what they say.
     */
    fun name(id: String, rows: List<String>, words: List<String>) {
        made[id] = Named(rows, words)
    }

    /** [rows] were just read for [page]: the rows to meet among them that stand in the place of a press that is gone. */
    fun read(rows: List<IphoneRow>, page: String): List<IphoneMeet> {
        val before = last?.takeIf { it.page == page }
        val stood = HashSet<String>()
        val places = LinkedHashSet<String>()
        val inMenus = HashSet<String>()
        IphoneForm.walk(rows) { row ->
            stood += row.id
            if (row is IphoneRow.Many) for (entry in row.entries) for (item in entry.menu) inMenus += item.id
            if (row is IphoneRow.Press) {
                for (item in row.menu) inMenus += item.id
                if (row.place == IphonePressPlace.LIST && row.id !in inMenus) places += row.id
            } else if (row.id in made) {
                places += row.id
            }
        }
        val now = clock()
        val goes = ArrayList<Gone>()
        if (before != null) {
            var above: String? = null
            for (id in before.places) if (id in places) above = id else if (id !in before.named) goes += Gone(id, above, now)
            gone = gone.filter { now - it.ms < IphoneTrustModel.LINES_FIRST_SECOND_MS } + goes
        } else {
            gone = goes
        }
        val meets = LinkedHashMap<String, IphoneMeet>()
        val order = places.toList()
        for ((i, id) in order.withIndex()) {
            val named = made[id] ?: continue
            val upper = order.getOrNull(i - 1)
            fun wentFrom(under: String?) = gone.filter { it.under == under }.map { it.press }
            val presses = wentFrom(upper)
            val comes = before != null && id !in before.stood
            // It stood there already, but said something else or was not a row to meet. The press right under it, as a rule
            // its Close, is still the same one, or that one went with what the row said before and another took its place.
            val changed = before != null && id in before.stood && before.named[id]?.words != named.words
            val meet = when {
                changed -> IphoneMeet(id, presses + wentFrom(id) + listOfNotNull(order.getOrNull(i + 1)?.takeIf { it !in made }), (++keys).toString(), named.rows)
                goes.any { it.under == upper } || comes && presses.isNotEmpty() -> IphoneMeet(id, presses, (++keys).toString(), named.rows)
                else -> before?.meets?.get(id)
            }
            if (meet != null) meets[id] = meet
        }
        // A copy: a build at a tap names its rows into [made] too, and one can run before the app reads the next list.
        last = Read(page, stood, places, HashMap(made), meets)
        return meets.values.toList()
    }
}
