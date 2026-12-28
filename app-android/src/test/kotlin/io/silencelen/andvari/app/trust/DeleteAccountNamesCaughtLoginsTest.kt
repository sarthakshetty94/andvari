package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Column
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings' Delete account, drawn: the logins autofill caught for the account go with it, so the question names them
 * after its other counts, in the error color. A login caught after the question was drawn is not covered by its yes: the
 * shared code sends nothing, and the page says the new count.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class DeleteAccountNamesCaughtLoginsTest {
    private val pages = ArrayList<AccountEndRig.Page>()
    private val cannotUndo = UiText.ph(Placeholder.DELETION_CANNOT_UNDO).shown()
    private val deleteAccount = UiText.ph(Placeholder.DELETE_ACCOUNT).shown()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() {
        pages.forEach { it.close() }
        AccountEndRig.Caught.forgetTheQueue()
    }

    private fun page(api: FakeAppApi): AccountEndRig.Page = AccountEndRig.Page(api) { m, s ->
        Column { s.account?.let { DeleteAccountSection(m, s, it) } }
    }.also { pages += it }

    /** The question on show, its counts read anew. */
    private fun question(api: FakeAppApi): DeletionScreen {
        api.script.changed()
        return assertNotNull(api.snapshot.account?.deletion, "rig: Delete account is open")
    }

    private fun caughtLine(screen: DeletionScreen): String = UiText.of(assertNotNull(screen.caughtLine, "rig: a caught login is counted")).shown()

    private fun delete(api: FakeAppApi, screen: DeletionScreen): DeletionResult =
        runBlocking { api.settings.deleteAccount(screen, FakeScenes.EMAIL, FakeScenes.PASSWORD, null) }

    @Test
    fun theLoginIsNamedLastOfTheRedLines() {
        val api = AccountEndRig.api(FakeScene.DELETION)
        AccountEndRig.Caught(api).one()
        val screen = question(api)
        val p = page(api)
        val red = listOf(cannotUndo) + screen.countLines.map { UiText.of(it).shown() } + caughtLine(screen)
        assertEquals(red, p.redOnPage(), "the red lines, the login's last")
    }

    @Test
    fun aLoginCaughtAfterTheQuestionIsCountedOnThePageAndNothingIsSent() {
        val api = AccountEndRig.api(FakeScene.DELETION)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val drawn = question(api)
        val p = page(api)
        caught.one()
        assertEquals(DeletionResult.STALE, delete(api, drawn), "rig: the yes did not count the second login")
        p.act()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "rig: nothing is deleted")
        val again = assertNotNull(api.snapshot.account?.deletion, "rig: the question stands")
        assertNotSame(drawn, again, "rig: with the new count")
        assertNotEquals(caughtLine(drawn), caughtLine(again), "rig: in other words")
        assertEquals(caughtLine(again), p.redOnPage().last(), "the page says the new count, last of the red lines: ${p.redOnPage()}")
        assertEquals(DeletionResult.DONE, delete(api, again), "the yes to that question deletes")
        p.act()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and the first screen follows")
    }

    /** The page's own button gives the yes to the question the page shows, never to a count the page did not say. */
    @Test
    fun thePagesButtonDeletesNothingOverALoginCaughtSinceThePageWasDrawn() {
        val api = AccountEndRig.api(FakeScene.DELETION)
        val caught = AccountEndRig.Caught(api)
        caught.one()
        val drawn = question(api)
        val p = page(api)
        p.type(0, FakeScenes.EMAIL)
        p.type(1, FakeScenes.PASSWORD)
        caught.one()
        p.press(deleteAccount)
        p.act()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the press deletes nothing")
        val again = assertNotNull(api.snapshot.account?.deletion, "rig: the question stands")
        assertNotEquals(caughtLine(drawn), caughtLine(again), "rig: with the new count")
        assertTrue(caughtLine(again) in p.redOnPage(), "the page names both now: ${p.redOnPage()}")
        p.type(1, FakeScenes.PASSWORD)
        p.press(deleteAccount)
        p.act()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the yes to that question deletes")
    }

    @Test
    fun whereNoneWaitsNothingIsSaidOfThem() {
        val api = AccountEndRig.api(FakeScene.DELETION)
        AccountEndRig.Caught(api)
        val screen = question(api)
        assertNull(screen.caughtLine, "rig: none is counted")
        val p = page(api)
        assertEquals(listOf(cannotUndo) + screen.countLines.map { UiText.of(it).shown() }, p.redOnPage(), "the red lines, and none of a caught login")
        ComposeLiveness.assertLive("none waits")
    }
}
