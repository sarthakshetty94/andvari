package io.silencelen.andvari.app.trust

import android.system.ErrnoException
import android.system.OsConstants
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * What was written into a picked document is put on the disk ([putOnDisk]). If the disk doesn't take it, the write has
 * failed. A document that another app keeps can answer that it has nothing to put on this phone's disk: that is no failure.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class ADiskThatTakesNoFileOnPhoneTest {
    private fun written(sync: (FileDescriptor) -> Unit) {
        val file = File.createTempFile("andvari-on-disk", ".txt")
        try {
            FileOutputStream(file).use {
                it.write(byteArrayOf(1, 2, 3))
                putOnDisk(it, sync)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun aDiskThatDoesNotTakeItIsAWriteThatFailed() {
        for (error in listOf(OsConstants.EIO, OsConstants.ENOSPC, OsConstants.EDQUOT)) {
            assertEquals(error, assertFailsWith<ErrnoException> { written { throw ErrnoException("fsync", error) } }.errno)
        }
    }

    @Test
    fun aDocumentThatAnotherAppKeepsIsWritten() = written { throw ErrnoException("fsync", OsConstants.EINVAL) }

    @Test
    fun theDiskIsAskedOnceWhileTheDocumentIsOpen() {
        val open = ArrayList<Boolean>()
        written { open += it.valid() }
        assertEquals(listOf(true), open)
    }

    @Test
    fun theDiskIsNotAskedWhereThereIsNoFile() {
        var asked = false
        putOnDisk(ByteArrayOutputStream()) { asked = true }
        assertTrue(!asked)
    }
}
