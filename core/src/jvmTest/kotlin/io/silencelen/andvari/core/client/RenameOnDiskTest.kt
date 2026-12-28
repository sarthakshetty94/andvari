package io.silencelen.andvari.core.client

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [renameOnDisk], and a backup's own file that stays once it is checked ([FileBackupScratch]), run on this computer's files.
 * Whether a rename is on the disk can't be seen from here, so the calls that ask for it are read in the code.
 */
class RenameOnDiskTest {
    private val dir: File = Files.createTempDirectory("andvari-on-disk").toFile()
    private val bytes = "as written".encodeToByteArray()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun code(): String =
        listOf(File("."), File("core")).map { File(it, "src/jvmShared/kotlin/io/silencelen/andvari/core/client/RenameOnDisk.kt") }.first { it.isFile }.readText()
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("//.*"), "")

    @Test
    fun aRenamedFileStaysAsItIs() {
        val file = File(dir, "record").apply { writeBytes(bytes) }
        renameOnDisk(file)
        assertContentEquals(bytes, file.readBytes())
        assertEquals(listOf("record"), dir.list()?.toList(), "nothing is left beside it")
    }

    @Test
    fun itIsNeverAFailure() {
        renameOnDisk(File(dir, "none"))
        renameOnDisk(File(File(dir, "no-folder"), "none"))
        assertEquals(emptyList(), dir.list()?.toList(), "and it makes no file")
    }

    @Test
    fun aKeptBackupReadsAsItWasWritten() {
        val made = FileBackupScratch.create(dir, "backup-", kept = true)
        made.write(bytes)
        val read = made.source()
        assertContentEquals(bytes, read.read(0, bytes.size))
        assertContentEquals(bytes, made.source().read(0, bytes.size), "asked again, it is the same file")
        made.delete()
        assertEquals(emptyList(), dir.list()?.toList())
    }

    @Test
    fun theDiskIsAsked() {
        val rename = code()
        val file = rename.indexOf("runCatching { force(path, StandardOpenOption.WRITE) }")
        val folder = rename.indexOf("runCatching { force(path.parent, StandardOpenOption.READ) }")
        assertTrue(file >= 0, "for the file under its new name")
        assertTrue(folder > file, "then for its folder, whatever came of the first")
        assertTrue("FileChannel.open(path, *options).use { it.force(true) }" in rename, "and each call waits for the disk")
    }
}
