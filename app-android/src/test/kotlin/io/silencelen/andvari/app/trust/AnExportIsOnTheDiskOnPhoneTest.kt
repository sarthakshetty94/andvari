package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the app writes into a document that the person picked is on the disk before the document is closed and counts as saved: a
 * backup, any other export, and a file saved from an item. Whether something is on the disk can't be seen from here, so that
 * call and its place are read in the code: after the last write, and while the document is still open.
 */
class AnExportIsOnTheDiskOnPhoneTest {
    /** The block that [opens] in [file] from [function] on, up to the brace that closes it, without the comments. */
    private fun block(file: String, function: String, opens: String): String {
        val code = File("src/main/kotlin/io/silencelen/andvari/app/trust/$file").readText()
            .substringAfter(function, "").substringAfter(opens, "")
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("//.*"), "")
        var depth = 1
        return code.takeWhile { c ->
            if (c == '{') depth++
            if (c == '}') depth--
            depth > 0
        }
    }

    private fun onTheDiskAtItsEnd(block: String, write: String, sync: String) {
        assertTrue(write in block, "bed: it is written there")
        val after = block.substringAfterLast(write)
        assertTrue(sync in after, "`$sync` comes after the last write, before the document is closed")
        val rest = after.substringAfter(sync)
        assertEquals("", rest.trim(), "and it is the last step there, in no block of its own")
    }

    @Test
    fun aBackup() = onTheDiskAtItsEnd(block("VaultTransferScreens.kt", "internal fun writeAndCheckFrom(", "out.use { o ->"), "o.write(", "putOnDisk(o)")

    @Test
    fun anyOtherExport() = onTheDiskAtItsEnd(block("VaultTransferScreens.kt", "internal fun writeAndCheck(", "out.use {"), "it.write(", "putOnDisk(it)")

    @Test
    fun aFileSavedFromAnItem() = onTheDiskAtItsEnd(block("VaultItemsScreens.kt", "private fun writeTruncated(", "out.use {"), "it.write(", "putOnDisk(it)")
}
