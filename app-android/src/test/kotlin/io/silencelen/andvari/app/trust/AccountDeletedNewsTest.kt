package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.VaultUnlockResult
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
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The notice that an account was deleted from this phone, drawn: one notice, each line of the shared code's a paragraph
 * of its own in the plain color, 8 dp apart and in its order, under one Dismiss that takes them all. With nobody signed
 * in the first screen says it. With another account kept here that account's lock screen says it, on top of everything
 * of its own, through every unlock and lock until the Dismiss.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class AccountDeletedNewsTest {
    private val pages = ArrayList<AccountEndRig.Page>()
    private val dismiss = UiText.ph(Placeholder.DISMISS).shown()
    private val gone = "rowan@example.com"

    /** Words of the mark, which the first screen and the lock screen draw above their own. */
    private val mark = "the keeper of the hoard"

    @Before
    fun rearm() = ComposeLiveness.rearm()

    @After
    fun leave() = pages.forEach { it.close() }

    /** The notice's paragraphs in the shared code's order, as they are to be read. */
    private fun paragraphs(notice: AccountDeletedNotice): List<String> =
        listOfNotNull(notice.line, notice.lateLine, notice.latePasskeysLine, notice.passkeysLine).map { UiText.of(it).shown() }

    /** Each of [said] in the plain color, 8 dp under the one before it, and the Dismiss under the last. */
    private fun readAsOneNotice(p: AccountEndRig.Page, said: List<String>) {
        for (line in said) assertEquals(p.plainInk, p.pageColor(line), "\"$line\" is in the plain color")
        for ((upper, lower) in said.zipWithNext()) {
            val gap = p.place(lower).top - p.place(upper).bottom
            assertTrue(abs(gap - 8f) < 1.01f, "\"$lower\" stands 8 dp under the paragraph before it: $gap")
        }
        assertEquals(1, p.pageLines().count { it == dismiss }, "one Dismiss: ${p.pageLines()}")
        assertTrue(p.place(dismiss).top >= p.place(said.last()).bottom, "under the last paragraph")
    }

    // ---- the first screen ----

    private fun first(api: FakeAppApi): EntryScreen.FirstRun = assertIs<EntryScreen.FirstRun>(api.snapshot.entry, "rig: the first screen")

    private fun firstPage(api: FakeAppApi): AccountEndRig.Page = AccountEndRig.Page(api) { m, s ->
        (s.entry as? EntryScreen.FirstRun)?.let { FirstRunScreen(m, s, it) }
    }.also { pages += it }

    /**
     * The first screen with a notice of [late] logins, of [latePasskeys] passkeys and, where [passkeys], of passkeys that
     * may be left: drawn, read and dismissed.
     */
    private fun saidOnTheFirstScreen(late: Int?, passkeys: Boolean, paragraphs: Int, latePasskeys: Int = 0) {
        val case = "late: $late, late passkeys: $latePasskeys, passkeys: $passkeys"
        val api = AccountEndRig.api(FakeScene.FIRST_RUN)
        api.script.accountDeletedAtStart(email = gone, late = late, latePasskeys = latePasskeys, passkeysMayBeLeft = passkeys)
        val said = paragraphs(assertNotNull(first(api).accountDeleted, "rig: the first screen holds the notice"))
        assertEquals(paragraphs, said.size, "rig: $case: $said")
        val p = firstPage(api)
        assertEquals(said, p.pageLines().filter { it in said }, "$case: every paragraph, in order: ${p.pageLines()}")
        readAsOneNotice(p, said)
        p.press(dismiss)
        assertNull(first(api).accountDeleted, "$case: the Dismiss takes the notice")
        assertTrue(UiText.of(CopyKey.FIRST_SIGN_IN).shown() in p.pageLines(), "$case: the first screen stands: ${p.pageLines()}")
        assertEquals(emptyList(), p.pageLines().filter { it in said || it == dismiss }, "$case: and nothing of the notice is left")
        ComposeLiveness.assertLive(case)
    }

    @Test
    fun theFirstScreenSaysEveryParagraphUnderOneDismiss() = saidOnTheFirstScreen(late = 2, passkeys = true, paragraphs = 4, latePasskeys = 3)

    @Test
    fun theFirstScreenSaysThatTheLateLoginsCannotBeTold() = saidOnTheFirstScreen(late = null, passkeys = false, paragraphs = 2)

    @Test
    fun theFirstScreenSaysThePasskeysRightAfterTheDeletionWhereNoLoginCameLate() = saidOnTheFirstScreen(late = 0, passkeys = true, paragraphs = 2)

    @Test
    fun theFirstScreenSaysADeletionAloneAsOneParagraph() = saidOnTheFirstScreen(late = 0, passkeys = false, paragraphs = 1)

    // ---- the lock screen of another account ----

    private fun lockPage(api: FakeAppApi): AccountEndRig.Page = AccountEndRig.Page(api) { m, s ->
        s.locked?.let { LockScreen(m, s, it) }
    }.also { pages += it }

    private fun lockedWithNews(): Pair<FakeAppApi, List<String>> {
        val api = AccountEndRig.api(FakeScene.LOCKED)
        api.script.accountDeletedAtStart(email = gone, late = 1, latePasskeys = 0, passkeysMayBeLeft = true)
        val said = paragraphs(assertNotNull(api.snapshot.locked?.accountDeleted, "rig: the lock screen holds the notice"))
        assertEquals(3, said.size, "rig: every paragraph: $said")
        return api to said
    }

    private fun unlockAndLock(p: AccountEndRig.Page) {
        p.act {
            val locked = assertNotNull(p.api.snapshot.locked, "rig: locked")
            assertEquals(VaultUnlockResult.DONE, runBlocking { p.api.unlock(locked, FakeScenes.PASSWORD) }, "rig: the unlock")
        }
        assertEquals(AppPhase.UNLOCKED, p.api.snapshot.phase, "rig: open")
        assertEquals(emptyList(), p.pageLines(), "rig: the lock screen is gone")
        p.act { p.api.lock() }
        assertEquals(AppPhase.LOCKED, p.api.snapshot.phase, "rig: locked again")
        assertTrue(mark in p.pageLines(), "rig: the lock screen is drawn again: ${p.pageLines()}")
    }

    @Test
    fun theLockScreenSaysItAboveEverythingOfItsOwn() {
        val (api, said) = lockedWithNews()
        val p = lockPage(api)
        assertEquals(said + dismiss, p.pageLines().take(said.size + 1), "the notice first, then what the lock screen draws: ${p.pageLines()}")
        readAsOneNotice(p, said)
        assertTrue(p.place(dismiss).bottom <= p.place(mark).top, "above the mark")
        for (line in said) {
            val at = p.place(line)
            assertTrue(abs(at.left - 24f) < 1.01f && abs(at.right - 336f) < 1.01f, "\"$line\" fills the column, so it starts where the column does: $at")
        }
    }

    @Test
    fun theLockScreenKeepsItThroughAnUnlockUntilTheDismiss() {
        val (api, said) = lockedWithNews()
        val p = lockPage(api)
        unlockAndLock(p)
        assertEquals(said, p.pageLines().filter { it in said }, "there at the next lock: ${p.pageLines()}")
        p.press(dismiss)
        assertNull(assertNotNull(api.snapshot.locked).accountDeleted, "the Dismiss takes it")
        assertTrue(mark in p.pageLines(), "the lock screen stands: ${p.pageLines()}")
        assertEquals(emptyList(), p.pageLines().filter { it in said || it == dismiss }, "without it")
        unlockAndLock(p)
        assertEquals(emptyList(), p.pageLines().filter { it in said || it == dismiss }, "and it is not back at the next lock")
        ComposeLiveness.assertLive("dismissed on the lock screen")
    }

    @Test
    fun aLockScreenWithoutItStartsWithItsOwnMark() {
        val api = AccountEndRig.api(FakeScene.LOCKED)
        assertNull(assertNotNull(api.snapshot.locked, "rig: locked").accountDeleted, "rig: no account was deleted")
        val p = lockPage(api)
        assertEquals(mark, p.pageLines().first(), "the mark's words first: ${p.pageLines()}")
        assertEquals(0, p.pageLines().count { it == dismiss }, "nothing to dismiss: ${p.pageLines()}")
        ComposeLiveness.assertLive("a lock screen without the notice")
    }
}
