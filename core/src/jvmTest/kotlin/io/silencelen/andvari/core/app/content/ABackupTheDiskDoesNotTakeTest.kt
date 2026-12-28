package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.client.BackupPlaces
import io.silencelen.andvari.core.client.BackupScratch
import io.silencelen.andvari.core.client.FileBackupScratch
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.ok
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.ReadableByteChannel
import java.nio.channels.WritableByteChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A backup is written into the folder that the person chose, and the disk there doesn't take it: every write succeeds, and
 * putting the file on the disk fails. That is a write that failed. The screen says so and asks for another folder. It doesn't
 * say that the backup didn't open again, since nothing was read yet.
 */
class ABackupTheDiskDoesNotTakeTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams = KdfParams(ops = 1, memBytes = 8 * 1024 * 1024)
    }

    /** [file]'s own channel, on a disk that [takes] what is written there, or doesn't. */
    private class Disk(private val file: FileChannel, private val takes: Boolean) : FileChannel() {
        override fun force(metaData: Boolean) = if (takes) file.force(metaData) else throw IOException("Input/output error")

        override fun read(dst: ByteBuffer): Int = file.read(dst)
        override fun read(dsts: Array<out ByteBuffer>, offset: Int, length: Int): Long = file.read(dsts, offset, length)
        override fun read(dst: ByteBuffer, position: Long): Int = file.read(dst, position)
        override fun write(src: ByteBuffer): Int = file.write(src)
        override fun write(srcs: Array<out ByteBuffer>, offset: Int, length: Int): Long = file.write(srcs, offset, length)
        override fun write(src: ByteBuffer, position: Long): Int = file.write(src, position)
        override fun position(): Long = file.position()
        override fun position(newPosition: Long): FileChannel = apply { file.position(newPosition) }
        override fun size(): Long = file.size()
        override fun truncate(size: Long): FileChannel = apply { file.truncate(size) }
        override fun transferTo(position: Long, count: Long, target: WritableByteChannel): Long = file.transferTo(position, count, target)
        override fun transferFrom(src: ReadableByteChannel, position: Long, count: Long): Long = file.transferFrom(src, position, count)
        override fun map(mode: MapMode, position: Long, size: Long): MappedByteBuffer = file.map(mode, position, size)
        override fun lock(position: Long, size: Long, shared: Boolean): FileLock = file.lock(position, size, shared)
        override fun tryLock(position: Long, size: Long, shared: Boolean): FileLock? = file.tryLock(position, size, shared)
        override fun implCloseChannel() = file.close()
    }

    private val dir: File = Files.createTempDirectory("andvari-on-disk").toFile()

    /** The app's own files in [dir], as it makes them. The backup itself, which stays there once it is checked, lies on the [Disk]. */
    private fun places(takes: Boolean) = object : BackupPlaces {
        override fun parts(): BackupScratch = FileBackupScratch.create(dir, "parts-")

        override fun container(): BackupScratch {
            val file = File(dir, "backup-1.tmp")
            val disk = Disk(FileChannel.open(file.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), takes)
            val make = FileBackupScratch::class.java.declaredConstructors.single { !it.isSynthetic }.apply { isAccessible = true }
            // Its file, its channel and, where the constructor asks for that, that it stays.
            val given: List<Any> = make.parameterTypes.map { type ->
                when (type) {
                    File::class.java -> file
                    Boolean::class.javaPrimitiveType -> true
                    else -> disk
                }
            }
            return make.newInstance(*given.toTypedArray()) as BackupScratch
        }
    }

    /** A vault with one item, its backup asked for: what is handed over, and what the screen says. */
    private fun backup(takes: Boolean): Pair<BackupScratch?, String?> = runBlocking {
        val r = ItemRig()
        r.serve(r.itemRow(r.id(), r.personal, r.personalKey, r.doc.copy(name = "Scans"), rev = 20))
        r.engine.sync().ok()
        val c = EngineVaultContent(r.engine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "bed: the export is open")
        val phrase = "correct horse battery staple"
        c.backupInto(phrase.toCharArray(), phrase.toCharArray(), places(takes)) to assertNotNull(c.state.exporting, "bed: the export is still open").error
    }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun itIsAWriteThatFailedAndAnotherFolderIsAskedFor() {
        val (made, said) = backup(takes = false)
        assertEquals(ExportCopy.WRITE_FAILED, said, "the screen says that the folder couldn't be written to")
        assertNull(made, "nothing is handed over")
        assertEquals(emptyList(), dir.list()?.toList(), "and no file of it stays")
    }

    /** The opposite: the disk takes it. */
    @Test
    fun onADiskThatTakesItTheBackupIsHandedOver() {
        val (made, said) = backup(takes = true)
        assertNull(said, "nothing went wrong")
        assertNotNull(made, "the backup is handed over").delete()
    }
}
