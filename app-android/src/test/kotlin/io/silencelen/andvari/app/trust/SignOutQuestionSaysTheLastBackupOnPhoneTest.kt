package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.BackupPlaces
import io.silencelen.andvari.core.client.BackupScratch
import io.silencelen.andvari.core.client.BackupSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The phone's sign-out question after a lock came while a backup was being made, so that nobody was told how the backup
 * ended. The question says that the last backup wasn't saved: on the lock screen in both its steps, with the vault open
 * again, where its one yes signs out, and over a copy that can't be opened. After a saved backup it says nothing of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class SignOutQuestionSaysTheLastBackupOnPhoneTest {
    private val pages = ArrayList<AccountEndRig.Page>()

    private val signOut = UiText.ph(Placeholder.SIGN_OUT).shown()
    private val anyway = UiText.ph(Placeholder.SIGN_OUT_ALL_THE_SAME).shown()
    private val removes = UiText.ph(Placeholder.SIGN_OUT_BODY).shown()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() = pages.forEach { it.close() }

    /** A file of a backup, in memory. */
    private class Scratch : BackupScratch {
        private var all = ByteArray(0)

        override fun write(bytes: ByteArray) {
            all += bytes
        }

        override fun source(): BackupSource = BackupSource.of(all.copyOf())

        override fun delete() {}
    }

    /** Where the test's backup puts its files. [meanwhile] happens on the phone as the backup asks where to write. */
    private class Places(private val meanwhile: () -> Unit) : BackupPlaces {
        override fun parts(): BackupScratch = Scratch()

        override fun container(): BackupScratch {
            meanwhile()
            return Scratch()
        }
    }

    /** A real backup of the open vault from its page, with [meanwhile] happening in the middle of it; the file handed over, or null. */
    private fun backup(api: FakeAppApi, meanwhile: () -> Unit = {}): BackupScratch? = runBlocking {
        withTimeout(60_000) {
            val c = assertNotNull(api.fakeContent, "rig: the vault is open")
            assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "rig: the backup's page opens")
            c.backupInto(PHRASE.toCharArray(), PHRASE.toCharArray(), Places(meanwhile))
        }
    }

    /** The stand-in after a lock came while a backup was being made: the phone is on its lock screen. */
    private fun aLockCutABackupShort(): FakeAppApi {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        assertNull(backup(api) { api.lock() }, "rig: the backup handed nothing over")
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "rig: locked")
        return api
    }

    private fun openAgain(api: FakeAppApi) {
        val locked = assertNotNull(api.snapshot.locked, "rig: the lock screen")
        assertEquals(VaultUnlockResult.DONE, runBlocking { api.unlock(locked, FakeScenes.PASSWORD) }, "rig: the vault is open again")
    }

    private fun check(api: FakeAppApi): SignOutCheck = assertNotNull(api.signOutCheck(), "rig: a sign-out can be asked for")

    private fun said(line: CopyLine?): String = UiText.of(assertNotNull(line, "rig: the shared code has this line")).shown()

    /** The sign-out button of Settings and of the lock screen, pressed: its question is on show. */
    private fun asked(api: FakeAppApi): AccountEndRig.Page =
        AccountEndRig.Page(api) { m, s -> SignOutButton(m, s) }.also {
            pages += it
            it.press(signOut)
        }

    /** What the question says between its title and its last [buttons] buttons. */
    private fun question(p: AccountEndRig.Page, buttons: Int = 2): List<String> = p.questionLines().drop(1).dropLast(buttons)

    // ---- the last backup wasn't saved ----

    @Test
    fun onTheLockScreenBothQuestionsSayItAfterTheLineAboutChanges() {
        val api = aLockCutABackupShort()
        val p = asked(api)
        val cannotTell = said(check(api).line)
        assertEquals(listOf(removes, cannotTell, NOT_SAVED, GOES), question(p), "the locked question says that the last backup wasn't saved, after the line about changes")
        p.answer(signOut)
        assertEquals(listOf(cannotTell, NOT_SAVED, GOES), question(p), "the second question says it again")
        p.answer(anyway)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "its yes signs out")
    }

    @Test
    fun withTheVaultOpenAgainTheQuestionSaysItAndItsOneYesSignsOut() {
        val api = aLockCutABackupShort()
        openAgain(api)
        val p = asked(api)
        assertEquals(listOf(removes, NOT_SAVED, GOES), question(p), "the question says that the last backup wasn't saved")
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "one yes signs out, with no second question")
    }

    @Test
    fun overACopyThatCannotBeOpenedTheQuestionSaysItAfterItsOwnLine() {
        val api = aLockCutABackupShort()
        api.script.openingFails(true)
        val p = asked(api)
        val check = check(api)
        val answers = listOf(said(check.tryAgainLabel), said(check.deleteCopyLabel))
        assertEquals(
            listOf(said(check.unopenableLine), NOT_SAVED, GOES) + answers, question(p, buttons = 1),
            "the question over that copy says that the last backup wasn't saved, after its own line",
        )
        p.answer(answers.last())
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the second answer signs out")
    }

    // ---- a saved backup ----

    @Test
    fun afterASavedBackupTheQuestionSaysNothingOfIt() {
        val api = AccountEndRig.api(FakeScene.VAULTS)
        val c = assertNotNull(api.fakeContent, "rig: the vault is open")
        val made = assertNotNull(backup(api), "rig: the backup is made and handed over")
        c.exportSaved("vault.andvari", "")
        made.delete()
        assertNotNull(c.state.exporting?.done, "rig: the page says that it was saved")
        api.lock()
        assertEquals(listOf(removes, said(check(api).line)), question(asked(api)), "on the lock screen, only the line about changes")
        openAgain(api)
        val p = asked(api)
        assertEquals(listOf(removes), question(p), "with the vault open, nothing")
        p.answer(signOut)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "one yes signs out")
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"
        const val NOT_SAVED = "The last backup wasn't saved."
        const val GOES = "If you can, look in the vault first to see more. If you continue, andvari can't tell you anymore."
    }
}
