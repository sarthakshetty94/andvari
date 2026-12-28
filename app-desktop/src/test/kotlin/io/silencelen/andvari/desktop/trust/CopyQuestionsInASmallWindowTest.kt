@file:OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)

package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.BackupRestoreApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.KeepOffCheck
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.awt.EventQueue
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The questions whose yes deletes this computer's copy, each with many lines at once: in the app's smallest window on
 * Windows, and in the one that the app first opens there with. The answers stand under the last line. So where the lines
 * don't all fit, the yes is out of sight as the question opens. Tab comes to each line first, and then to the answers.
 *
 * Some cases also draw pictures, into `app-desktop/build/desktop-screens/copy-questions/`, each with `<name>.lines.tsv`
 * beside it: what of the question is in view, with its top in pixels.
 */
class CopyQuestionsInASmallWindowTest {
    private val windows = ArrayList<Window>()

    @AfterTest
    fun leave() = windows.forEach { it.close() }

    private fun words(p: Placeholder): String = UiText.ph(p).shown()
    private fun words(k: CopyKey): String = UiText.of(k).shown()
    private fun shown(lines: List<CopyLine>): List<String> = lines.map { plain(UiText.of(it).shown()) }

    /**
     * A question over [over]: its [title] if it has one, what it says about what goes ([lines], in their order), and its
     * [answers], the way out first and the yes last. [draws] draws it over the app's page, and [opens] is what a person does
     * then to bring it up. [keeping] holds the switch "Keep me signed in".
     */
    private class Asked(
        val name: String,
        val title: String?,
        val lines: List<String>,
        val answers: List<String>,
        val api: FakeDesktopAppApi,
        val over: DesktopAppApi = api,
        val opens: Window.() -> Unit = {},
        val keeping: SignInKeeping = SignInKeeping.Never,
        val draws: @Composable (TrustModel) -> Unit = {},
    )

    // ---- the beds ----

    /** As [api], and a restore of a backup into this account wasn't finished on this computer. */
    private class RestoreNotFinished(private val api: FakeDesktopAppApi) : DesktopAppApi by api {
        override val restores: BackupRestoreApi = object : BackupRestoreApi by api.restores {
            override fun unfinishedRestore(): Boolean = true
        }
    }

    private val restore = words(Placeholder.RESTORE_UNFINISHED_AT_SIGN_OUT)
    private val stay = words(Placeholder.STAY_SIGNED_IN)
    private val cancel = words(CopyKey.CANCEL)
    private val signOut = words(Placeholder.SIGN_OUT)

    private fun changeNotSent(api: FakeDesktopAppApi) {
        val c = assertNotNull(api.fakeContent, "bed: the vault is open")
        c.setOffline(true)
        val saved = runBlocking { c.saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), null) }
        assertEquals(ActionResult.Ok, saved, "bed: a change is kept here")
    }

    /** The account of [scene]: a change waits, vaults may lie under Recently removed, and its notes hold a line of every kind. */
    private fun everything(scene: FakeScene = FakeScene.VAULTS): FakeDesktopAppApi = FakeScenes.desktopAt(scene).also {
        changeNotSent(it)
        it.script.heldCopiesAtSignOut(null)
        it.script.untoldAtSignOut = EVERY
    }

    /** As [everything], and the copy is stopped at a jump of the server's change counter. */
    private fun everythingOverAStoppedCopy(scene: FakeScene = FakeScene.VAULTS): FakeDesktopAppApi = everything(scene).also { it.script.jumpStopsTheCopy() }

    private fun check(api: FakeDesktopAppApi): SignOutCheck = assertNotNull(api.signOutCheck(), "bed: a sign-out can be asked for")

    /** What a sign-out says of what goes, a stopped copy's backup line first. */
    private fun losses(check: SignOutCheck): List<String> = shown(listOfNotNull(check.restoredLine, check.line, check.heldLine) + check.notedLines)

    private fun signOutAsks(name: String, api: FakeDesktopAppApi, over: DesktopAppApi, lines: List<String>): Asked {
        val sync = check(api).sendFirstLabel?.let { UiText.of(it).shown() }
        return Asked(name, words(Placeholder.SIGN_OUT_CONFIRM), lines, listOfNotNull(stay, sync, signOut), api, over) { SignOutQuestion(it, null, api.snapshot) {} }
    }

    /** "Sign out of this device?" */
    private fun signingOut(): Asked {
        val api = everythingOverAStoppedCopy()
        val lines = losses(check(api))
        assertEquals(3 + EVERY.size + 1, lines.size, "bed: the stop, the count, the vaults kept, the notes and their end: $lines")
        return signOutAsks("sign-out", api, RestoreNotFinished(api), lines + restore)
    }

    /** "Sign out anyway?" */
    private fun signingOutAnyway(): Asked {
        val api = everything()
        val lines = losses(check(api))
        assertEquals(2 + EVERY.size + 1, lines.size, "bed: the count, the vaults kept, the notes and their end: $lines")
        return Asked(
            "sign-out-anyway", words(Placeholder.SIGN_OUT_SECOND_CONFIRM), lines, listOf(stay, words(Placeholder.SIGN_OUT_ALL_THE_SAME)), api,
            opens = { presses(signOut) },
        ) { SignOutQuestion(it, null, api.snapshot) {} }
    }

    /** "Sign out of this device?" over a copy that can't be opened. */
    private fun deletingACopyThatCantBeOpened(): Asked {
        val api = everything()
        api.lock()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "bed: locked")
        api.script.openingFails(true)
        val check = check(api)
        val lines = shown(listOfNotNull(check.unopenableLine) + check.notedLines)
        assertEquals(1 + EVERY.size + 1, lines.size, "bed: the copy, the notes and their end: $lines")
        val answers = shown(listOf(assertNotNull(check.tryAgainLabel), assertNotNull(check.deleteCopyLabel)))
        return Asked("copy-cant-be-opened", words(Placeholder.SIGN_OUT_CONFIRM), lines + restore, listOf(stay) + answers, api, RestoreNotFinished(api)) {
            SignOutQuestion(it, null, api.snapshot) {}
        }
    }

    /** An invitation for another server is open. */
    private fun switchAsks(name: String, api: FakeDesktopAppApi, over: DesktopAppApi, last: List<String>): Asked {
        val opened = assertIs<OpenedInvite.OtherInstance>(api.snapshot.account?.opened, "bed: an invitation for another server is open")
        val sync = check(api).sendFirstLabel?.let { UiText.of(it).shown() }
        val lines = shown(listOf(opened.line, opened.signOutLine)) + losses(check(api)) + last
        return Asked(name, words(Placeholder.OTHER_INSTANCE_TITLE), lines, listOfNotNull(cancel, sync, UiText.of(opened.switchLabel).shown()), api, over) {
            OtherInstanceWindow(it, api.snapshot, opened)
        }
    }

    private fun switchingServers(): Asked {
        val api = everythingOverAStoppedCopy(FakeScene.OPENED_OTHER_INSTANCE)
        assertEquals(3 + EVERY.size + 1, losses(check(api)).size, "bed: the stop, the count, the vaults kept, the notes and their end")
        return switchAsks("switch", api, RestoreNotFinished(api), listOf(restore))
    }

    /** "Forget this server" */
    private fun forgettingTheServer(): Asked {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS).also {
            changeNotSent(it)
            it.script.jumpStopsTheCopy()
            it.script.heldCopiesAtForget(null)
            it.script.untoldAtForgetServer = EVERY
        }
        val instance = assertNotNull(api.snapshot.instance, "bed: signed in at a server")
        val check = assertNotNull(api.instance.forgetServerCheck(instance), "bed: the shared code's check")
        val lines = shown(listOfNotNull(check.restoredLine, check.countLine, check.heldLine) + check.notedLines)
        assertEquals(3 + EVERY.size + 1, lines.size, "bed: the stop, the count, the vaults kept, the notes and their end: $lines")
        val forget = words(CopyKey.FORGET_THIS_SERVER)
        return Asked("forget", forget, lines + restore, listOf(cancel, forget), api, RestoreNotFinished(api)) { ForgetServerQuestion(it, instance) {} }
    }

    /** As [api], and this computer holds work that andvari can't read, so it can't count what waits either. */
    private class WorkNotRead(private val api: FakeDesktopAppApi) : DesktopAppApi by api {
        private var asks: KeepOffCheck? = null

        override fun keepOffCheck(): KeepOffCheck? {
            val asked = api.keepOffCheck() ?: return null
            return asks ?: rebuilt(asked, "workUnread" to true, "unsentChanges" to null).also { asks = it }
        }
    }

    /** The question before "Keep me signed in" goes off. It has no title. */
    private fun turningOffKeeping(): Asked {
        val api = CopyQuestionsInAWindow.keepingAStoppedCopy()
        val over = WorkNotRead(api)
        val check = assertNotNull(over.keepOffCheck(), "bed: the shared code's check")
        val lines = shown(listOfNotNull(check.line, check.workLine, check.countLine))
        assertEquals(3, lines.size, "bed: the copy, the work not read and the count: $lines")
        return Asked("keep-off", null, lines, listOf(cancel, words(CopyKey.KEEP_OPERATOR_TURN_OFF)), api, over, keeping = KeepsTheSignIn(api), opens = {
            keeps(true)
            keeps(false)
        })
    }

    // ---- the answers stand under the lines ----

    private fun opened(asked: Asked, width: Int, height: Int, mode: ThemeMode = ThemeMode.Light): Window {
        val w = Window(asked, mode, width, height).also { windows += it }
        asked.opens(w)
        assertEquals(asked.lines, w.lines().filter { it in asked.lines }, "bed: it says each line once, in this order")
        return w
    }

    private fun assertItsYesComesAfterItsLines(asked: Asked, width: Int, height: Int, mode: ThemeMode = ThemeMode.Light) {
        val w = opened(asked, width, height, mode)
        val picture = "${asked.name}-${width}x$height-${mode.name.lowercase()}"
        w.picture("$picture-as-it-opens")
        assertTrue(w.isWhole(asked.title ?: asked.lines.first()), "it opens at its top")
        assertNull(w.focused(), "nothing in it has the focus")
        val cut = asked.lines.filterNot { w.isWhole(it) }
        val yes = asked.answers.last()
        if (asked.title != null) assertTrue(cut.isNotEmpty(), "bed: its lines do not all fit")
        assertTrue(cut.isEmpty() || !w.answerIsInView(yes), "while ${cut.size} of its ${asked.lines.size} lines are out of sight or cut, \"$yes\" isn't in sight")
        w.scrollsToItsFoot()
        w.picture("$picture-at-its-foot")
        if (asked.title != null) assertTrue(!w.isWhole(asked.title), "its title goes up with its lines")
        assertTrue(w.isWhole(asked.lines.last()), "at its foot its last line is whole")
        assertEquals(asked.answers, asked.answers.filter { w.answerIsWhole(it) }, "and so is each answer")
        assertEquals(asked.answers, w.answersInTheirOrder().filter { it in asked.answers }, "the way out first, the yes last")
        assertTrue(w.topOfTheAnswers(asked.answers) >= w.footOf(asked.lines.last()), "they stand under the last line")
    }

    @Test
    fun signingOutInTheSmallestWindow() = assertItsYesComesAfterItsLines(signingOut(), 464, 539)

    @Test
    fun signingOutInTheFirstWindow() = assertItsYesComesAfterItsLines(signingOut(), 464, 659)

    @Test
    fun signingOutAnywayInTheSmallestWindow() = assertItsYesComesAfterItsLines(signingOutAnyway(), 464, 539)

    @Test
    fun signingOutAnywayInTheSmallestWindowInDark() = assertItsYesComesAfterItsLines(signingOutAnyway(), 464, 539, ThemeMode.Dark)

    @Test
    fun signingOutAnywayInTheFirstWindow() = assertItsYesComesAfterItsLines(signingOutAnyway(), 464, 659)

    @Test
    fun deletingACopyThatCantBeOpenedInTheSmallestWindow() = assertItsYesComesAfterItsLines(deletingACopyThatCantBeOpened(), 464, 539)

    @Test
    fun deletingACopyThatCantBeOpenedInTheFirstWindow() = assertItsYesComesAfterItsLines(deletingACopyThatCantBeOpened(), 464, 659)

    @Test
    fun switchingServersInTheSmallestWindow() = assertItsYesComesAfterItsLines(switchingServers(), 464, 539)

    @Test
    fun switchingServersInTheFirstWindow() = assertItsYesComesAfterItsLines(switchingServers(), 464, 659)

    @Test
    fun forgettingTheServerInTheSmallestWindow() = assertItsYesComesAfterItsLines(forgettingTheServer(), 464, 539)

    @Test
    fun forgettingTheServerInTheFirstWindow() = assertItsYesComesAfterItsLines(forgettingTheServer(), 464, 659)

    /** Its three lines nearly fit. */
    @Test
    fun turningOffKeepingInTheSmallestWindow() = assertItsYesComesAfterItsLines(turningOffKeeping(), 464, 539)

    /** The sign-out's question stands at its foot, and then the account's notes come to hold one line more. */
    @Test
    fun aLineThatComesInLaterTakesTheQuestionBackToItsTop() {
        val api = everything().also { it.script.untoldAtSignOut = EVERY - CopyKey.UNTOLD_DELETION }
        val sync = check(api).sendFirstLabel?.let { UiText.of(it).shown() }
        val asked = Asked("sign-out-one-line-more", words(Placeholder.SIGN_OUT_CONFIRM), losses(check(api)), listOfNotNull(stay, sync, signOut), api) { m ->
            val s by m.snapshots.collectAsState()
            SignOutQuestion(m, null, s) {}
        }
        val w = opened(asked, 464, 539)
        w.scrollsToItsFoot()
        api.script.untoldAtSignOut = EVERY
        api.script.changed()
        val now = losses(check(api))
        assertEquals(now, w.lines().filter { it in now }, "bed: it says the new line too")
        assertTrue(w.isWhole(assertNotNull(asked.title)), "it goes back to its top")
        val cut = now.filterNot { w.isWhole(it) }
        assertTrue(cut.isNotEmpty() && !w.answerIsInView(signOut), "while ${cut.size} of its ${now.size} lines are out of sight or cut, \"$signOut\" isn't in sight")
    }

    // ---- Tab comes to each line before the answers ----

    /** "Sign out of this device?" for the account that the lock screen names: it also says the account and its server. */
    private fun signingOutOfTheNamedAccount(): Asked {
        val api = everything()
        api.lock()
        val kept = assertNotNull(api.snapshot.locked, "bed: locked").prompt
        val lines = listOf(assertNotNull(kept.email, "bed: the account is known"), words(Placeholder.KEPT_ACCOUNT_SIGN_OUT_DELETES)) + losses(check(api)) + restore
        val sync = check(api).sendFirstLabel?.let { UiText.of(it).shown() }
        return Asked("sign-out-named", words(Placeholder.SIGN_OUT_CONFIRM), lines, listOfNotNull(stay, sync, signOut), api, RestoreNotFinished(api)) {
            SignOutQuestion(it, kept, api.snapshot) {}
        }
    }

    /** The switch, which also says why the last try to switch did nothing. */
    private fun switchingServersAgain(): Asked = switchingServers().let { asked ->
        val why = "The other server didn't answer."
        Asked("switch-again", asked.title, asked.lines + why, asked.answers, asked.api, asked.over, opens = { says(why) }, draws = asked.draws)
    }

    private fun assertTabComesToEachLineFirst(asked: Asked) {
        val w = opened(asked, 464, 539)
        val lines = w.linesOnly()
        val buttons = w.answersInTheirOrder()
        val stops = w.walksTo(asked.answers.last())
        assertEquals(lines, stops.filterNot { it.isButton }.map { it.text }, "Tab comes to each line that the question says, in their order")
        assertEquals(asked.answers, stops.takeLast(asked.answers.size).map { it.text }, "and then to the answers, the way out first")
        assertEquals(buttons, stops.filter { it.isButton }.map { it.text }, "and to each button once")
        assertEquals(emptyList(), stops.filterNot { it.whole }.map { it.text }, "what the focus is on is whole in sight")
    }

    @Test
    fun tabThroughTheSignOut() = assertTabComesToEachLineFirst(signingOut())

    @Test
    fun tabThroughTheSignOutOfTheNamedAccount() = assertTabComesToEachLineFirst(signingOutOfTheNamedAccount())

    @Test
    fun tabThroughTheSignOutAnyway() = assertTabComesToEachLineFirst(signingOutAnyway())

    @Test
    fun tabOverACopyThatCantBeOpened() = assertTabComesToEachLineFirst(deletingACopyThatCantBeOpened())

    @Test
    fun tabThroughTheSwitch() = assertTabComesToEachLineFirst(switchingServers())

    @Test
    fun tabThroughTheSwitchThatSaysWhy() = assertTabComesToEachLineFirst(switchingServersAgain())

    @Test
    fun tabThroughForgettingTheServer() = assertTabComesToEachLineFirst(forgettingTheServer())

    @Test
    fun tabThroughTurningOffKeeping() = assertTabComesToEachLineFirst(turningOffKeeping())

    /** The mark round the line that the focus is on. */
    private fun assertTheMarkMovesNothing(mode: ThemeMode) {
        val asked = signingOutAnyway()
        val w = opened(asked, 464, 539, mode)
        val before = w.placesOfTheWords()
        w.tabs()
        assertEquals(asked.title, w.focused(), "Tab comes to its title")
        w.picture("${asked.name}-464x539-${mode.name.lowercase()}-focus-on-its-title")
        w.tabs()
        assertEquals(asked.lines.first(), w.focused(), "and then to its first line")
        assertEquals(before, w.placesOfTheWords(), "nothing moves for the mark")
        w.picture("${asked.name}-464x539-${mode.name.lowercase()}-focus-on-a-line")
    }

    @Test
    fun theFocusMarkInLight() = assertTheMarkMovesNothing(ThemeMode.Light)

    @Test
    fun theFocusMarkInDark() = assertTheMarkMovesNothing(ThemeMode.Dark)

    // ---- each answer's words stand on one line ----

    private fun assertEachAnswerIsOnOneLine(asked: Asked) {
        assertEquals(3, asked.answers.size, "bed: it has three answers: ${asked.answers}")
        val w = opened(asked, 464, 539)
        assertEquals(asked.answers.map { "$it: 1" }, asked.answers.map { "$it: ${w.linesOfAnswer(it)}" }, "how many lines the words of each answer take")
    }

    @Test
    fun theAnswersOfTheSignOutAreOnOneLineEach() = everything().let { assertEachAnswerIsOnOneLine(signOutAsks("sign-out-three-answers", it, it, losses(check(it)))) }

    @Test
    fun theAnswersOverACopyThatCantBeOpenedAreOnOneLineEach() = assertEachAnswerIsOnOneLine(deletingACopyThatCantBeOpened())

    @Test
    fun theAnswersOfTheSwitchAreOnOneLineEach() = everything(FakeScene.OPENED_OTHER_INSTANCE).let { assertEachAnswerIsOnOneLine(switchAsks("switch-three-answers", it, it, emptyList())) }

    // ---- a question that fits ----

    /** One change waits, and the question says nothing else. */
    @Test
    fun signingOutOverOneChangeFitsTheFirstWindow() {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS).also { changeNotSent(it) }
        val asked = signOutAsks("sign-out-one-change", api, api, losses(check(api)))
        assertEquals(1, asked.lines.size, "bed: it says one line: ${asked.lines}")
        val w = opened(asked, 464, 659)
        w.picture("sign-out-one-change-464x659-light")
        assertTrue(w.isWhole(assertNotNull(asked.title)) && w.isWhole(asked.lines.single()), "it is whole as it opens")
        assertEquals(asked.answers, asked.answers.filter { w.answerIsWhole(it) }, "and so is each answer")
    }

    /** One place where Tab comes: what it reads, whether it is a button, and whether all of it is in sight then. */
    private class Stop(val text: String, val isButton: Boolean, val whole: Boolean)

    /** The app's window, with a question over it. It's drawn off screen, and its own thread waits while it's worked on. */
    private class Window(private val asked: Asked, mode: ThemeMode, private val width: Int, private val height: Int) {
        private val model = TrustModel(asked.over, CoroutineScope(Dispatchers.Unconfined), { 0L }, asked.keeping).also { it.onSnapshot(asked.api.snapshot) }
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val surface = SkiaSurface.makeRasterN32Premul(width, height)
        private var t = 0L
        private val platform = object : PlatformContext by PlatformContext.Empty {
            override val windowInfo: WindowInfo = object : WindowInfo {
                override val isWindowFocused: Boolean = true
                override val containerSize: IntSize = IntSize(width, height)
            }

            override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                    owners += semanticsOwner
                }

                override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                    owners -= semanticsOwner
                }

                override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
            }
        }
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )

        init {
            alone {
                scene.setContent {
                    AndvariDesktopTheme(mode) {
                        Surface {
                            Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") }
                            asked.draws(model)
                        }
                    }
                }
                frames()
                frames()
            }
        }

        private fun <T> alone(work: () -> T): T {
            val who = "CopyQuestionsInASmallWindowTest"
            val held = CountDownLatch(1)
            val done = CountDownLatch(1)
            EventQueue.invokeLater {
                held.countDown()
                done.await()
            }
            val r = try {
                assertTrue(held.await(Settle.SETTLE_MS, TimeUnit.MILLISECONDS), "$who: the window's thread did not answer within ${Settle.SETTLE_MS} ms")
                work()
            } finally {
                done.countDown()
            }
            Settle.windowThread(who)
            return r
        }

        private fun frames() = repeat(4) {
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        private fun textOf(n: SemanticsNode): String? = n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.let { plain(it) }?.takeIf { it.isNotBlank() }

        /** The question's own drawing, which lies over the page. */
        private fun question(): List<SemanticsNode> =
            assertNotNull(owners.drop(1).lastOrNull(), "bed: the question is on show").getAllSemanticsNodes(mergingEnabled = false).sortedBy { it.positionInRoot.y }

        private fun button(n: SemanticsNode): SemanticsNode? = generateSequence(n) { it.parent }.firstOrNull { SemanticsActions.OnClick in it.config }

        private fun line(text: String): SemanticsNode =
            assertNotNull(question().singleOrNull { textOf(it) == text && button(it) == null }, "it says once \"$text\": ${question().mapNotNull { textOf(it) }}")

        private fun answer(text: String): SemanticsNode =
            assertNotNull(question().singleOrNull { textOf(it) == text && button(it) != null }, "one button reads \"$text\": ${question().mapNotNull { textOf(it) }}")

        private fun laidOut(n: SemanticsNode): TextLayoutResult? =
            ArrayList<TextLayoutResult>().also { n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }.singleOrNull()

        /** All of it is in view, and where it is words, it had room for each of their lines. */
        private fun whole(n: SemanticsNode): Boolean =
            n.boundsInRoot.let { it.height >= n.size.height - 0.5f && it.width >= n.size.width - 0.5f } && laidOut(n)?.didOverflowHeight != true

        /** Every line from the top, also those that are out of sight. */
        fun lines(): List<String> = alone {
            frames()
            question().mapNotNull { textOf(it) }
        }

        fun isWhole(text: String): Boolean = alone { whole(line(text)) }

        fun answerIsWhole(text: String): Boolean = alone { whole(answer(text)) && whole(assertNotNull(button(answer(text)))) }

        /** Some of it can be seen, and clicked. */
        fun answerIsInView(text: String): Boolean = alone { assertNotNull(button(answer(text))).boundsInRoot.let { it.height > 0f && it.width > 0f } }

        /** What the buttons read, row by row, and from the left in each row. */
        fun answersInTheirOrder(): List<String> = alone {
            question().filter { textOf(it) != null && button(it) != null }.sortedWith(compareBy({ it.positionInRoot.y.toInt() }, { it.positionInRoot.x })).mapNotNull { textOf(it) }
        }

        fun topOfTheAnswers(answers: List<String>): Float = alone { answers.minOf { answer(it).positionInRoot.y } }

        fun footOf(text: String): Float = alone { line(text).let { it.positionInRoot.y + it.size.height } }

        fun linesOfAnswer(text: String): Int = alone { assertNotNull(laidOut(answer(text)), "rig: \"$text\" tells how it is laid out").lineCount }

        private fun withTheFocus(): SemanticsNode? = question().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }

        /** What [n] reads: its own words, or those inside it. */
        private fun reads(n: SemanticsNode): String? = textOf(n) ?: n.children.firstNotNullOfOrNull { reads(it) }

        /** What in the question holds the keyboard's focus. */
        fun focused(): String? = alone { withTheFocus()?.let { reads(it) ?: "something without words" } }

        /** Everything that the question says, from the top, but for what its buttons read. */
        fun linesOnly(): List<String> = alone {
            frames()
            question().filter { button(it) == null }.mapNotNull { textOf(it) }
        }

        /** Where the letters of each of its words' lines stand, from the top. */
        fun placesOfTheWords(): List<String> = alone {
            frames()
            question().filter { textOf(it) != null }.map { n ->
                val text = assertNotNull(laidOut(n), "rig: it tells how it is laid out")
                val b = n.boundsInRoot
                // The words stand in the middle of what the focus comes to, with the mark's room round them.
                "${textOf(n)}: ${b.left + (b.width - text.size.width) / 2}, ${n.positionInRoot.y + (n.size.height - text.size.height) / 2f}"
            }
        }

        /** Tab, once. What it comes to is brought into sight. */
        fun tabs() = alone { tab() }

        private fun tab() {
            scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyUp))
            repeat(8) { frames() }
        }

        /** Tab, from here until the focus is on [last]: every place where it comes, in their order. */
        fun walksTo(last: String): List<Stop> = alone {
            val stops = ArrayList<Stop>()
            while (stops.size < 40) {
                tab()
                val n = assertNotNull(withTheFocus(), "rig: something in the question has the focus after Tab: ${stops.map { it.text }}")
                stops += Stop(reads(n) ?: "something without words", button(n) != null, whole(n))
                if (stops.last().isButton && stops.last().text == last) break
            }
            stops
        }

        /** The app says [sentence] about what was tried last. */
        fun says(sentence: String) = alone {
            model.say(UiText.Plain(sentence))
            frames()
            frames()
        }

        /** The switch "Keep me signed in" goes on or off. */
        fun keeps(on: Boolean) = alone {
            model.setKeepSignIn(on)
            frames()
            frames()
        }

        /** Acts on the question's one button that reads [text], as assistive technology does. */
        fun presses(text: String) = alone {
            assertNotNull(button(answer(text))?.config?.getOrNull(SemanticsActions.OnClick)?.action, "rig: \"$text\" can be acted on")()
            frames()
            frames()
        }

        fun scrollsToItsFoot() = alone {
            fun scroller() = assertNotNull(question().firstOrNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }, "bed: the question can scroll")
            val range = scroller().config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(assertNotNull(scroller().config.getOrNull(SemanticsActions.ScrollBy)?.action, "bed: it takes a scroll")(0f, 20_000f), "bed: it took it")
            var rounds = 0
            while (range.value() < range.maxValue() && rounds++ < 50) frames()
            assertEquals(range.maxValue(), range.value(), "bed: it is at its foot")
        }

        /** Draws the window into `<name>.png`, and the question's lines in view into `<name>.lines.tsv` beside it. */
        fun picture(name: String) = alone {
            frames()
            OUT.mkdirs()
            File(OUT, "$name.png").writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
            val seen = question().filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }.mapNotNull { n -> textOf(n)?.let { n.boundsInRoot.top.toInt() to it } }
            File(OUT, "$name.lines.tsv").writeText(seen.joinToString("") { (top, text) -> "$top\t${if (OPEN_MARK in text) "AWAITING" else "final"}\t${text.replace('\n', ' ')}\n" })
        }

        fun close() = alone { scene.close() }
    }

    private companion object {
        /** Each kind of line that an account's notes can hold at once. Of the last backup's two lines, the longer one. */
        val EVERY = setOf(
            CopyKey.BACKUP_CUT_SHORT_UNKNOWN_IN_QUESTION, CopyKey.BACKUP_STILL_BEING_MADE, CopyKey.UNTOLD_DELETION, CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_UNFINISHED,
            CopyKey.UNTOLD_NEW_PASSWORD, CopyKey.UNTOLD_MESSAGES, CopyKey.UNTOLD_UNKNOWN, CopyKey.WAITED_IN_MEMORY_IN_QUESTION,
        )
        val OUT = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "copy-questions")

        /** The mark that the app draws before a line still waiting for its words. */
        val OPEN_MARK = Char(0x27E6).toString()

        fun plain(text: String): String = withoutBreakMarks(text)
    }
}
