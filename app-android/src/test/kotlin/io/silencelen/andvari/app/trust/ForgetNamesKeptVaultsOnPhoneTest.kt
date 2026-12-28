package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forget this server" also deletes the vaults this phone keeps under Recently removed, which the account no longer has at
 * the server: the question names them, right after the changes not sent, also where nothing else goes, and only the
 * person's confirmation of that check forgets.
 */
class ForgetNamesKeptVaultsOnPhoneTest {
    private fun unlocked(): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return api to m
    }

    private fun FakeAppApi.offlineSave(name: String) {
        val c = assertNotNull(fakeContent)
        c.setOffline(true)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false), null) })
    }

    private fun FakeAppApi.check(): ForgetServerCheck = assertNotNull(instance.forgetServerCheck(assertNotNull(snapshot.instance)))

    @Test
    fun withNothingElseToLoseTheQuestionNamesTheKeptVaults() {
        for (kept in listOf<Int?>(1, 3, null)) {
            val (api, _) = unlocked()
            api.script.heldCopiesAtForget(kept)
            val check = api.check()
            assertTrue(check.needsConfirmation, "kept vaults alone ask ($kept)")
            assertEquals(0, check.unsentChanges, "nothing waits ($kept)")
            val (lines, backup) = forgetCheckLines(check)
            assertEquals(listOf(assertNotNull(check.heldLine, "$kept").key), lines.map { it.key }, "the one line ($kept)")
            assertFalse(backup, "a backup file holds no kept vault, so none is offered for them ($kept)")
        }
    }

    @Test
    fun withChangesWaitingTheKeptVaultsComeRightAfterTheirCount() {
        val (api, _) = unlocked()
        api.offlineSave("Shop")
        api.script.heldCopiesAtForget(2)
        val check = api.check()
        val (lines, backup) = forgetCheckLines(check)
        assertEquals(listOf(assertNotNull(check.countLine).key, assertNotNull(check.heldLine).key), lines.takeLast(2).map { it.key }, "$lines")
        assertTrue(backup, "the backup is still offered under the first line")
    }

    /** The line over the way to the backup has a second form, and neither form is drawn without that way under it. */
    @Test
    fun theLineOverTheBackupIsDrawnOnlyWithTheWayToItInBothItsForms() {
        for ((queue, key) in listOf(SaveQueueStore.None to CopyKey.FORGET_UNSENT_KEEP_BACKUP, NotListed to CopyKey.FORGET_UNSENT_KEEP_BACKUP_PASSKEYS)) {
            val (api, _) = unlocked()
            api.offlineSave("Shop")
            api.script.passkeyQueue = queue
            val check = api.check()
            assertEquals(key, check.restoredLine?.key, "bed: the line's form")
            val (with, offered) = forgetCheckLines(check, contentOpen = true)
            assertTrue(offered, "bed: the way to the backup is offered")
            assertEquals(key, with.first().key, "over it stands its line")
            val (without, none) = forgetCheckLines(check, contentOpen = false)
            assertFalse(none, "bed: with no vault open there is no way to the backup")
            assertFalse(without.any { it.key == key }, "so no line points at one: ${without.map { it.key }}")
        }
    }

    /** A store whose entries cannot be listed now. */
    private object NotListed : SaveQueueStore by SaveQueueStore.None {
        override fun entries(): Map<String, ByteArray> = throw IllegalStateException("not listed")
    }

    @Test
    fun withNoKeptVaultTheQuestionIsAsBefore() {
        val (api, _) = unlocked()
        assertNull(api.check().heldLine)
        assertEquals(emptyList(), forgetCheckLines(api.check()).first)
        api.offlineSave("Shop")
        val check = api.check()
        assertEquals(assertNotNull(check.countLine).key, forgetCheckLines(check).first.last().key, "the count stays last")
    }

    @Test
    fun onlyTheConfirmationOfTheCheckForgetsOverKeptVaults() {
        val (api, m) = unlocked()
        api.script.heldCopiesAtForget(1)
        var askedAgain = 0
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), null) { askedAgain++ }
        assertEquals(1, askedAgain, "without the confirmation nothing is forgotten, and the question comes back")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), api.check()) { askedAgain++ }
        assertEquals(1, askedAgain)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
    }

    @Test
    fun bothQuestionsDrawTheChecksLines() {
        val screens = File("src/main/kotlin/io/silencelen/andvari/app/trust/EntryScreens.kt").readText()
        assertEquals(2, Regex("""= forgetCheckLines\(check, """).findAll(screens).count(), "this server's question and the other server's")
        assertTrue(screens.substringAfter("internal fun forgetCheckLines(").substringBefore("\n}\n").contains("check.heldLine"))
    }
}
