package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A file that takes another file's place is on the disk before it does, and the disk is asked to take its rename before the app
 * says that the file was written: the app's own records, an export or a file saved from an item, and a backup. A copy that is
 * made on another volume is on the disk before its source goes. Whether something is on the disk can't be seen from here, so
 * those calls and their order are read in the code.
 */
class AFileIsOnTheDiskBeforeItReplacesAnotherTest {
    private val main = File("src/main/kotlin")

    /** What stands in [file] from [start] to the line [end], without the comments. */
    private fun code(file: String, start: String, end: String = "\n}"): String = File(main, "io/silencelen/andvari/desktop/trust/$file").readText()
        .substringAfter(start, "").substringBefore(end)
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
    fun aRecordOfTheAppsOwn() = inThisOrder(
        code("DesktopStores.kt", "internal fun replaceOwnerOnly("),
        "it.fd.sync()", "Files.move(tmp, target.toPath()", "renameOnDisk(target)",
    )

    /** The copy of a vault that moves with its server: the disk is asked to take its new name before the records name it. */
    @Test
    fun aVaultsCopyThatGetsANewName() = inThisOrder(
        code("DesktopStores.kt", "internal fun moveCopyWithoutReplacing("),
        "Files.move(a.toPath(), b.toPath())", "renameOnDisk(main.second)",
    )

    @Test
    fun anExportOrAFileSavedFromAnItem() {
        inThisOrder(code("DesktopFiles.kt", "internal fun writeAndCheck("), "it.write(bytes)", "it.fd.sync()", "readBack()")
        inThisOrder(
            code("DesktopFiles.kt", "internal fun writeVerified("),
            "writeAndCheck({ FileOutputStream(tmp) }", "Files.move(tmp.toPath(), dest.toPath()", "renameOnDisk(dest)", "FileWritten(ExportWrite.SAVED)",
            "Files.move(tmp.toPath(), survivor.toPath())", "renameOnDisk(kept)", "FileWritten(ExportWrite.NOT_WRITTEN, kept.name)",
        )
    }

    @Test
    fun aBackup() {
        inThisOrder(code("DesktopFiles.kt", "override fun container()", "\n\n"), "made(CONTAINER_PREFIX, kept = true)")
        inThisOrder(
            code("DesktopFiles.kt", "internal fun moveIntoPlace("),
            "Files.move(tmp.toPath(), dest.toPath()", "renameOnDisk(dest)", "FileWritten(ExportWrite.SAVED)",
            "Files.move(tmp.toPath(), survivor.toPath())", "renameOnDisk(kept)", "FileWritten(ExportWrite.NOT_WRITTEN, kept.name)",
        )
    }

    /** The earlier version's copy, where the data folder lies on two volumes. */
    @Test
    fun aCopyOnAnotherVolume() {
        inThisOrder(
            code("OldQueueKept.kt", "internal fun copyThenRemove(", "\n    }"),
            "Files.copy(from.toPath(), to.toPath()", "onTheDisk(to)", "Files.delete(from.toPath())",
        )
        inThisOrder(code("OldQueueKept.kt", "private fun onTheDisk(", "\n\n"), "it.force(true)", ".isSuccess", "renameOnDisk(f)")
    }

    /**
     * Every place that moves a file over an older one. Two of them don't put the file on the disk first, because the app can
     * do without it: its log, and the copy of its crypto library, which it checks at each start.
     */
    @Test
    fun noOtherFileIsMovedOverAnOlderOne() {
        val replacing = main.walkTopDown().filter { it.isFile && "StandardCopyOption.REPLACE_EXISTING" in it.readText() }.map { it.name }.sorted().toList()
        assertEquals(
            listOf("DesktopDiagnostics.kt", "DesktopFiles.kt", "DesktopStores.kt", "NativeSodium.kt"), replacing,
            "a new place that moves a file over an older one puts it on the disk first, and has a case above",
        )
    }
}
