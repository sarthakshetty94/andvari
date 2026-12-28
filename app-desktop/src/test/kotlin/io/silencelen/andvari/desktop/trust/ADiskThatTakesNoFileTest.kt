package io.silencelen.andvari.desktop.trust

import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A disk that takes every write and refuses the sync. `/dev/null` stands for it: every write to it succeeds, and a sync of
 * it fails. The read-back here gives what was written, as the system's memory does.
 */
class ADiskThatTakesNoFileTest {
    private val nowhere = File("/dev/null")

    @Test
    fun aFileThatIsNotOnTheDiskIsNotSaved() {
        if (!nowhere.exists()) return // Windows has no such place
        val bytes = "as written".encodeToByteArray()
        var removed = 0
        val r = writeAndCheck({ FileOutputStream(nowhere) }, { ByteArrayInputStream(bytes) }, { removed++ }, bytes)
        assertEquals(ExportWrite.NOT_WRITTEN, r, "it isn't saved")
        assertEquals(1, removed, "and what was written is removed")
    }

    /** The opposite: an ordinary file. */
    @Test
    fun aFileOnTheDiskIsSaved() {
        val file = File.createTempFile("andvari-on-disk", ".txt")
        try {
            val bytes = "as written".encodeToByteArray()
            assertEquals(ExportWrite.SAVED, writeAndCheck({ FileOutputStream(file) }, { file.inputStream() }, { file.delete() }, bytes))
            assertTrue(file.readBytes().contentEquals(bytes))
        } finally {
            file.delete()
        }
    }
}
