package io.silencelen.andvari.core.app.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The iPhone's offline copy is given the file system's existence check, read from the source (JVM only: the iPhone's
 * own code compiles only on a Mac). Without it, reading the mark of a copy while its vault is held in memory opens the
 * database, which makes the file, and the check for a copy at rest then finds the file the app made itself.
 */
class IphoneCacheFilesTakeTheExistenceCheckTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    /** The text of the call whose opening parenthesis is at [open], up to the parenthesis that closes it. */
    private fun callAt(text: String, open: Int): String {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return text.substring(open, i + 1)
                }
            }
        }
        error("the call that opens at $open never closes")
    }

    @Test
    fun theIphonesCacheFilesAreGivenTheExistenceCheck() {
        val seam = repo.resolve("core/src/iosMain/kotlin/io/silencelen/andvari/core/ios/IosAppSeam.kt")
        assertTrue(seam.isFile, "the seam is in place: $seam")
        val text = seam.readText()
        val made = "cacheFiles = SqliteVaultCacheFiles("
        val at = text.indexOf(made)
        assertTrue(at >= 0, "the iPhone makes its offline copy's files with SqliteVaultCacheFiles")
        assertTrue(text.indexOf(made, at + 1) < 0, "the iPhone makes them in one place")
        val call = callAt(text, at + made.length - 1)
        assertTrue(call.contains("IosFiles::exists"), "the existence check is given: $call")
    }
}
