package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Column
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A second press of Delete account while the first one's request is still out. The shared code refuses it at once and
 * the first deletion goes on, so the second press takes nothing from the first: the page says nothing of it and shows
 * the first one under way, and work that deletion overtakes is said as not done by the person's own end, never as the
 * server's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class SecondDeletePressTest {
    private val pages = ArrayList<AccountEndRig.Page>()
    private val deleteAccount = UiText.ph(Placeholder.DELETE_ACCOUNT).shown()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() = pages.forEach { it.close() }

    /** Delete account drawn, the address and the password typed: its button takes a press. */
    private fun readyPage(api: FakeAppApi): AccountEndRig.Page {
        val p = AccountEndRig.Page(api) { m, s -> Column { s.account?.let { DeleteAccountSection(m, s, it) } } }.also { pages += it }
        p.type(0, FakeScenes.EMAIL)
        p.type(1, FakeScenes.PASSWORD)
        assertTrue(p.takesAPress(deleteAccount), "rig: the deletion can be asked for: ${p.pageLines()}")
        return p
    }

    @Test
    fun theSecondPressSaysNothing() {
        assertNull(deletionWords(DeletionResult.UNDER_WAY, 0), "the page shows the first one under way")
    }

    /** The page's lines after [presses] quick presses of its button, all before it is drawn again. The first request is still out. */
    private fun linesAfter(presses: Int): List<String> {
        val api = AccountEndRig.api(FakeScene.DELETION)
        val p = readyPage(api)
        val tap = p.quickTap(deleteAccount)
        p.act {
            api.script.holdNext()
            tap()
            repeat(presses - 1) {
                api.script.forceNext(DeletionResult.UNDER_WAY)
                tap()
            }
        }
        assertTrue(api.script.holding, "rig: the first request is still out")
        return p.pageLines().also { p.act { api.script.releaseHold() } }
    }

    @Test
    fun theSecondPressChangesNothingOnThePage() {
        assertEquals(linesAfter(presses = 1), linesAfter(presses = 2), "the second press adds no line and takes none")
    }

    @Test
    fun theFirstPressesEndStillStandsAfterTheSecondIsRefused() {
        val api = AccountEndRig.api(FakeScene.DELETION)
        val m = AccountEndRig.model(api)
        val screen = assertNotNull(api.snapshot.account?.deletion, "rig: Delete account is open")
        val answers = ArrayList<DeletionResult>()
        // A press as the page runs it: the person's end is marked, then the deletion is asked for in its section.
        val press = {
            m.personEnds()
            m.runIn(DELETION_SECTION, { settings.deleteAccount(screen, FakeScenes.EMAIL, FakeScenes.PASSWORD, null) }, { deletionWords(it, 0) }) {
                answers += it
                m.deletionAnswered(it)
            }
        }
        api.script.holdNext()
        press()
        assertTrue(api.script.holding, "rig: the first request is out")
        api.script.forceNext(DeletionResult.UNDER_WAY)
        press()
        assertEquals(listOf(DeletionResult.UNDER_WAY), answers.toList(), "rig: the second press is answered at once")
        assertTrue(api.script.holding, "rig: and the first request is still out")
        val firstScreen = AccountEndRig.api(FakeScene.FIRST_RUN).snapshot
        assertEquals(Placeholder.PERSON_ENDED_OVERTOOK, m.overtookWords(firstScreen), "the end the person asked for still stands")
    }

    @Test
    fun workTheDeletionOvertakesIsNotSaidAsTheServersEnd() {
        val api = AccountEndRig.api(FakeScene.DELETION)
        val p = readyPage(api)
        // Work asked before the deletion, still under way when it lands.
        val onItsWay = CompletableDeferred<Unit>()
        p.act {
            p.m.runIn(PASSWORD_CHANGE_SECTION, {
                onItsWay.await()
                settings.changeMasterPassword(FakeScenes.PASSWORD, "a much longer master password, 2026!")
            }, { passwordChangeWords(it, 0) })
        }
        // Two quick taps on the page's own button: the second comes before the page is drawn again.
        val tap = p.quickTap(deleteAccount)
        api.script.holdNext()
        tap()
        assertTrue(api.script.holding, "rig: the first request is out")
        api.script.forceNext(DeletionResult.UNDER_WAY)
        tap()
        assertTrue(api.script.holding, "rig: the second is refused and the first is still out")
        p.act { api.script.releaseHold() }
        assertNotNull(assertIs<EntryScreen.FirstRun>(api.snapshot.entry, "rig: the first screen").accountDeleted, "rig: the deletion landed")
        p.act { onItsWay.complete(Unit) }
        val said = assertNotNull(p.m.saidOn(api.snapshot), "the overtaken work is said where the person now is")
        assertEquals(Placeholder.PERSON_ENDED_OVERTOOK, assertIs<UiText.Ph>(said.text).placeholder, "by the person's own end, never the server's")
    }

    @Test
    fun thePageShowsTheFirstDeletionUnderWayBeforeAndAfterTheSecondAnswer() {
        val api = AccountEndRig.api(FakeScene.DELETION)
        val p = readyPage(api)
        val running = UiText.ph(Placeholder.DELETION_RUNNING).shown()
        assertFalse(running in p.pageLines(), "rig: nothing runs yet: ${p.pageLines()}")
        val underWay = { whenRead: String ->
            // The press emptied the password's field. With one typed again, only the running request holds the button.
            p.type(1, FakeScenes.PASSWORD)
            assertTrue(running in p.pageLines(), "$whenRead: the page shows the deletion under way: ${p.pageLines()}")
            assertFalse(p.takesAPress(deleteAccount), "$whenRead: its button takes no press")
        }
        val tap = p.quickTap(deleteAccount)
        api.script.holdNext()
        p.act { tap() }
        assertTrue(api.script.holding, "rig: the first request is out")
        underWay("before the second answer")
        api.script.forceNext(DeletionResult.UNDER_WAY)
        p.act { tap() }
        assertTrue(api.script.holding, "rig: the first request is still out")
        underWay("after the second answer")
        p.act { api.script.releaseHold() }
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "and the first deletion goes on to its end")
    }
}
