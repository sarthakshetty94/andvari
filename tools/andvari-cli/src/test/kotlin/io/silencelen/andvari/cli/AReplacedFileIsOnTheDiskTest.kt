package io.silencelen.andvari.cli

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A file of the tool's own that takes an older one's place is on the disk before it does, and the disk is asked to take the
 * rename before the tool goes on. Whether something is on the disk can't be seen from here, so those calls and their order are
 * read in the code.
 */
class AReplacedFileIsOnTheDiskTest {
    @Test
    fun aFileOfTheToolsOwn() {
        val code = File("src/main/kotlin/io/silencelen/andvari/cli/Storage.kt").readText()
            .substringAfter("override fun replace(text: String) {", "").substringBefore("\n    }")
        val steps = listOf("ch.force(true)", "Files.move(tmp, f.toPath()", "renameOnDisk(f)")
        var at = -1
        for (step in steps) {
            val next = code.indexOf(step, at + 1)
            assertTrue(next > at, "`$step` comes after the steps before it: $steps")
            at = next
        }
    }
}
