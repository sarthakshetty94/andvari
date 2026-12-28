package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.BackupPlaces
import io.silencelen.andvari.core.client.BackupScratch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The desktop's sign-out question, as it is drawn, after a lock came while a backup was being written, so that nobody was
 * told how the backup ended. The question says that the last backup wasn't saved, then its closing line, and that is all it
 * says more than before: on the lock screen, with nothing of the place the file was to go to; in Settings, where its one
 * "Sign out" signs out; and in the window over a copy that can't be opened.
 *
 * After a saved backup, each of them says word for word what it said before.
 *
 * The lock screen and Settings over the shared code's real engine and this computer's real stores; the window over a copy
 * that can't be opened over the stand-in, which has such a copy.
 */
internal class SignOutQuestionSaysTheLastBackupTest : RestoreTestKit() {
    private val signOutButton get() = ph(Placeholder.SIGN_OUT)
    private val cannotTell get() = UiText.of(CopyKey.SIGN_OUT_UNSENT_UNKNOWN).shown()
    private val unopenable get() = UiText.of(CopyKey.SIGN_OUT_COPY_UNOPENABLE).shown()

    /** Where a backup goes: a file in a new folder of its own. */
    private fun place(name: String): File = File(newDir(name), "vault.andvari")

    /** The open vault's content with the backup's page on show, and the question the export asks answered. */
    private fun backupPage(api: DesktopAppApi, m: TrustModel): VaultContent {
        val c = assertNotNull(m.content.value, "the bed: the vault is open")
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) }, "the bed: the backup's page opens")
        if (api.snapshot.ask != null) m.answerAsk(strong.toCharArray())
        assertNull(api.snapshot.ask, "the bed: the export's question is answered")
        assertNotNull(c.state.exporting, "the bed: the backup's page is on show")
        return c
    }

    /** The backup into [to], as the desktop writes it. */
    private fun write(m: TrustModel, c: VaultContent, to: File) {
        runBlocking { withTimeout(60_000) { backupTo(m, c, to, pass.toCharArray(), pass.toCharArray()) } }
    }

    /** A lock comes once the backup has its own file beside [to], in the middle of the writing. */
    private fun lockCutsABackupShort(api: DesktopAppApi, m: TrustModel, to: File) {
        val c = backupPage(api, m)
        val cut = object : VaultContent by c {
            override suspend fun backupInto(passphrase: CharArray, confirm: CharArray, places: BackupPlaces): BackupScratch? =
                c.backupInto(
                    passphrase, confirm,
                    object : BackupPlaces by places {
                        override fun container(): BackupScratch = places.container().also { api.lock() }
                    },
                )
        }
        write(m, cut, to)
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
        assertFalse(to.exists(), "the bed: no file was made")
    }

    /** A backup is written into [to], and its page says that it was saved. */
    private fun saveABackup(api: DesktopAppApi, m: TrustModel, to: File) {
        val c = backupPage(api, m)
        write(m, c, to)
        assertTrue(to.isFile, "the bed: the file is there")
        assertNotNull(c.state.exporting?.done, "the bed: the page says that it was saved")
    }

    /** [asked] says that the last backup wasn't saved, then the closing line, which is [claim], and beside them word for word what [before] said. */
    private fun saysThisMore(claim: String, before: List<String>, asked: List<String>) {
        assertEquals(listOf(NOT_SAVED, GOES), asked.dropWhile { it != NOT_SAVED }.take(2), "$claim: $asked")
        // Without an order: the buttons stand in one row.
        assertEquals(before.sorted(), (asked - NOT_SAVED - GOES).sorted(), "and all else is as it was")
    }

    /** The stand-in's computer: signed in, its vault open. */
    private inner class StandIn {
        val api: FakeDesktopAppApi = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, faultLog = keptFaultLog)

        init {
            m.onSnapshot(api.snapshot)
        }

        fun lock() {
            api.lock()
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
        }

        fun openAgain() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open again")
        }
    }

    /** What the sign-out's window says on [s]'s lock screen while its copy can't be opened. */
    private fun windowOverTheCopy(s: StandIn): List<String> {
        s.api.script.openingFails(true)
        s.m.onSnapshot(s.api.snapshot)
        assertTrue(assertNotNull(s.api.signOutCheck()).unopenableCopy, "the bed: the copy can't be opened")
        val said = drawn { SignOutQuestion(s.m, null, s.api.snapshot) {} }
        assertTrue(unopenable in said, "the bed: the window over that copy is drawn: $said")
        s.api.script.openingFails(false)
        return said
    }

    // ---- the last backup wasn't saved ----

    @Test
    fun onTheLockScreenTheQuestionSaysItAndNothingOfTheFilesPlace() {
        val w = atRest("backup-cut-locked")
        lock(w)
        val before = question(w)
        assertTrue(cannotTell in before, "the bed: locked, this computer can't count what waits: $before")
        unlock(w)
        val to = place("backup-cut-locked-place")
        lockCutsABackupShort(w.api, w.m, to)
        val asked = question(w)
        saysThisMore("the locked question says that the last backup wasn't saved", before, asked)
        assertTrue(asked.indexOf(cannotTell) < asked.indexOf(NOT_SAVED), "it stands after the line about changes: $asked")
        assertTrue(asked.none { to.name in it || assertNotNull(to.parentFile).name in it }, "and nothing says where the file was to go: $asked")
    }

    @Test
    fun inSettingsTheQuestionSaysItAndItsOneSignOutSignsOut() {
        val w = atRest("backup-cut-open")
        val before = question(w)
        assertEquals(
            setOf(ph(Placeholder.SIGN_OUT_CONFIRM), ph(Placeholder.STAY_SIGNED_IN), signOutButton), before.toSet(),
            "the bed: before the backup the question has its title and its two buttons, and no text",
        )
        lockCutsABackupShort(w.api, w.m, place("backup-cut-open-place"))
        unlock(w)
        assertEquals(0, assertNotNull(w.api.signOutCheck()).unsentChanges, "the bed: nothing waits to be sent")
        var closed = 0
        val d = Drawn { SignOutQuestion(w.m, null, w.api.snapshot) { closed++ } }
        try {
            saysThisMore("Settings' question says that the last backup wasn't saved", before, d.lines())
            assertTrue(d.press(signOutButton), "its \"Sign out\" takes the press")
            assertTrue(until { w.api.snapshot.phase == AppPhase.ENTRY }, "that one press signs out")
            assertTrue(until { closed == 1 }, "and closes the question")
            assertFalse(ph(Placeholder.SIGN_OUT_SECOND_CONFIRM) in d.lines(), "no second question follows")
        } finally {
            d.close()
        }
    }

    @Test
    fun theWindowOverACopyThatCannotBeOpenedSaysItToo() {
        val s = StandIn()
        s.lock()
        val before = windowOverTheCopy(s)
        s.openAgain()
        lockCutsABackupShort(s.api, s.m, place("backup-cut-unopenable-place"))
        val asked = windowOverTheCopy(s)
        saysThisMore("the window says that the last backup wasn't saved", before, asked)
        assertEquals(asked.indexOf(unopenable) + 1, asked.indexOf(NOT_SAVED), "it stands right after the window's own line: $asked")
    }

    // ---- a saved backup ----

    @Test
    fun afterASavedBackupTheQuestionIsAsItWasOpenAndLocked() {
        val w = atRest("backup-saved")
        val open = question(w)
        lock(w)
        val locked = question(w)
        unlock(w)
        saveABackup(w.api, w.m, place("backup-saved-place"))
        assertEquals(open, question(w), "in Settings, beside the page that says it was saved")
        lock(w)
        assertEquals(locked, question(w), "on the lock screen")
        unlock(w)
        assertEquals(open, question(w), "and in Settings once the vault is open again")
        assertFalse(assertNotNull(w.api.signOutCheck()).needsConfirmation, "a plain sign-out is all that is asked")
    }

    @Test
    fun afterASavedBackupTheWindowOverACopyThatCannotBeOpenedIsAsItWas() {
        val s = StandIn()
        s.lock()
        val before = windowOverTheCopy(s)
        s.openAgain()
        saveABackup(s.api, s.m, place("backup-saved-unopenable-place"))
        s.lock()
        assertEquals(before, windowOverTheCopy(s), "the window says only what it said before")
    }

    private companion object {
        const val NOT_SAVED = "The last backup wasn't saved."
        const val GOES = "If you can, look in the vault first to see more. If you continue, andvari can't tell you anymore."
    }
}
