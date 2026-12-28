package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.content.StrictSaveQueueStore
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.OriginCanon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * A login that autofill caught while the vault was closed waits on this phone until the vault opens, and a sign-out
 * deletes it, except over a stopped copy. The iPhone's question says so, last of what would be lost, wherever it is asked:
 * in Settings, on the lock screen, before a kept account is signed out, and on the page of a switch to another server.
 * Only the logins of the account that goes are counted.
 */
class IphoneSignOutCaughtLoginsTest {
    private val one = "1 login from autofill for this account hasn't been saved yet. If you continue, it's lost."
    private val two = "2 logins from autofill for this account haven't been saved yet. If you continue, they're lost."
    private val unknown = "andvari can't tell whether logins from autofill for this account are still waiting to be saved. " +
        "If you continue, any that are waiting are lost."

    private fun words(key: CopyKey, vararg values: String): String = IphoneText.of(CopyLine.of(key, *values)).shown()

    private fun check(unsent: Int? = 0, held: Int? = 0, unopenable: Boolean = false) =
        SignOutCheck(unsent, false, "https://home.example", "u1", false, unopenable, false, held)

    /** What the question over [check] says where [caught] logins would go with it. */
    private fun said(
        check: SignOutCheck, caught: Int?, step: SignOutStep = SignOutStep.FIRST, switching: Boolean = false,
        answer: SendFirstResult? = null, sending: Boolean = false,
    ): List<String> =
        assertNotNull(IphoneSentences.signOutAsk(SignOutAskState(step, counting(check, caught), answer, sending, switching))).lines.map { it.shown() }

    /** [check] with [caught] logins that go with the sign-out, as the engine makes it. Everything else in it stays. */
    private fun counting(check: SignOutCheck, caught: Int?) = SignOutCheck(
        check.unsentChanges, check.canSendFirst, check.origin, check.userId, check.restoredStop, check.unopenableCopy,
        check.unlockTriesAgain, check.heldCopies, check.vaultOpen, caught, check.formerOrigins, check.queuedPasskeys,
    )

    @Test
    fun theyAreSaidLastOfWhatIsLostAtBothSteps() {
        val lost = listOf(words(CopyKey.SIGN_OUT_UNSENT_LOST, "3"), words(CopyKey.SIGN_OUT_HELD_LOST_ONE), one)
        for (switching in listOf(false, true)) for (step in listOf(SignOutStep.FIRST, SignOutStep.SECOND)) {
            assertEquals(lost, said(check(3, 1), 1, step, switching), "${if (switching) "switch" else "sign-out"}, $step")
        }
        val after = listOf(IphoneText.of(CopyKey.SIGN_OUT_SEND_FIRST_FAILED).shown(), IphoneText.ph(IphonePlaceholder.WORKING).shown())
        assertEquals(lost + after, said(check(3, 1), 1, answer = SendFirstResult.NOT_ALL_SENT, sending = true), "what sending first answered comes after what is lost")
    }

    @Test
    fun aloneTheyAreCountedOrSaidAsNotKnown() {
        assertEquals(listOf(one), said(check(), 1), "one login")
        assertEquals(listOf(two), said(check(), 2), "two logins")
        assertEquals(listOf(unknown), said(check(), null), "the phone can't tell")
        assertEquals(emptyList(), said(check(), 0), "no login")
    }

    @Test
    fun overACopyThatCannotBeOpenedTheyAreSaidAfterItsOwnLine() {
        val own = words(CopyKey.SIGN_OUT_COPY_UNOPENABLE)
        assertEquals(listOf(own, one), said(check(null, null, unopenable = true), 1))
        assertEquals(listOf(own), said(check(null, null, unopenable = true), 0), "no login")
    }

    /** The screens over the made-up engine ([over]: with some of its answers changed), on a phone that holds the logins autofill caught. */
    private class Bed(scene: FakeScene = FakeScene.VAULTS, over: (FakeAppApi) -> AppApi = { it }, ready: (FakeAppApi) -> Unit = {}) {
        val crashes = Crashes()
        val engine: FakeAppApi = fake(scene).also(ready)
        private val own: SignOutCheck = assertNotNull(engine.signOutCheck(), "the bed: an account to sign out")
        private val queue = InMemorySaveQueue()

        /** The logins as the phone reads them. */
        var store: SaveQueueStore = queue
            set(value) {
                field = value
                engine.script.caughtQueue = value
            }
        var now = 0L
        val m = IphoneTrustModel(over(engine), crashes.scope, JOIN_BASE, { now }).also { it.asksQuickByItself = false }
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            engine.script.caughtQueue = queue
            seen()
        }

        /** Autofill catches the login [id] for [userId] at [origin]: the account of this bed, unless another is named. Nothing is drawn again. */
        fun catches(id: String, userId: String = own.userId, origin: String = own.origin) {
            queue.map[id] = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "sealed"))
        }

        fun seen() = m.onSnapshot(engine.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

        fun tap(id: String) {
            assertIs<IphoneRow.Press>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        fun askToSignOut() {
            tap("vault.settings")
            tap("vault.settings.signOut")
        }

        /** The question on show has stood long enough for its yes to count. */
        fun read() {
            now += IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
        }

        fun yesOfTheSecondStep() {
            read()
            tap("$ASK.yes.second")
        }

        /** Closes the switch's own question and opens another, so that the next tap on the switch is a first tap. */
        fun theSwitchsQuestionIsClosed() {
            m.signOutAskOpenNow?.close()
            m.signOutAsk().open()
            seen()
            assertEquals(emptyList(), lines(IphoneOpenedRows.UNSENT), "the bed: the switch's question is not open")
        }

        /** The lines on show under [id], in their order. */
        fun lines(id: String): List<String> = all().filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith("$id.line.") }.map { it.text.shown() }

        val step: SignOutStep get() = m.signOutAskShown.value.step
        val signedIn: Boolean get() = engine.snapshot.account != null
    }

    @Test
    fun settingsSaysThemWhereNothingElseIsLostAndAsksOnce() {
        val b = Bed()
        b.catches("a")
        b.askToSignOut()
        assertEquals(listOf(one), b.lines(ASK))
        b.read()
        b.tap("$ASK.yes.first")
        assertEquals(false, b.signedIn, "the one yes signs out")
        b.crashes.none()
    }

    @Test
    fun onlyTheLoginsOfTheAccountThatGoesAreCounted() {
        val b = Bed()
        b.catches("a")
        b.catches("b", userId = "another-account")
        b.catches("c", origin = "https://another.example")
        b.askToSignOut()
        assertEquals(listOf(one), b.lines(ASK))
        b.crashes.none()
    }

    @Test
    fun aLoginCaughtWhileTheQuestionStandsIsSaidBeforeAnythingIsDeleted() {
        val b = Bed()
        b.catches("a")
        b.askToSignOut()
        assertEquals(listOf(one), b.lines(ASK), "the question opens with one login")
        b.read()
        b.catches("b")
        b.tap("$ASK.yes.first")
        assertEquals(true, b.signedIn, "the yes to one login does not delete two")
        assertEquals(listOf(two), b.lines(ASK), "the question stands, with the new count")
        b.tap("$ASK.yes.first")
        assertEquals(true, b.signedIn, "nor does the second touch of a double tap: the new count is still unread")
        b.read()
        b.tap("$ASK.yes.first")
        assertEquals(false, b.signedIn, "with nothing caught since, the same yes signs out")
        b.crashes.none()
    }

    @Test
    fun aLoginCaughtAtTheSecondStepIsSaidAtTheFirstStepAgain() {
        val b = Bed { it.offlineSave("Bank") }
        val unsent = words(CopyKey.SIGN_OUT_UNSENT_LOST_ONE, "1")
        b.catches("a")
        b.askToSignOut()
        b.tap("$ASK.yes.first")
        assertEquals(SignOutStep.SECOND, b.step, "the bed: the second step")
        assertEquals(listOf(unsent, one), b.lines(ASK), "the second step says one login")
        b.catches("b")
        b.yesOfTheSecondStep()
        assertEquals(true, b.signedIn, "the second yes to one login does not delete two")
        assertEquals(SignOutStep.FIRST, b.step, "the first step is on show again")
        assertEquals(listOf(unsent, two), b.lines(ASK), "it says the new count")
        b.tap("$ASK.yes.first")
        b.yesOfTheSecondStep()
        assertEquals(false, b.signedIn, "with nothing caught since, the same yes signs out")
        b.crashes.none()
    }

    @Test
    fun loginsThatCannotBeReadAreSaidAsNotKnown() {
        val b = Bed()
        b.store = object : SaveQueueStore by InMemorySaveQueue(), StrictSaveQueueStore {
            override fun entriesOrThrow(): Map<String, ByteArray> = throw IllegalStateException("they cannot be read")
        }
        b.askToSignOut()
        assertEquals(listOf(unknown), b.lines(ASK))
        b.crashes.none()
    }

    @Test
    fun theLockScreenSaysThemAtBothSteps() {
        val b = Bed()
        b.catches("a")
        b.screens.actions.lock()
        b.seen()
        b.tap("lock.signOut")
        val lost = listOf(words(CopyKey.SIGN_OUT_UNSENT_UNKNOWN), one)
        assertEquals(lost, b.lines("lock.signOutAsk"), "the first step")
        b.tap("lock.signOutAsk.yes.first")
        assertEquals(SignOutStep.SECOND, b.step, "the bed: the second step")
        assertEquals(lost, b.lines("lock.signOutAsk"), "the second step")
        b.crashes.none()
    }

    @Test
    fun theSignOutOfAKeptAccountSaysThem() {
        val b = Bed { LossBed.endedLink(it) }
        b.catches("a")
        b.tap("${LossBed.WAY_OUT}.signOut")
        assertEquals(one, b.lines("${LossBed.WAY_OUT}.ask").lastOrNull())
        b.crashes.none()
    }

    /** With the switch's question not yet open, a first tap shows the line and goes no further. */
    @Test
    fun aSwitchSaysThemBeforeItGoesOn() {
        val b = Bed(FakeScene.OPENED_OTHER_INSTANCE)
        b.catches("a")
        b.seen()
        assertEquals(listOf(one), b.lines(IphoneOpenedRows.UNSENT), "before any tap")
        b.theSwitchsQuestionIsClosed()
        // The other question has stood long enough for a yes. The hold of the switch's own starts when it opens.
        b.read()
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(true, b.signedIn, "the first tap signs nobody out")
        assertEquals(listOf(one), b.lines(IphoneOpenedRows.UNSENT), "after the first tap")
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(true, b.signedIn, "nor does the second touch of a double tap: the line is still unread")
        b.crashes.none()
        val none = Bed(FakeScene.OPENED_OTHER_INSTANCE)
        none.theSwitchsQuestionIsClosed()
        none.tap(IphoneOpenedRows.SWITCH)
        assertEquals(false, none.signedIn, "with no such login, the same tap signs out")
        none.crashes.none()
    }

    private fun Bed.press(id: String): IphoneRow.Press = assertIs(all().single { it.id == id }, id)

    /** Where the switch's own tap deletes these logins, with no second question, its press is red as the yes of a question is. */
    @Test
    fun theSwitchIsRedWhereItsOwnTapDeletesThem() {
        val b = Bed(FakeScene.OPENED_OTHER_INSTANCE)
        b.catches("a")
        b.seen()
        assertEquals(listOf(one), b.lines(IphoneOpenedRows.UNSENT), "the bed: the only loss")
        assertEquals(IphonePressStyle.DANGER, b.press(IphoneOpenedRows.SWITCH).style, "the press")
        b.read()
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(false, b.signedIn, "its tap signs out, with no second question")
        b.crashes.none()
    }

    /** Over a copy that cannot be opened, the same tap deletes the copy: its press is red there too. */
    @Test
    fun theSwitchIsRedOverACopyThatCannotBeOpened() {
        val unopenable = SignOutCheck(null, false, "https://home.example", "u1", unopenableCopy = true)
        val taken = ArrayList<SignOutCheck>()
        val b = Bed(FakeScene.OPENED_OTHER_INSTANCE, over = { engine ->
            object : AppApi by engine {
                override fun signOutCheck(): SignOutCheck = unopenable
                override val links: LinksApi = object : LinksApi by engine.links {
                    override suspend fun switchInstanceConfirmed(prompt: OpenedInvite.OtherInstance, check: SignOutCheck): ServerResult {
                        taken += check
                        return ServerResult.DONE
                    }
                }
            }
        })
        assertEquals(listOf(words(CopyKey.SIGN_OUT_COPY_UNOPENABLE)), b.lines(IphoneOpenedRows.UNSENT), "the bed: the only loss")
        assertEquals(IphonePressStyle.DANGER, b.press(IphoneOpenedRows.SWITCH).style, "the press")
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(listOf(unopenable), taken, "its tap goes on with the switch, with no second question")
        b.crashes.none()
    }

    /** Where nothing is lost, or a second question with a red yes comes first, the switch's press stays neutral. */
    @Test
    fun twin_theSwitchStaysNeutralWhereItsOwnTapGivesNothingUp() {
        val none = Bed(FakeScene.OPENED_OTHER_INSTANCE)
        assertEquals(emptyList(), none.lines(IphoneOpenedRows.UNSENT), "the bed: nothing is lost")
        assertEquals(IphonePressStyle.SECOND, none.press(IphoneOpenedRows.SWITCH).style, "nothing is lost")
        none.crashes.none()
        val more = Bed(FakeScene.OPENED_OTHER_INSTANCE) { it.offlineSave("Bank") }
        more.catches("a")
        more.seen()
        assertEquals(2, more.lines(IphoneOpenedRows.UNSENT).size, "the bed: a change not sent, and a login")
        assertEquals(IphonePressStyle.SECOND, more.press(IphoneOpenedRows.SWITCH).style, "a second question comes first")
        more.tap(IphoneOpenedRows.SWITCH)
        assertEquals(SignOutStep.SECOND, more.step, "that question")
        assertEquals(IphonePressStyle.DANGER, more.press(IphoneOpenedRows.SWITCH_YES).style, "its yes")
        more.crashes.none()
    }

    @Test
    fun aScreenReaderIsSentToTheLineWhereNothingElseIsLost() {
        val b = Bed()
        b.catches("a")
        b.askToSignOut()
        val line = assertNotNull(b.all().filterIsInstance<IphoneRow.Line>().singleOrNull { it.text.shown() == one }, "the line is on show")
        assertNotNull(line.focusKey, "the focus goes to it")
        assertNotNull(line.announceKey, "a new count is said")
        b.crashes.none()
    }

    /** The sign-out of a copy stopped at a jump of the server's counter keeps the caught logins for the next sign-in, and says so. */
    @Test
    fun aStoppedCopyKeepsThemAndSaysSo() {
        val b = Bed { it.script.jumpStopsTheCopy() }
        b.catches("a")
        b.askToSignOut()
        assertEquals(true, b.m.signOutAskShown.value.check?.restoredStop, "the bed: a stopped copy")
        assertEquals(words(CopyKey.RESTORED_KEEP_SAVES), b.lines(ASK).firstOrNull(), "the question about a backup file is first")
        assertEquals(listOf(words(CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_ONE)), b.lines(ASK).filter { "autofill" in it })
        b.crashes.none()
    }

    private companion object {
        const val ASK = "vault.settings.signOutAsk"
    }
}
