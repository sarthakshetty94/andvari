package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.EditorLockRig.bounded
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.BackupPlaces
import io.silencelen.andvari.core.client.BackupScratch
import io.silencelen.andvari.core.client.BackupSource
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A backup that ends with nobody told, over the real app interface: a lock, the server's end of the session or the app's
 * own end comes while it is being made. The vault's list says that it wasn't saved, and the sign-out's question says it too
 * and asks, with the vault open or locked, because the line goes with the account. The question also says that a backup is
 * still being made, and that nobody knows yet whether one that was handed over is saved. A yes counts only for what its
 * question said. Once the question said it and the account signed out, it isn't said again.
 *
 * Nothing is said of a saved backup, and another account on the same device hears nothing.
 */
class BackupNotSavedAtTheSignOutTest {
    private val crypto = createCryptoProvider()

    /** A file of a backup, in memory. */
    private class Scratch : BackupScratch {
        private val runs = ArrayList<ByteArray>()

        override fun write(bytes: ByteArray) {
            runs.add(bytes.copyOf())
        }

        override fun source(): BackupSource {
            val whole = ByteArray(runs.sumOf { it.size })
            var at = 0
            for (run in runs) {
                run.copyInto(whole, at)
                at += run.size
            }
            return BackupSource.of(whole)
        }

        override fun delete() {
            runs.clear()
        }
    }

    /** Where the test's backup puts its files. [first] happens as it asks for the first of them, [meanwhile] once the vault's files are in it. */
    private class Places(private val first: () -> Unit, private val meanwhile: () -> Unit) : BackupPlaces {
        override fun parts(): BackupScratch {
            first()
            return Scratch()
        }

        override fun container(): BackupScratch {
            meanwhile()
            return Scratch()
        }
    }

    /** A real backup with the vault's files, from its page of [app]'s open vault, with [first] and [meanwhile] happening in it; the file handed over, or null. */
    private suspend fun backup(app: EngineAppApi, first: () -> Unit = {}, meanwhile: () -> Unit = {}): BackupScratch? {
        val c = assertNotNull(app.content, "the bed: the vault is open")
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "the bed: the backup's page opens")
        app.answerTheAskForSetup(RestoredStopRig.STRONG)
        assertNotNull(c.state.exporting, "the bed: the backup's page is on show")
        c.setExportAttachments(true)
        return c.backupInto(PHRASE.toCharArray(), PHRASE.toCharArray(), Places(first, meanwhile))
    }

    /** A lock comes while the backup is being written. */
    private suspend fun Env.lockCutsABackupShort() {
        assertNull(backup(app) { app.lock() }, "the bed: the backup handed nothing over")
        assertEquals(AppPhase.LOCKED, app.snapshot.phase, "the bed: locked")
    }

    /** From the lock screen to the open vault, synced. */
    private suspend fun Env.openAgain() {
        unlock()
        assertEquals(ActionResult.Ok, assertNotNull(app.content, "the bed: the vault is open").syncQuietly(), "the bed: synced")
        assertEquals(0, question().unsentChanges, "the bed: nothing waits to be sent")
    }

    /** What a sign-out would ask about now. */
    private fun Env.question(): SignOutCheck = assertNotNull(app.signOutCheck(), "the bed: a sign-out can be asked for")

    /** What that question says of the account's note. */
    private fun Env.said(): List<String> = question().notedLines.map { it.english }

    /** What the vault's list says until the person closes it. */
    private fun list(app: EngineAppApi): List<String> = assertNotNull(app.content, "the bed: the vault is open").state.vaultNotices.map { it.text }

    private fun aboutABackup(lines: List<String>): List<String> = lines.filter { "backup" in it }

    // ---- the question says it, and asks ----

    @Test
    fun afterALockCutTheBackupShortTheQuestionSaysItLockedAndOpen() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        assertFalse(e.question().needsConfirmation, "the bed: before the backup nothing is asked")
        e.lockCutsABackupShort()
        assertEquals(listOf(NOT_SAVED, GOES), e.said(), "on the lock screen: the last backup wasn't saved, and the sign-out ends the telling")
        e.openAgain()
        assertEquals(listOf(NOT_SAVED, GOES), e.said(), "with the vault open: the same")
        assertTrue(e.question().needsConfirmation, "so the sign-out asks first")
    }

    @Test
    fun afterALockCutTheBackupShortAPlainSignOutIsNotMade() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.lockCutsABackupShort()
        e.openAgain()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut(), "a sign-out nobody was asked about isn't made")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "the vault stays open")
        assertNotNull(e.app.keeper.session, "the account is still there")
        assertNotNull(e.files.caches[e.cacheName()], "and so is its copy")
    }

    @Test
    fun aYesFromBeforeTheBackupWasCutShortDoesNotCount() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val before = e.question()
        assertFalse(before.needsConfirmation, "the bed: that check asked nothing")
        e.lockCutsABackupShort()
        e.openAgain()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(before), "a yes to a check that didn't say it doesn't count")
        assertNotNull(e.app.keeper.session, "the account is still there")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(e.question()), "a yes to the check that says it signs out")
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase, "the first screen")
        assertNull(e.app.keeper.session, "signed out")
    }

    /** The file was handed over, and no answer came yet whether it was saved: the question says that, and asks. */
    @Test
    fun whileABackupWaitsForItsAnswerTheQuestionSaysThatNobodyCanTell() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        assertNotNull(backup(e.app), "the bed: the backup is made and handed over")
        assertEquals(listOf(CANNOT_TELL, GOES), e.said(), "nobody can tell whether it was saved")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut(), "a sign-out nobody was asked about isn't made")
        assertNotNull(e.app.keeper.session, "the account is still there")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(e.question()), "a yes to the check that says it signs out")
        assertNull(e.app.keeper.session, "signed out")
    }

    /** The question is read in the middle of the making, and nothing else is done there: every claim comes after the backup's end. */
    @Test
    fun whileABackupIsBeingMadeTheQuestionSaysSoAndTheYesToThatEndsWithTheMaking() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        var then: SignOutCheck? = null
        assertNotNull(backup(e.app) { then = e.app.signOutCheck() }, "the bed: the backup is made and handed over")
        val asked = assertNotNull(then, "the bed: a sign-out could be asked for while it was made")
        assertEquals(listOf(STILL_MAKING), asked.notedLines.map { it.english }, "a backup is still being made: one line that says what to do, and nothing after it")
        assertTrue(asked.needsConfirmation, "so the sign-out asks first")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(asked), "once it is handed over, a yes from before doesn't count")
        assertEquals(listOf(CANNOT_TELL, GOES), e.said(), "the question says what holds now")
        assertNotNull(e.app.keeper.session, "and the account is still there")
    }

    /** An earlier backup's line stands while the next one is made: the question says the earlier one's end first. */
    @Test
    fun anEarlierBackupsLineStandsBeforeTheOneThatIsBeingMade() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.lockCutsABackupShort()
        e.openAgain()
        var then: List<String>? = null
        assertNotNull(backup(e.app) { then = e.said() }, "the bed: the later backup is made and handed over")
        assertEquals(listOf(NOT_SAVED, STILL_MAKING, GOES), then, "the last one wasn't saved, and the next one isn't ready")
    }

    @Test
    fun aYesStandsWhereTheBackupItAskedAboutWasSavedMeanwhile() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val c = assertNotNull(e.app.content, "the bed: the vault is open")
        val made = assertNotNull(backup(e.app), "the bed: the backup is made and handed over")
        val asked = e.question()
        c.exportSaved("vault.andvari", "")
        made.delete()
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(asked), "there is less to tell than the question said, so its yes signs out")
        assertNull(e.app.keeper.session, "signed out")
    }

    // ---- the vault's list says it ----

    @Test
    fun theListSaysItUntilTheSignOutThatSaidItAndNotAfterwards() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.lockCutsABackupShort()
        e.openAgain()
        assertTrue(IN_THE_LIST in list(e.app), "the vault's list says that the last backup wasn't saved: ${list(e.app)}")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(e.question()), "the sign-out whose question said it")
        assertEquals(SignInAnswer.DONE, e.signInAgain(), "signed in to the same account")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "its vault is open")
        assertEquals(emptyList(), aboutABackup(list(e.app)), "it was said before the sign-out, so it isn't said again")
        assertEquals(emptyList(), e.said(), "and the next sign-out doesn't ask about it")
    }

    /** What the next start of the app says, where it starts over what the device holds now: the vault's list, then the sign-out's question. */
    private fun Env.nextStart(): Pair<List<String>, List<String>> = runBlocking {
        withTimeout(60_000) {
            val next = RestoredStopRig.env(crypto, from = this@nextStart)
            assertEquals(AppPhase.LOCKED, next.app.snapshot.phase, "the bed: the next start shows the lock screen")
            next.openAgain()
            list(next.app) to next.said()
        }
    }

    /**
     * The app ends in the middle of a backup of a vault with a file: as the backup asks for the first place to write to, when
     * nothing of it is made yet, and once the vault's file is in it.
     */
    @Test
    fun theAppEndsDuringTheBackupAndTheNextStartSaysIt() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.server.fileMaxBytes = 1_000_000
        e.server.filesAnswer = true
        e.copyAtRest()
        val c = assertNotNull(e.app.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("deed.txt", "the deed".encodeToByteArray()), "the bed: a file is added")
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("House"), null), "the bed: the login is saved with its file")
        val starts = LinkedHashMap<String, Pair<List<String>, List<String>>>()
        val made = backup(e.app, first = { starts["as it begins"] = e.nextStart() }) { starts["with the vault's file in it"] = e.nextStart() }
        assertNotNull(made, "the bed: this run of the app makes the backup to its end").delete()
        assertEquals(2, starts.size, "the bed: the app was started again at both moments")
        for ((moment, said) in starts) {
            assertTrue(IN_THE_LIST in said.first, "the app ends $moment: the next start says that the last backup wasn't saved: ${said.first}")
            assertEquals(listOf(NOT_SAVED, GOES), said.second, "the app ends $moment: and its sign-out's question says it")
        }
    }

    @Test
    fun theServerEndsTheSessionDuringTheBackupAndTheSameAccountHearsItAfterSigningInAgain() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val copy = e.cacheName()
        assertNull(backup(e.app) { e.app.keeper.endedByServer(e.server.origin) }, "the bed: the backup handed nothing over")
        val locked = assertNotNull(e.app.snapshot.locked, "the bed: the lock screen")
        assertTrue(locked.signedOutByServer, "the bed: the server ended the session")
        assertNotNull(e.files.caches[copy], "the bed: the copy stays")
        e.app.signInAgain(locked)
        assertEquals(SignInAnswer.DONE, e.signInAgain(), "the bed: signed in to the same account")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "the bed: its vault is open")
        assertTrue(IN_THE_LIST in list(e.app), "the vault's list says that the last backup wasn't saved: ${list(e.app)}")
    }

    // ---- where nothing is said ----

    @Test
    fun aSavedBackupIsNeitherSaidNorAskedAbout() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val c = assertNotNull(e.app.content, "the bed: the vault is open")
        val made = assertNotNull(backup(e.app), "the bed: the backup is made and handed over")
        c.exportSaved("vault.andvari", "")
        made.delete()
        assertNotNull(c.state.exporting?.done, "the bed: the page says that it was saved")
        assertEquals(emptyList(), e.said(), "a saved backup is nothing to say")
        assertFalse(e.question().needsConfirmation, "nor to ask about")

        e.app.lock()
        e.openAgain()
        assertEquals(emptyList(), aboutABackup(list(e.app)), "nothing is said after a lock")
        assertFalse(e.question().needsConfirmation, "nor asked at the sign-out")

        val next = RestoredStopRig.env(crypto, from = e)
        next.openAgain()
        assertEquals(emptyList(), aboutABackup(list(next.app)), "nothing is said at the next start")
        assertEquals(PlainResult.DONE, next.app.signOut(), "a plain sign-out is made")
    }

    @Test
    fun anotherAccountOnTheSameDeviceHearsNothingOfIt() = bounded {
        val server = EditorLockRig.Server()
        EditorLockRig.signUp(EditorLockRig.process(server, EditorLockRig.Device()).app, EditorLockRig.BOB)
        val w = EditorLockRig.alicesPhone(server)
        assertNull(backup(w.app) { w.app.lock() }, "the bed: the backup handed nothing over")
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "the bed: locked")
        val first = w.userId
        EditorLockRig.signOut(w)
        // That sign-out took the first account's note. Here it lies there all the same, and the app starts anew over it.
        val name = ItemCacheNames.keptPrefix(EditorLockRig.crypto, server.instance.origin, first) + ContentStores.UNSAVED
        val said = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[],\"backup\":1}".encodeToByteArray()
        assertTrue(w.device.disk.record(name).write(said), "the bed: the first account's note says it")
        val next = EditorLockRig.process(server, w.device)
        EditorLockRig.signIn(next, EditorLockRig.BOB)
        assertEquals(emptyList(), aboutABackup(list(next.app)), "the other account's list says nothing of it")
        assertFalse(assertNotNull(next.app.signOutCheck()).needsConfirmation, "nor does its sign-out ask about it")
        next.app.lock()
        EditorLockRig.unlock(next)
        assertEquals(emptyList(), aboutABackup(list(next.app)), "nor is it said at its next unlock")
        assertTrue(said.contentEquals(EditorLockRig.record(next, first)), "the bed: the first account's note still lies there")
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"
        const val IN_THE_LIST = "Your last backup wasn't saved. Make it again."
        const val NOT_SAVED = "The last backup wasn't saved."
        const val CANNOT_TELL = "andvari can't tell whether the last backup was saved, so don't count on it."
        const val STILL_MAKING = "andvari is still making a backup. If you continue, it won't be saved. If you need it, go back and wait until it's saved."
        const val GOES = "If you can, look in the vault first to see more. If you continue, andvari can't tell you anymore."
    }
}
