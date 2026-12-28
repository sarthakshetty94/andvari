package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * While a screen reader works the phone's screen by touch, the Close of a notice that nothing says again takes the notice
 * away only once the reader has stood on each of its lines. Until then, a press on it leads the reader to the next line
 * that it hasn't stood on, and takes nothing away.
 *
 * Compose offers a reader only what is in view, and it works that out with the phone's own graphics: hence the mode below.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AReaderMeetsAnOnlyTellingBeforeItGoesOnPhoneTest {
    private val pages = ArrayList<AccountEndRig.Page>()
    private val dismiss = UiText.ph(Placeholder.DISMISS).shown()
    private val editors = UiText.of(CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT).shown()
    private val signOut = UiText.ph(Placeholder.NOTICE_SIGN_OUT_NOT_CONFIRMED).shown()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() = pages.forEach { it.close() }

    private fun first(api: FakeAppApi): EntryScreen.FirstRun = assertIs<EntryScreen.FirstRun>(api.snapshot.entry, "rig: the first screen")

    /** The first screen with the notice of a sign-out that its server didn't confirm, and above it that an editor's work wasn't kept. */
    private fun bothOnTheFirstScreen(): FakeAppApi {
        val api = AccountEndRig.api(FakeScene.FIRST_RUN)
        api.script.signOutNotConfirmedOnFirstScreen()
        api.script.editorNotKeptAtForget()
        return api
    }

    private fun firstPage(api: FakeAppApi): AccountEndRig.Page = AccountEndRig.Page(api) { m, s ->
        (s.entry as? EntryScreen.FirstRun)?.let { FirstRunScreen(m, s, it) }
    }.also { pages += it }

    private fun lockPage(api: FakeAppApi): AccountEndRig.Page = AccountEndRig.Page(api) { m, s ->
        s.locked?.let { LockScreen(m, s, it) }
    }.also { pages += it }

    /** The paragraphs of the notice that an account was deleted, as they are to be read. */
    private fun paragraphs(notice: AccountDeletedNotice?): List<String> = assertNotNull(notice, "rig: the notice of a deleted account").lines.map { UiText.of(it).shown() }

    private fun AccountEndRig.Drawn.says(line: String): Boolean = line in pageLines()

    @Test
    fun aCloseWhoseLineTheReaderNeverMetLeadsItThere() {
        AccountEndRig.aScreenReaderIsOn()
        val api = bothOnTheFirstScreen()
        val p = firstPage(api)
        p.readerActsUnder(editors, dismiss)
        assertTrue(p.says(editors), "the line still stands: ${p.pageLines()}")
        assertEquals(editors, p.readerStandsOn(), "and the reader stands on it now")
        p.readerActsUnder(editors, dismiss)
        assertFalse(p.says(editors), "the next press on its Close takes it: ${p.pageLines()}")
        assertNull(first(api).editorNotKeptAtForget, "in the shared code too")
        assertTrue(p.says(signOut), "and only that one: ${p.pageLines()}")
        ComposeLiveness.assertLive("the first screen")
    }

    @Test
    fun afterOneCloseTheNextNoticeStaysUntilTheReaderMetItsLine() {
        AccountEndRig.aScreenReaderIsOn()
        val api = bothOnTheFirstScreen()
        val p = firstPage(api)
        p.readerGoesTo(editors)
        p.readerActsUnder(editors, dismiss)
        assertFalse(p.says(editors), "the reader had stood on the first line, so its Close takes it at once: ${p.pageLines()}")
        p.readerActsUnder(signOut, dismiss)
        assertTrue(p.says(signOut), "the next notice still stands: ${p.pageLines()}")
        assertEquals(signOut, p.readerStandsOn(), "and the reader stands on it now")
        p.readerActsUnder(signOut, dismiss)
        assertFalse(p.says(signOut), "the next press on its Close takes it: ${p.pageLines()}")
        ComposeLiveness.assertLive("one after the other")
    }

    @Test
    fun aNoticeOfSeveralParagraphsGoesOnceTheReaderMetEachOfThem() {
        AccountEndRig.aScreenReaderIsOn()
        val api = AccountEndRig.api(FakeScene.FIRST_RUN)
        api.script.accountDeletedAtStart(email = "rowan@example.com", late = 2, latePasskeys = 0, passkeysMayBeLeft = true)
        val said = paragraphs(first(api).accountDeleted)
        assertEquals(3, said.size, "rig: three paragraphs: $said")
        val p = firstPage(api)
        p.readerGoesTo(said[1])
        for (n in listOf(0, 2)) {
            p.readerActsUnder(said.last(), dismiss)
            assertEquals(said, p.pageLines().filter { it in said }, "the whole notice still stands: ${p.pageLines()}")
            assertEquals(said[n], p.readerStandsOn(), "and the reader stands on the first paragraph that it hadn't met")
        }
        p.readerActsUnder(said.last(), dismiss)
        assertEquals(emptyList(), p.pageLines().filter { it in said }, "then its Close takes all of it: ${p.pageLines()}")
        ComposeLiveness.assertLive("three paragraphs")
    }

    @Test
    fun onTheLockScreenBothNoticesAreMetFirst() {
        AccountEndRig.aScreenReaderIsOn()
        val api = AccountEndRig.api(FakeScene.LOCKED)
        api.script.accountDeletedAtStart(email = "rowan@example.com", late = 0, latePasskeys = 0, passkeysMayBeLeft = false)
        api.script.signOutNotConfirmedOnLockScreen()
        val deletion = paragraphs(api.snapshot.locked?.accountDeleted).single()
        val p = lockPage(api)
        assertTrue(p.says(signOut) && p.says(deletion), "the lock screen says both: ${p.pageLines()}")
        for (notice in listOf(signOut, deletion)) {
            p.readerActsUnder(notice, dismiss)
            assertTrue(p.says(notice), "the notice still stands: ${p.pageLines()}")
            assertEquals(notice, p.readerStandsOn(), "and the reader stands on it now")
            p.readerActsUnder(notice, dismiss)
            assertFalse(p.says(notice), "the next press on its Close takes it: ${p.pageLines()}")
        }
        ComposeLiveness.assertLive("the lock screen")
    }

    /** Without a screen reader the Close is pressed where it is seen, under the line. */
    @Test
    fun withNoReaderTheCloseTakesTheLineAtOnce() {
        val p = firstPage(bothOnTheFirstScreen())
        p.pressUnder(editors, dismiss)
        assertFalse(p.says(editors), "the line is gone: ${p.pageLines()}")
        ComposeLiveness.assertLive("no reader")
    }
}
