package io.silencelen.andvari.app.trust

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/**
 * On the phone, a file that takes another's place is on the disk before it does, and the disk is asked to take the rename
 * before the app goes on. That goes for the records of saves and moves that aren't done, the files set aside for a save, a
 * login that autofill caught, and what the app keeps about its servers and its sign-in. Whether something is on the disk
 * can't be seen from here, so those calls and their order are read in the code.
 */
class AFileIsOnTheDiskBeforeItReplacesAnotherOnPhoneTest {
    /** The code from [start] in [file] to the end of that function, which stands [indent] spaces in; without its comments. */
    private fun code(file: String, start: String, indent: Int): String = File("src/main/kotlin/io/silencelen/andvari/app/trust/$file").readText()
        .substringAfter(start, "").substringBefore("\n" + " ".repeat(indent) + "}")
        .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("//.*"), "")

    private fun inThisOrder(code: String, vararg steps: String) {
        var at = -1
        for (step in steps) {
            val next = code.indexOf(step, at + 1)
            assertTrue(next > at, "`$step` comes after the steps before it: ${steps.toList()}")
            at = next
        }
    }

    @Test
    fun aKeptRecordAndAFileSetAside() = inThisOrder(
        code("AndroidContentStores.kt", "fun writeReplacing(", 4),
        "out.fd.sync()", "Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING", "renameOnDisk(target)",
    )

    @Test
    fun aLoginThatAutofillCaught() = inThisOrder(
        code("AndroidContentStores.kt", "override fun add(id: String, bytes: ByteArray): Boolean = runCatching {", 4),
        "out.fd.sync()", "Files.move(tmp.toPath(), target.toPath())", "renameOnDisk(target)",
    )

    /** AtomicFile goes on even if the disk didn't take the new file, so the app puts the file on the disk itself. */
    @Test
    fun whatTheAppKeepsAboutItsServersAndItsSignIn() {
        for (kept in listOf("internal class PlainStateFile(", "internal class AtomicBytes(")) {
            inThisOrder(code("TrustSeam.kt", kept, 0), "out.fd.sync()", "atomic.finishWrite(out)", "renameOnDisk(atomic.baseFile)")
        }
    }

    @Test
    fun aRecordStillReadsAsItWasWritten() {
        val dir = Files.createTempDirectory("andvari-on-disk").toFile()
        try {
            val record = File(dir, "kept/record")
            for (bytes in listOf(byteArrayOf(1, 2, 3), byteArrayOf(4))) {
                assertTrue(AppFiles.writeReplacing(record, bytes))
                assertContentEquals(bytes, record.readBytes())
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
