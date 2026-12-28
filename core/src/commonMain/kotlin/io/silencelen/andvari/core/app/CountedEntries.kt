package io.silencelen.andvari.core.app

/**
 * What a question read, entry by entry, beside the numbers it says, where its yes deletes an account's data from this
 * device: the logins the phone caught ([caught]) and the passkeys the AutoFill extension made ([passkeys]) that wait, each
 * by its id with what the store holds under it; the vaults kept under "Recently removed" that go ([vaults]), each by its
 * address, its account and its own id; and the changes that go without having synced ([changes]), each by its kind and its
 * id with a digest of what lies under it. A part is null where this device could not tell.
 *
 * A number does not say which entries it counted: a newer catch for the same login takes the waiting one's place, one kept
 * vault can come back to the account while another is taken from it, and one change can sync while another is made. So a
 * yes holds for the very entries its question read, and for no others ([sameAs]).
 */
internal class CountedEntries private constructor(
    val caught: Map<String, String>?,
    val passkeys: Map<String, String>?,
    val vaults: Set<String>?,
    val changes: Map<String, String>?,
    private val read: Boolean,
) {
    constructor(caught: Map<String, String>?, passkeys: Map<String, String>?, vaults: Set<String>?, changes: Map<String, String>?) :
        this(caught, passkeys, vaults, changes, read = true)

    /** The ids of the caught logins this reading found: what a yes names. Null: it could not tell, and the yes covers every one. */
    val caughtIds: Set<String>? get() = caught?.keys

    /**
     * Whether [now], another reading, found the very same entries. A part that neither reading could tell is the same: the
     * question said that this device can't tell, and a yes to it covers whatever is there. [NOT_READ] is the same as
     * nothing, not even as itself.
     */
    fun sameAs(now: CountedEntries): Boolean =
        read && now.read && caught == now.caught && passkeys == now.passkeys && vaults == now.vaults && changes == now.changes

    /** Numbers only: never an id, and nothing of what an entry holds. */
    override fun toString(): String =
        if (read) "CountedEntries(caught=${caught?.size}, passkeys=${passkeys?.size}, vaults=${vaults?.size}, changes=${changes?.size})"
        else "CountedEntries(not read)"

    companion object {
        /** Nothing was read: a question made without its entries. No yes to it holds ([sameAs]). */
        val NOT_READ = CountedEntries(null, null, null, null, read = false)

        /** The kind of a signed change to a shared vault, as the first part of its key among [changes]. */
        const val SIGNED = "signed"

        /** Whether [key], of an entry among [changes], is that of a signed change to a shared vault. */
        fun isSigned(key: String): Boolean = key.startsWith("$SIGNED|")
    }
}

/**
 * The caught logins a yes named, as the marks of an end keep them at rest: the ids alone, which say nothing of the logins.
 * A start that finishes the end takes those and no others, so a login caught after the question stays.
 */
internal object CaughtNamed {
    private const val FIELD = "caught:"

    /** The field that names [ids]; null where the question could not tell (null), and then every one goes. An id that is not a queue's is left out: that login stays. */
    fun field(ids: Set<String>?): String? = ids?.let { FIELD + it.filter(SaveQueue::validId).joinToString(",") }

    /** Whether [text] is such a field. */
    fun isField(text: String?): Boolean = text != null && text.startsWith(FIELD)

    /** The ids [field] names; null where there is no field, as where the question could not tell. One that does not read names none. */
    fun ids(field: String?): Set<String>? {
        if (field == null) return null
        if (!isField(field)) return emptySet()
        val ids = field.removePrefix(FIELD).split(',').filter { it.isNotEmpty() }
        return if (ids.all(SaveQueue::validId)) ids.toSet() else emptySet()
    }
}
