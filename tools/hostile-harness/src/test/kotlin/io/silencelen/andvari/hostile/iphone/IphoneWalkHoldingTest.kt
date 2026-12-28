package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.core.crypto.Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The walks' check of what the app still holds ([holding]), over texts made here, with no server and no app. A group of
 * a kit is three or four characters of base64url. It counts where it stands apart, or where it's joined to the group
 * before or after it. It doesn't count inside any other run of such characters, which can have the same ones by chance.
 */
class IphoneWalkHoldingTest {
    /** Three groups as a confirm asks for them. A kit's last group has three characters, and the others have four. */
    private val typed = listOf("aB3_", "Q-7x", "k9Z")

    /** An encoded value with [group] in it, from its byte [at] on. */
    private fun encodedWith(group: String, at: Int): String {
        val bytes = ByteArray(33) { (it * 37 + 11).toByte() }
        Bytes.fromB64(group.padEnd(4, 'A')).copyInto(bytes, at)
        return Bytes.toB64(bytes).also { assertTrue(group in it, "the bed: the value has the group in it") }
    }

    /** At the start of an encoded value, in the middle and at the end, also where the value is a part of a longer text. */
    @Test fun aGroupInsideAnEncodedValueDoesNotCount() {
        for (group in typed) for (at in listOf(0, 12, 30)) {
            val value = encodedWith(group, at)
            for (text in listOf(value, "{\"offer\":\"$value\"}", "https://vault.example.com/l/$value")) {
                assertEquals(emptyList(), holding(listOf(text, text.toCharArray()), typed), "nobody typed this, and it counts as $group: $text")
            }
        }
    }

    /** Words that the app itself can hold, and groups that are spelled as a part of them. */
    @Test fun aGroupInsideAWordDoesNotCount() {
        for ((word, group) in listOf("UNDEFINED" to "INE", "UNDEFINED" to "DEFI", JOIN_BASE to "pas", JOIN_BASE to "vari")) {
            assertTrue(group in word, "the bed: the word has the group in it")
            assertEquals(emptyList(), holding(listOf(word), listOf(group)), "nobody typed this, and it counts as $group: $word")
        }
    }

    /** Alone, in a sentence, and joined to the group that follows, as a `String` and as chars. */
    @Test fun aTypedGroupCountsAloneInASentenceAndJoined() {
        val alone = typed.flatMap { listOf(it, "Group 7: $it.", "[$it]", "typed=$it, tries=2") }
        val joined = listOf(" ", "", "-", "_", ", ", "\n").map { typed.joinToString(it) }
        for (text in alone + joined) {
            assertEquals(2, holding(listOf(text, text.toCharArray()), typed).size, "this was typed, and it doesn't count: $text")
        }
    }

    /** The kind of the object, its length, the way to it from where the walk began, and which of the groups it holds. None of its text. */
    @Test fun aHitNamesTheWayToItAndTheGroupByItsNumber() {
        val held = Pair("nothing typed", listOf("nor here", "Group 10: ${typed[1]}.", typed[2].toCharArray()))
        assertEquals(
            listOf("String of 15 characters at Pair.second[1] holds no. 2 of 3", "char[] of 3 characters at Pair.second[2] holds no. 3 of 3"),
            holding(deeplyReached(held, emptyList(), stopAtTheEngine = false), typed),
        )
    }

    /** The engine is asked so: a `String` counts only when it is one of the groups. */
    @Test fun withExactOnlyAStringThatIsAGroupCounts() {
        assertEquals(1, holding(listOf(typed[0], "Group 7: ${typed[0]}.", typed.joinToString("")), typed, exact = true).size)
    }
}
