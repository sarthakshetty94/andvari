package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.EditorLockRig.bounded
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.MadeBackup
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What the sign-out's question says that this device still has to tell of the account, over the real app interface: how the
 * last backup ended where nobody was told, and that only an earlier run's memory held changes or deletions. With the vault
 * open and while it is locked it says the same, by kind: no number and no name. Asked for again after any change of them, the
 * check is a new one, and a yes to the one before doesn't count; with no change it stays the same one. They go with the
 * account: with a sign-out whose question said them, and with "Forget this server".
 */
class SignOutSaysWhatStandsTest {
    private val crypto = createCryptoProvider()

    /** The sentences the question says of it, in their order. */
    private fun SignOutCheck.said(): List<CopyKey> = notedLines.map { it.key }

    private fun Env.question(): SignOutCheck = assertNotNull(app.signOutCheck(), "a sign-out can be asked for")

    private fun Env.content(): VaultContent = assertNotNull(app.content, "the vault is open")

    /** A backup is made and handed over, and its page waits to hear whether it was saved: the content it was made from, and its file. */
    private suspend fun Env.backupHandedOver(): Pair<VaultContent, ExportFile> {
        val c = content()
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "the backup's page opens")
        app.answerTheAskForSetup(RestoredStopRig.STRONG)
        return c to assertNotNull(c.backupFile(PHRASE, PHRASE), "the backup is made")
    }

    private val ExportFile.named: MadeBackup get() = assertNotNull(backup, "the file names its backup")

    /** This run of the app ends while its memory alone holds [changes] and [deletions]; the next run, at its lock screen. */
    private fun Env.endsHolding(changes: Int, deletions: Int): Env {
        val (origin, userId) = account()
        app.stores.onlyInMemory(origin, userId, changes, deletions)
        val next = RestoredStopRig.env(crypto, from = this)
        assertEquals(AppPhase.LOCKED, next.app.snapshot.phase, "the next run starts at the lock screen")
        return next
    }

    /** The person closes every line of the open vault's list. */
    private fun Env.closesEveryLine() {
        for (line in content().state.vaultNotices) content().dismissVaultNotice(line.id)
    }

    /** The account's note as this device keeps it; null: none. */
    private fun Env.noteAtRest(origin: String, userId: String): ByteArray? =
        records.records[ItemCacheNames.keptPrefix(crypto, origin, userId) + ContentStores.UNSAVED]?.read()

    // ---- what is said ----

    @Test
    fun howTheLastBackupEndedIsSaidInTheSameLinesOpenAndLocked() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        assertEquals(emptyList(), e.question().said(), "nothing stands, so nothing is said")
        assertFalse(e.question().needsConfirmation, "and nothing is asked")

        val (made, file) = e.backupHandedOver()
        val cannotTell = listOf(CopyKey.BACKUP_CUT_SHORT_UNKNOWN_IN_QUESTION, CopyKey.UNTOLD_GOES)
        assertEquals(cannotTell, e.question().said(), "its answer is still out, so the question says that nobody can tell")
        assertTrue(e.question().needsConfirmation, "the sign-out asks first")
        e.app.lock()
        assertEquals(cannotTell, e.question().said(), "locked: nobody can tell whether it was saved")
        e.unlock()
        assertEquals(cannotTell, e.question().said(), "open again: the same")
        assertTrue(e.question().needsConfirmation, "the sign-out asks first")

        made.backupNotSaved(file.named, written = false)
        val notSaved = listOf(CopyKey.BACKUP_CUT_SHORT_IN_QUESTION, CopyKey.UNTOLD_GOES)
        assertEquals(notSaved, e.question().said(), "the answer came: it wasn't saved")
        e.app.lock()
        assertEquals(notSaved, e.question().said(), "and so it's said locked")
    }

    @Test
    fun whatAnEarlierRunsMemoryHeldIsOneLineOpenAndLocked() = bounded {
        var e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val said = listOf(CopyKey.WAITED_IN_MEMORY_IN_QUESTION, CopyKey.UNTOLD_GOES)
        for ((changes, deletions) in listOf(1 to 0, 0 to 4, 2 to 1)) {
            e = e.endsHolding(changes, deletions)
            val which = "$changes changes, $deletions deletions"
            assertEquals(said, e.question().said(), "$which, locked: one line for both")
            e.unlock()
            assertEquals(said, e.question().said(), "$which, open: the same")
            assertTrue(e.question().needsConfirmation, "$which: the sign-out asks first")
            e.closesEveryLine()
            assertEquals(emptyList(), e.question().said(), "$which: closed in the vault's list, so not said here")
            assertFalse(e.question().needsConfirmation, "$which: and nothing is asked")
        }
    }

    /** What this run's memory holds itself is a change that waits: the question's own count says it, and nobody is told that andvari closed. */
    @Test
    fun whatThisRunsMemoryHoldsIsNotSaidAsAnEarlierRuns() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, userId) = e.account()
        e.app.stores.onlyInMemory(origin, userId, 2, 1)
        assertEquals(emptyList(), e.question().said(), "this run still holds them")
    }

    /** All that a sign-out can take from the note stands at once: the backup is said first, the earlier run's memory last. */
    @Test
    fun withEverythingStandingEachIsSaidOnceInOneOrder() = bounded {
        val before = RestoredStopRig.env(crypto)
        before.copyAtRest()
        before.backupHandedOver()
        val (origin, _) = before.account()
        val e = before.endsHolding(changes = 2, deletions = 5)
        e.unlock()
        val note = e.app.stores.keeping(assertNotNull(e.app.keeper.established, "signed in").account, origin, offlineCacheAllowed = true).unsaved
        note.editor(LockCutKind.EDIT, "Bank")
        note.editor(LockCutKind.OFFER_SAVED, "Bank")
        note.markUnshown(1)
        assertEquals(
            listOf(
                CopyKey.BACKUP_CUT_SHORT_UNKNOWN_IN_QUESTION, CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_NEW_PASSWORD, CopyKey.UNTOLD_MESSAGES,
                CopyKey.WAITED_IN_MEMORY_IN_QUESTION, CopyKey.UNTOLD_GOES,
            ),
            e.question().said(), "the backup, the editors' lines, the messages, what the memory held, then the closing line",
        )
    }

    /** Anyone may be reading a locked device's question. */
    @Test
    fun noLineHoldsANumberAPlaceOrANameNorSaysYour() = bounded {
        val before = RestoredStopRig.env(crypto)
        before.copyAtRest()
        val (origin, _) = before.account()
        val (_, firstFile) = before.backupHandedOver()
        val e = before.endsHolding(changes = 21, deletions = 43)
        val lines = ArrayList<CopyLine>()
        lines += e.question().notedLines
        e.unlock()
        val (made, secondFile) = e.backupHandedOver()
        e.app.lock()
        made.backupNotSaved(secondFile.named, written = false)
        lines += e.question().notedLines
        assertEquals(
            setOf(CopyKey.BACKUP_CUT_SHORT_UNKNOWN_IN_QUESTION, CopyKey.BACKUP_CUT_SHORT_IN_QUESTION, CopyKey.WAITED_IN_MEMORY_IN_QUESTION, CopyKey.UNTOLD_GOES),
            lines.map { it.key }.toSet(), "every line a locked device's question can say of the two",
        )
        val names = listOf(firstFile.fileName, secondFile.fileName, origin, origin.substringAfter("://"), RestoredStopRig.EMAIL, "Bank", "/", "\\")
        for (line in lines) {
            val said = line.english
            assertEquals(emptyList(), line.values, "no value goes into it: $said")
            assertTrue(said.none { it.isDigit() }, "no number: $said")
            assertFalse(Regex("\\byours?\\b", RegexOption.IGNORE_CASE).containsMatchIn(said), "nor that it's the reader's: $said")
            assertEquals(emptyList(), names.filter { it in said }, "nor a place or a name: $said")
        }
    }

    // ---- the same check, or a new one ----

    @Test
    fun theCheckStaysTheSameUntilSomethingChangesAndEveryChangeMakesANewOne() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val nothing = e.question()
        val (made, file) = e.backupHandedOver()
        val out = e.question()
        assertNotSame(nothing, out, "a backup is out, and nobody knows yet whether it was saved")
        assertSame(out, e.question(), "with its answer still out, nothing changed")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(nothing), "a yes from before the backup doesn't count")

        e.app.lock()
        val locked = e.question()
        assertNotSame(out, locked, "the vault was locked")
        assertSame(locked, e.question(), "locked, nothing changed")

        made.backupNotSaved(file.named, written = false)
        val answered = e.question()
        assertNotSame(locked, answered, "the answer came late, and the line says something else now")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(locked), "a yes to the line from before doesn't count")
        assertSame(answered, e.question(), "nor does it change what stands")

        e.unlock()
        val open = e.question()
        assertNotSame(answered, open, "the vault is open")
        assertEquals(ActionResult.Ok, e.content().syncQuietly(), "a sync with nothing to send")
        assertSame(open, e.question(), "open, nothing changed")

        e.app.lock()
        assertNotSame(open, e.question(), "locked again")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(open), "a yes given with the vault open doesn't count once it is locked")

        e.unlock()
        val stands = e.question()
        assertEquals(listOf(CopyKey.BACKUP_CUT_SHORT_IN_QUESTION, CopyKey.UNTOLD_GOES), stands.said(), "the line still stands")
        e.closesEveryLine()
        val closed = e.question()
        assertNotSame(stands, closed, "the person closed the line")
        assertEquals(emptyList(), closed.said(), "so the question doesn't say it")
        assertFalse(closed.needsConfirmation, "and a plain sign-out is all that is asked")
        assertSame(closed, e.question(), "closed, nothing changed")
    }

    @Test
    fun anAnswerThatItWasSavedTakesTheLineFromTheQuestionHoweverLate() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (made, file) = e.backupHandedOver()
        e.app.lock()
        val locked = e.question()
        assertEquals(listOf(CopyKey.BACKUP_CUT_SHORT_UNKNOWN_IN_QUESTION, CopyKey.UNTOLD_GOES), locked.said(), "no answer yet")
        made.backupSaved(file.named, file.fileName, "the folder")
        assertNotSame(locked, e.question(), "the answer came: a new check")
        assertEquals(emptyList(), e.question().said(), "it was saved, so nothing is said")
        e.unlock()
        assertEquals(emptyList(), e.question().said(), "nor with the vault open")
        assertFalse(e.question().needsConfirmation, "and nothing is asked")
    }

    // ---- they go with the account ----

    @Test
    fun aSignOutWhoseQuestionSaidThemTakesThem() = bounded {
        val before = RestoredStopRig.env(crypto)
        before.copyAtRest()
        val (origin, userId) = before.account()
        before.backupHandedOver()
        val e = before.endsHolding(changes = 2, deletions = 1)
        e.unlock()
        assertEquals(EVERYTHING, e.question().said(), "both stand")
        assertNotNull(e.noteAtRest(origin, userId), "the device keeps the account's note")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(e.question()), "the sign-out whose question said them")
        assertNull(e.app.keeper.session, "signed out")
        assertNull(e.noteAtRest(origin, userId), "the note is gone from the device")
    }

    @Test
    fun forgettingTheServerTakesThemOpenAndLocked() = bounded {
        for (locked in listOf(false, true)) {
            val before = RestoredStopRig.env(crypto)
            before.copyAtRest()
            val (origin, userId) = before.account()
            before.backupHandedOver()
            val e = before.endsHolding(changes = 2, deletions = 1)
            e.unlock()
            assertEquals(EVERYTHING, e.question().said(), "locked=$locked: both stand")
            if (locked) e.app.lock()
            assertNotNull(e.noteAtRest(origin, userId), "locked=$locked: the device keeps the account's note")
            val server = assertNotNull(e.app.snapshot.instance, "locked=$locked: the server's card")
            val asked = assertNotNull(e.app.instance.forgetServerCheck(server), "locked=$locked: the server can be forgotten")
            val answer = if (asked.needsConfirmation) e.app.instance.forgetServerConfirmed(asked) else e.app.instance.forgetServer(server)
            assertEquals(PlainResult.DONE, answer, "locked=$locked: forgotten")
            assertNull(e.app.keeper.session, "locked=$locked: the account is gone from the device")
            assertNull(e.noteAtRest(origin, userId), "locked=$locked: and its note with it")
        }
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"
        val EVERYTHING = listOf(CopyKey.BACKUP_CUT_SHORT_UNKNOWN_IN_QUESTION, CopyKey.WAITED_IN_MEMORY_IN_QUESTION, CopyKey.UNTOLD_GOES)
    }
}
