package io.silencelen.andvari.core.ios

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Four places on the iPhone put a whole new file over an older one with a rename. Each then syncs the folder, which asks the
 * disk to take the rename, before it goes on. These files compile only for the iPhone, so their code is read here.
 */
class IosFolderSyncedAfterARenameTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    /** The code of [function] in [owner], from [file] of core's iPhone sources, without its comments. */
    private fun body(file: String, owner: String, function: String): String {
        val text = repo.resolve("core/src/iosMain/kotlin/io/silencelen/andvari/core/$file").readText()
        val at = text.indexOf(owner)
        assertTrue(at >= 0, "the guard: $owner in $file")
        val start = text.indexOf(function, at)
        assertTrue(start >= 0, "the guard: $function of $owner")
        val end = listOf("\n    override fun ", "\n    /**", "\n}").map { text.indexOf(it, start) }.filter { it >= 0 }.min()
        return text.substring(start, end).lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")
    }

    /** [function] of [owner] puts its new file in place with [puts], and syncs the folder after that. */
    private fun assertTheFolderIsSynced(file: String, owner: String, function: String, puts: String) {
        val body = body(file, owner, function)
        val put = body.indexOf(puts)
        assertTrue(put >= 0, "the guard: $owner puts its new file in place with $puts")
        assertTrue(body.indexOf("syncFolder(", put) >= 0, "$owner: the folder is synced once the new file is in place")
    }

    @Test
    fun aSealedRecord() = assertTheFolderIsSynced("ios/IosStorage.kt", "class FileFillSnapshots(", "override fun write(", "rename(tmp, path)")

    @Test
    fun theRecordThatAutofillUnlocksWith() = assertTheFolderIsSynced("ios/IosStorage.kt", "class FileFillUnlock(", "override fun write(", "rename(tmp, path)")

    @Test
    fun aFileSetAside() = assertTheFolderIsSynced("ios/IosStorage.kt", "class FileBlobStore(", "override fun put(", "rename(tmp, path)")

    @Test
    fun theDeviceState() = assertTheFolderIsSynced("client/DeviceState.ios.kt", "class IosDeviceStateFile(", "override fun replace(", "writeToFile(path")
}
