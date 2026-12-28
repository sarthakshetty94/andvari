package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.content.StrictSaveQueueStore
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How many logins caught by autofill the phone holds, for each question that counts them: over the phone's one save
 * queue (the folder `ovh/save-queue` under the app's no-backup files), what the question's own check counts there, and
 * "cannot tell" (null), never none, where the queue cannot be listed, the context cannot give its folder, or the count
 * itself fails.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class PhoneHoldsCaughtLoginsTest {
    /** A context whose no-backup folder is [dir]; the process-wide queue is cleared before and after each case. */
    private class InFolder(private val dir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = dir
    }

    private val queueField = TrustSeam::class.java.getDeclaredField("queue").also { it.isAccessible = true }

    @Before
    fun clearTheQueueOfTheProcess() = queueField.set(TrustSeam, null)

    @After
    fun clearItAgain() = queueField.set(TrustSeam, null)

    private fun folder(): File = createTempDirectory("andvari-held-logins").toFile()

    private fun queueIn(base: File) = AndroidSaveQueue(File(base, "ovh/save-queue"))

    /** What the phone of [context] answers where the check counts every entry. */
    private fun counted(context: Context): Int? = phoneCaughtLogins(context) { (it as StrictSaveQueueStore).entriesOrThrow().size }

    @Test
    fun aPhoneHoldingACaughtLoginCountsIt() {
        val base = folder()
        assertTrue(queueIn(base).add("s-1", byteArrayOf(1)))
        assertEquals(1, counted(InFolder(base)))
    }

    @Test
    fun aPhoneHoldingNoneCountsNoneWhetherTheQueueIsAbsentOrEmpty() {
        val absent = folder()
        assertEquals(0, counted(InFolder(absent)))
        queueField.set(TrustSeam, null)
        val emptied = folder()
        val q = queueIn(emptied)
        assertTrue(q.add("s-1", byteArrayOf(1)))
        q.remove("s-1")
        assertEquals(emptyMap(), q.entries())
        assertEquals(0, counted(InFolder(emptied)))
    }

    @Test
    fun aQueueThatCannotBeListedIsCannotTell() {
        val base = folder()
        val dir = File(base, "ovh/save-queue").also { it.mkdirs() }
        File(dir, "entries").writeText("not a directory")
        assertNull(counted(InFolder(base)), "cannot tell, never none")
    }

    @Test
    fun aContextThatCannotGiveItsFolderIsCannotTell() {
        val broken = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = error("no application")
        }
        assertNull(counted(broken), "the queue was never opened: cannot tell, never none")
    }

    @Test
    fun aCountThatFailsOrCannotTellIsCannotTell() {
        assertNull(phoneCaughtLogins(InFolder(folder())) { error("the count failed") }, "cannot tell, never none")
        assertNull(phoneCaughtLogins(InFolder(folder())) { null }, "a check that cannot tell is not none")
    }
}
