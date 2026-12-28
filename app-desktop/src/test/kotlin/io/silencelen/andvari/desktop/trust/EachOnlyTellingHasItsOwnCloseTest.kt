package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.LateRecoveryResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.recovery.LateRecoveryOutcome
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.model.wire.WireError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Three lines of the first screen can be the only place that says what they say: that the changes in an open editor weren't
 * kept as its server was forgotten, that an account was deleted on this computer, and that a server didn't confirm a sign-out.
 * Each has a Close of its own, which takes that line alone, and no other Close takes it. The editor's line stands first.
 * While an account is kept here, its lock screen says that a sign-out wasn't confirmed, with the same Close.
 *
 * Drawn over the shared code's real engine on this computer's stores: an item's editor holds changes and its server is
 * forgotten over it, or the vault is signed out of and the server doesn't confirm it. The deletion is the stand-in's.
 * Then a recovery comes to its end that the person had left before its server answered.
 */
internal class EachOnlyTellingHasItsOwnCloseTest : RestoreTestKit() {
    private val close = UiText.ph(Placeholder.DISMISS).shown()
    private val editors = UiText.of(CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT).shown()

    /** The time by the clock of the app that is drawn. */
    private var now = 0L

    private fun first(a: DesktopAppApi): EntryScreen.FirstRun = assertIs<EntryScreen.FirstRun>(a.snapshot.entry, "rig: on the first screen")

    /** Alice's vault is open with a new item's editor that holds changes, and her server is forgotten over it. */
    private fun forgottenOverAnEditor(name: String): World {
        val w = world(name)
        val c = assertNotNull(w.m.content.value, "rig: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        val shown = assertNotNull(w.api.snapshot.instance, "rig: the server on show")
        runBlocking {
            if (w.api.instance.forgetServer(shown) != PlainResult.DONE) {
                val check = assertNotNull(w.api.instance.forgetServerCheck(shown), "rig: the forgetting asks first")
                assertEquals(PlainResult.DONE, w.api.instance.forgetServerConfirmed(check), "rig: the server is forgotten")
            }
        }
        w.m.onSnapshot(w.api.snapshot)
        assertEquals(AppPhase.ENTRY, w.api.snapshot.phase, "rig: at the first screen")
        assertNotNull(first(w.api).editorNotKeptAtForget, "rig: which says that the editor's changes weren't kept")
        return w
    }

    /** Alice signs out of her open vault, and her server doesn't confirm it. Also answers the notice that says so. */
    private fun signedOutUnconfirmed(name: String): Pair<World, String> {
        val w = world(name)
        // Alice's access token has expired here, and the server refuses to renew it just now, so it can't confirm the sign-out.
        val engine = EngineAppApi::class.java.getDeclaredField("engine").apply { isAccessible = true }.get(w.api) as AppEngine
        val transport = engine.transport as BearerTransport
        transport.expired += transport.sent.mapNotNull { it.bearer }
        transport.refreshAnswer = { WireResult.Refused(503, WireError("unavailable", "test")) }
        signOut(w)
        transport.refreshAnswer = null
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, first(w.api).notice, "rig: the first screen says that the server didn't confirm it")
        return w to UiText.ph(Placeholder.NOTICE_SIGN_OUT_NOT_CONFIRMED).shown()
    }

    /**
     * A recovery that the person left before its server answered comes to its end now, as [result]: handed on as the engine
     * hands it on. Answers its line on the first screen.
     */
    private fun aRecoveryEndsLate(w: World, result: LateRecoveryOutcome.Result): String {
        val outcome = outcome("origin" to "https://old.example", "email" to "bob@example.com", "via" to LateRecoveryOutcome.Via.KIT, "result" to result)
        val entry = EngineAppApi::class.java.getDeclaredField("entryPart").apply { isAccessible = true }.get(w.api)
        entry.javaClass.getMethod("lateOutcome", LateRecoveryOutcome::class.java).invoke(entry, outcome)
        w.m.onSnapshot(w.api.snapshot)
        return UiText.of(assertNotNull(first(w.api).lateRecovery, "rig: the first screen says what the recovery came to").line).shown()
    }

    /** How a recovery came to its end, its fields given by name. One that isn't given is null. */
    private fun outcome(vararg values: Pair<String, Any>): LateRecoveryOutcome {
        val given = values.toMap()
        val fields = LateRecoveryOutcome::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
        assertEquals(emptySet(), given.keys - fields.map { it.name }.toSet(), "rig: the fields of a recovery's end")
        val made = LateRecoveryOutcome::class.java.declaredConstructors.single { c -> c.parameterTypes.toList() == fields.map { it.type } }
        made.isAccessible = true
        return made.newInstance(*fields.map { given[it.name] }.toTypedArray()) as LateRecoveryOutcome
    }

    /** The whole app drawn over [api], by the clock [now], read and clicked as a person would. */
    private fun <T> app(api: DesktopAppApi, keeping: SignInKeeping = SignInKeeping.Never, block: (OnlyTellingWindow) -> T): T {
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { now }, keeping, faultLog = keptFaultLog)
        m.onSnapshot(api.snapshot)
        val d = OnlyTellingWindow { TrustApp(m, null, "log") }
        try {
            return block(d)
        } finally {
            d.close()
        }
    }

    private fun <T> app(w: World, block: (OnlyTellingWindow) -> T): T = app(w.api, HomeSignInKeeping(w.home), block)

    /** Of the lines drawn, those of [these] and every Close, from the top. */
    private fun OnlyTellingWindow.read(vararg these: String): List<String> = lines().filter { it in these || it == close }

    /** Clicks the Close right under [line], once it has stood there for a second. */
    private fun OnlyTellingWindow.closeUnder(line: String) {
        now += 1_000
        clickUnder(line, close)
    }

    /** The two lines on the first screen, and the Close of the recovery's pressed. */
    private fun theRecoverysCloseLeavesTheEditorsLine(name: String, result: LateRecoveryOutcome.Result) {
        val w = forgottenOverAnEditor(name)
        val other = aRecoveryEndsLate(w, result)
        app(w) { d ->
            assertEquals(setOf(editors, other), d.read(editors, other).toSet() - close, "rig: the first screen says both")
            d.closeUnder(other)
            assertEquals(listOf(editors, close), d.read(editors, other), "the editor's line still stands, with its own Close, and the recovery's is gone")
        }
        assertNotNull(first(w.api).editorNotKeptAtForget, "the shared code still says it too")
    }

    @Test
    fun theCloseOfARefusedRecoveryLeavesTheEditorsLine() =
        theRecoverysCloseLeavesTheEditorsLine("refused", LateRecoveryOutcome.Result.REFUSED)

    @Test
    fun theCloseOfARecoveryNobodyCanTellTheEndOfLeavesTheEditorsLine() =
        theRecoverysCloseLeavesTheEditorsLine("cannot-tell", LateRecoveryOutcome.Result.UNKNOWN)

    @Test
    fun theEditorsLineStandsFirst() {
        val w = forgottenOverAnEditor("first")
        val other = aRecoveryEndsLate(w, LateRecoveryOutcome.Result.REFUSED)
        app(w) { d -> assertEquals(listOf(editors, close, other, close), d.read(editors, other), "the editor's line first, then the recovery's, each with its Close") }
    }

    @Test
    fun theEditorsCloseTakesItsOwnLineAlone() {
        val w = forgottenOverAnEditor("own")
        val other = aRecoveryEndsLate(w, LateRecoveryOutcome.Result.REFUSED)
        app(w) { d ->
            d.closeUnder(editors)
            assertEquals(listOf(other, close), d.read(editors, other), "the recovery's line still stands, with its own Close, and the editor's is gone")
        }
        assertNull(first(w.api).editorNotKeptAtForget, "gone in the shared code too")
        w.api.close()
        assertNull(first(started(w.server, w.instance, w.dir).api).editorNotKeptAtForget, "the next start doesn't say it again")
    }

    @Test
    fun whereNobodyClosedItTheNextStartSaysTheEditorsLineAgain() {
        val w = forgottenOverAnEditor("again")
        w.api.close()
        app(started(w.server, w.instance, w.dir)) { d -> assertEquals(listOf(editors, close), d.read(editors), "the next start says it again, with its own Close") }
    }

    @Test
    fun theCloseOfTheRecoveryLeavesTheNoticeOfTheSignOut() {
        val (w, notice) = signedOutUnconfirmed("sign-out")
        val other = aRecoveryEndsLate(w, LateRecoveryOutcome.Result.REFUSED)
        app(w) { d ->
            assertEquals(setOf(notice, other), d.read(notice, other).toSet() - close, "rig: the first screen says both")
            d.closeUnder(other)
            assertEquals(listOf(notice, close), d.read(notice, other), "the sign-out's notice still stands, with its own Close, and the recovery's line is gone")
        }
    }

    @Test
    fun theSignOutsCloseTakesItsNoticeAlone() {
        val (w, notice) = signedOutUnconfirmed("sign-out-own")
        val other = aRecoveryEndsLate(w, LateRecoveryOutcome.Result.REFUSED)
        app(w) { d ->
            d.closeUnder(notice)
            assertEquals(listOf(other, close), d.read(notice, other), "the recovery's line still stands, with its own Close, and the sign-out's notice is gone")
        }
        assertNull(first(w.api).notice, "gone in the shared code too")
        w.api.close()
        assertNull(first(started(w.server, w.instance, w.dir).api).notice, "the next start doesn't say it again")
    }

    @Test
    fun whereNobodyClosedItTheNextStartSaysTheNoticeOfTheSignOutAgain() {
        val (w, notice) = signedOutUnconfirmed("sign-out-again")
        w.api.close()
        app(started(w.server, w.instance, w.dir)) { d -> assertEquals(listOf(notice, close), d.read(notice), "the next start says it again, with its own Close") }
    }

    /** Alice's sign-out isn't confirmed. Then Bob's account is made on this computer, which keeps its sign-in, and is locked. */
    private fun bobsVaultIsLocked(name: String): Pair<World, String> {
        val (w, notice) = signedOutUnconfirmed(name)
        runBlocking { signUp(w.api, w.instance, "bob@example.com") }
        // The kit's server hands out the vault of the one account that it has.
        assertNotNull(w.instance.accounts.remove("alice@example.com"), "rig: two accounts there")
        w.m.onSnapshot(w.api.snapshot)
        keepOn(w)
        lock(w)
        assertEquals(AppPhase.LOCKED, w.api.snapshot.phase, "rig: Bob's lock screen")
        return w to notice
    }

    @Test
    fun aLockScreenSaysTheNoticeOfTheSignOutUntilItsOwnClose() {
        val (w, notice) = bobsVaultIsLocked("lock")
        app(w) { d -> assertEquals(listOf(notice, close), d.lines().take(2), "above everything else on it") }
        unlock(w)
        lock(w)
        app(w) { d ->
            assertEquals(listOf(notice, close), d.lines().take(2), "the next lock screen says it again")
            d.closeUnder(notice)
            assertEquals(emptyList(), d.read(notice), "its Close takes it")
        }
        unlock(w)
        lock(w)
        app(w) { d -> assertEquals(emptyList(), d.read(notice), "the next lock screen doesn't say it again") }
        w.api.close()
        val next = started(w.server, w.instance, w.dir)
        assertEquals(AppPhase.LOCKED, next.api.snapshot.phase, "rig: Bob's lock screen")
        app(next) { d -> assertEquals(emptyList(), d.read(notice), "nor does the next start") }
    }

    @Test
    fun whereNobodyClosedItTheNextStartsLockScreenSaysTheNoticeOfTheSignOutAgain() {
        val (w, notice) = bobsVaultIsLocked("lock-again")
        w.api.close()
        val next = started(w.server, w.instance, w.dir)
        assertEquals(AppPhase.LOCKED, next.api.snapshot.phase, "rig: Bob's lock screen")
        app(next) { d -> assertEquals(listOf(notice, close), d.lines().take(2), "the next start says it again, above everything else") }
    }

    /** An account is deleted on this computer, and then a recovery comes to its end: the stand-in, the notice's line and the recovery's. */
    private fun deletedAndARecoveryEnds(): Triple<DesktopAppApi, String, String> {
        val api = FakeScenes.desktopAt(FakeScene.DELETION)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        runBlocking { api.settings.openDeletion() }
        m.onSnapshot(api.snapshot)
        m.deleteAccount(assertNotNull(api.snapshot.account?.deletion, "rig: the page to delete the account"), FakeScenes.EMAIL, FakeScenes.PASSWORD, null)
        val said = UiText.of(assertNotNull(first(api).accountDeleted, "rig: the account is deleted").line).shown()
        assertTrue(api.script.leftRecoveryAnswered(LateRecoveryResult.REFUSED), "rig: a recovery comes to its end")
        return Triple(api, said, UiText.of(assertNotNull(first(api).lateRecovery, "rig: the first screen says what the recovery came to").line).shown())
    }

    @Test
    fun theCloseOfTheRecoveryLeavesTheNoticeOfTheDeletedAccount() {
        val (api, notice, other) = deletedAndARecoveryEnds()
        app(api) { d ->
            assertEquals(setOf(notice, other), d.read(notice, other).toSet() - close, "rig: the first screen says both")
            d.closeUnder(other)
            assertEquals(listOf(notice, close), d.read(notice, other), "the notice of the deleted account still stands, with its own Close, and the recovery's line is gone")
        }
    }

    @Test
    fun theCloseOfTheDeletedAccountsNoticeTakesItAlone() {
        val (api, notice, other) = deletedAndARecoveryEnds()
        app(api) { d ->
            d.closeUnder(notice)
            assertEquals(listOf(other, close), d.read(notice, other), "the recovery's line still stands, with its own Close, and the notice of the deleted account is gone")
        }
        assertNull(first(api).accountDeleted, "gone in the shared code too")
    }
}
