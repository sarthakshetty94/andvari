package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.desktop.trust.SparesRig.copyAtRest
import io.silencelen.andvari.desktop.trust.SparesRig.copyName
import io.silencelen.andvari.desktop.trust.SparesRig.signUp
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The questions before a sign-out and before "Forget this server" count the vaults kept under Recently removed. With
 * "Keep me signed in" off the open vault is in memory only, and a copy of the account may still lie in this computer's
 * folder, with kept vaults of its own that the open vault does not show: only then can this computer not tell. The folder
 * says whether one may be there, by its files' names. Over the shared code's real engine and this computer's real files.
 */
class KeptVaultsCountedWithTheSwitchOffTest {
    private fun SparesRun.signOut(): SignOutCheck = assertNotNull(api.signOutCheck(), "the sign-out's check")

    private fun SparesRun.forget(): ForgetServerCheck =
        assertNotNull(api.instance.forgetServerCheck(assertNotNull(api.snapshot.instance, "bed: the server is on show")), "the forgetting's check")

    /** Signed up with the switch off: the vault is open in memory and no copy lies in the folder. */
    private suspend fun switchOff(name: String): SparesRun {
        val r = SparesRig.fresh(name)
        r.signUp()
        assertFalse(r.m.keepSignIn.value, "bed: the switch is off")
        assertFalse(r.home.vaultFileOnDisk(), "bed: no copy is in the folder")
        return r
    }

    private fun SparesRun.countsNone(whenAsked: String) {
        assertEquals(0, signOut().heldCopies, "$whenAsked: the sign-out counts them, none is kept")
        assertNull(signOut().heldLine, "$whenAsked: and says nothing of them")
        assertEquals(0, forget().heldCopies, "$whenAsked: so does Forget this server")
        assertNull(forget().heldLine, "$whenAsked: and it says nothing of them")
    }

    @Test
    fun withNoCopyInTheFolderBothQuestionsCountThemAndAskForNoSecondYes() = runBlocking<Unit> {
        val r = switchOff("kept-none")
        r.countsNone("nothing in the folder")
        assertFalse(r.signOut().needsConfirmation, "nothing would be lost: the sign-out asks once")
        assertFalse(r.forget().needsConfirmation, "and so does the forgetting")
    }

    @Test
    fun aFileOfACopyInTheFolderMakesBothQuestionsSayTheyCannotTell() = runBlocking<Unit> {
        // The copy was at rest while the switch was on, under the name its files would have now; it went with the switch.
        val r = SparesRig.fresh("kept-beside")
        r.copyAtRest()
        val copy = r.copyName()
        r.m.setKeepSignIn(false)?.join()
        r.m.onSnapshot(r.api.snapshot)
        assertFalse(r.m.keepSignIn.value, "bed: the switch is off")
        assertFalse(r.home.vaultFileOnDisk(), "bed: no copy is in the folder")
        r.countsNone("the switch just turned off")
        assertTrue(r.home.cacheDir.isDirectory || r.home.cacheDir.mkdirs(), "bed: the copies' folder")
        for (beside in listOf("-wal", "-journal")) {
            val left = File(r.home.cacheDir, copy + beside)
            left.writeBytes(byteArrayOf(1))
            assertNull(r.signOut().heldCopies, "$beside: the sign-out cannot tell")
            assertEquals("SIGN_OUT_HELD_UNKNOWN", r.signOut().heldLine?.key?.name, "$beside: and says so")
            assertNull(r.forget().heldCopies, "$beside: nor can Forget this server")
            assertEquals("FORGET_HELD_UNKNOWN", r.forget().heldLine?.key?.name, "$beside: and it says so")
            assertTrue(left.delete(), "bed: the file goes again")
            r.countsNone("once $beside is gone")
        }
    }

    @Test
    fun theFolderTellsByNamesAloneWhateverTheSwitchSays() {
        val root = Files.createTempDirectory("andvari-copy-told").toFile()
        val dir = File(root, "vault-cache")
        for (keep in Keep.entries) {
            val files = OptInCacheFiles(dir, root) { keep }
            assertEquals(false, files.copyMayBeAtRest(COPY), "$keep: no folder yet")
            assertFalse(dir.exists(), "$keep: and the question makes none")
            assertTrue(dir.mkdir())
            assertEquals(false, files.copyMayBeAtRest(COPY), "$keep: an empty folder")
            val index = File(dir, "$COPY-shm")
            index.writeBytes(byteArrayOf(1))
            assertEquals(false, files.copyMayBeAtRest(COPY), "$keep: the shared-memory index alone holds nothing")
            assertTrue(index.delete())
            for (part in listOf("", "-wal", "-journal")) {
                val f = File(dir, COPY + part)
                f.writeBytes(byteArrayOf(1))
                assertEquals(true, files.copyMayBeAtRest(COPY), "$keep: the file named $COPY$part")
                assertEquals(listOf<Byte>(1), f.readBytes().toList(), "$keep: which stays as it was")
                assertTrue(f.delete())
            }
            // A link whose target is gone is a file at that name too, which this computer cannot read.
            val link = File(dir, COPY).toPath()
            Files.createSymbolicLink(link, File(root, "gone").toPath())
            assertEquals(true, files.copyMayBeAtRest(COPY), "$keep: a link at the copy's name")
            Files.delete(link)
            assertTrue(dir.delete(), "$keep: nothing was left in the folder")
        }
    }

    @Test
    fun aNameThisComputerCannotLookUpIsCannotTell() {
        val root = Files.createTempDirectory("andvari-copy-told").toFile()
        val dir = File(root, "vault-cache")
        assertTrue(dir.mkdir(), "bed: the folder is there, so the system comes to the name")
        val files = OptInCacheFiles(dir, root) { Keep.OFF }
        // Longer than a file's name can be, so the system refuses to look it up: that is no "not there".
        assertNull(files.copyMayBeAtRest("vault-" + "a".repeat(400) + ".db"), "cannot tell")
    }

    private companion object {
        const val COPY = "vault-abc.db"
    }
}
