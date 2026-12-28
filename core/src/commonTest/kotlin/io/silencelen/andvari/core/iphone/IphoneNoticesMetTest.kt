package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.engine.EditorDropRig
import io.silencelen.andvari.core.app.engine.EditorLineOverTheDeletionNoticeRig
import io.silencelen.andvari.core.app.engine.unlockAgain
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Which notices the list names as ones for VoiceOver to meet ([IphoneRowList.meets]), and with which presses: on the first
 * screen, on the lock screen and in the open vault. What the app does with them is RowVoiceOverTarget's part.
 */
class IphoneNoticesMetTest {
    private val editorsWork = CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT.english
    private val signOut = IphoneSentences.placeholder(IphonePlaceholder.NOTICE_SIGN_OUT_NOT_CONFIRMED).shown()

    /** The list names a row for VoiceOver to meet ([meet]), and names it with the press [pressed], which went. */
    private fun assertMet(meet: IphoneMeet?, pressed: String) {
        assertNotNull(meet, "VoiceOver has to meet it")
        assertTrue(pressed in meet.presses, "it stands in the place of $pressed, not only of ${meet.presses}")
    }

    private fun IphoneFirstScreenBed.meet(row: String): IphoneMeet? = list().meets.singleOrNull { it.row == row }

    /** The iPhone over the made-up engine on [scene], which [says] its notices. */
    private class Bed(scene: FakeScene, says: FakeAppApi.() -> Unit) {
        private val b = RowsBed(scene)

        init {
            now(says)
        }

        /** The engine has something else to say. */
        fun now(says: FakeAppApi.() -> Unit) {
            b.api.fake.says()
            b.api.fake.publish()
            b.m.onSnapshot(b.api.snapshot)
        }

        private fun rows(): List<IphoneRow> = b.all(b.screens.rows)

        /** How the list names [row], which stands on the page; null where it doesn't name it. */
        fun meet(row: String): IphoneMeet? {
            assertEquals(1, rows().count { it.id == row }, "the bed: $row")
            return b.screens.rows.meets.singleOrNull { it.row == row }
        }

        /** The press whose id starts with [id], as it is drawn now. */
        fun drawn(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(rows().singleOrNull { it.id.startsWith(id) }, "the bed: $id")

        /** Presses the press whose id starts with [id], more than a second after it was drawn; answers its whole id. */
        fun press(id: String): String {
            val press = drawn(id)
            b.now += 2_000
            press.tap.press(emptyMap())
            b.m.onSnapshot(b.api.snapshot)
            assertEquals(0, rows().count { it.id == press.id }, "the bed: $id went")
            b.crashes.none()
            return press.id
        }
    }

    // ---- the first screen ----

    @Test
    fun onceTheNoticeOnAnEditorsWorkIsClosedTheDeletionsHasToBeMet() = runBlocking<Unit> {
        val phone = IphoneFirstScreenBed(EditorLineOverTheDeletionNoticeRig().bed().e)
        phone.close(editorsWork)
        assertMet(phone.meet("firstRun.accountDeleted"), "firstRun.editorNotKept.dismiss")
    }

    @Test
    fun onceTheNoticeOfASignOutIsClosedTheDeletionsHasToBeMet() = runBlocking<Unit> {
        val phone = IphoneFirstScreenBed(EditorLineOverTheDeletionNoticeRig().signOutNotConfirmedOverTheNotice().e)
        phone.close(signOut)
        assertMet(phone.meet("firstRun.accountDeleted"), "firstRun.notice.dismiss")
    }

    @Test
    fun onceTheNoticeOnAnEditorsWorkIsClosedTheOneOfASignOutHasToBeMet() {
        val phone = Bed(FakeScene.FIRST_RUN) { entryFlow.reset(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, editorNotKept = true) }
        assertMet(phone.also { it.press("firstRun.editorNotKept.dismiss") }.meet("firstRun.notice"), "firstRun.editorNotKept.dismiss")
    }

    /** Two notices can be drawn in the same place, one after the other, over the same Close. */
    @Test
    fun theNoticeOfASignOutHasToBeMetWhereItTakesAnothersPlace() {
        val phone = Bed(FakeScene.FIRST_RUN) { entryFlow.reset(FirstRunNotice.SIGNED_OUT_BY_SERVER) }
        assertNull(phone.meet("firstRun.notice"), "the bed: the first one isn't one to meet")
        phone.now { entryFlow.reset(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED) }
        assertMet(phone.meet("firstRun.notice"), "firstRun.notice.dismiss")
    }

    /** As above, with a touch on that Close after the engine has the new notice and before the app reads the list again. */
    @Test
    fun theNoticeOfASignOutHasToBeMetThoughATouchCameFirst() {
        val phone = Bed(FakeScene.FIRST_RUN) { entryFlow.reset(FirstRunNotice.SIGNED_OUT_BY_SERVER) }
        val close = phone.drawn("firstRun.notice.dismiss")
        phone.now { entryFlow.reset(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED) }
        close.tap.press(emptyMap())
        assertMet(phone.meet("firstRun.notice"), "firstRun.notice.dismiss")
    }

    @Test
    fun onceANoticeAboveEveryScreenIsClosedTheOneOnAnEditorsWorkHasToBeMet() {
        val phone = Bed(FakeScene.FIRST_RUN) {
            entryFlow.reset(null, editorNotKept = true)
            script.policyCopyRemoved(1)
        }
        val closed = phone.press("frame.policyWipe.dismiss.")
        assertMet(phone.meet("firstRun.editorNotKept"), closed)
    }

    /** The opposite: as a notice comes, the list names none, and VoiceOver stays where it is. */
    @Test
    fun aNoticeThatComesLeavesTheOthersAsTheyAre() = runBlocking<Unit> {
        val phone = IphoneFirstScreenBed(EditorLineOverTheDeletionNoticeRig().bed().e)
        phone.list()
        phone.aRecoveryEnds()
        assertEquals(1, phone.says(IphoneFirstScreenBed.RECOVERED), "the bed: another notice came")
        assertEquals(emptyList(), phone.list().meets.map { it.row })
    }

    // ---- the lock screen ----

    /** The lock screen with the notice about a deleted account, and [more]. */
    private fun lockScreen(more: FakeAppApi.() -> Unit = {}) = Bed(FakeScene.LOCKED) {
        more()
        script.accountDeletedAtStart("bo@example.com", 1, 0, false)
    }

    @Test
    fun onTheLockScreenTheDeletionsHasToBeMetOnceTheOneOfASignOutIsClosed() {
        val phone = lockScreen { script.signOutNotConfirmedOnLockScreen() }
        val closed = phone.press("lock.signOutNotConfirmed.dismiss")
        assertMet(phone.meet("lock.accountDeleted"), closed)
    }

    @Test
    fun onTheLockScreenTheOneOfASignOutHasToBeMetOnceTheNoticeAboveItIsClosed() {
        val phone = lockScreen {
            script.signOutNotConfirmedOnLockScreen()
            script.policyCopyRemoved(1)
        }
        val closed = phone.press("frame.policyWipe.dismiss.")
        assertMet(phone.meet("lock.signOutNotConfirmed"), closed)
    }

    @Test
    fun onTheLockScreenTheDeletionsHasToBeMetOnceTheNoticeAboveItIsClosed() {
        val phone = lockScreen { script.policyCopyRemoved(1) }
        val closed = phone.press("frame.policyWipe.dismiss.")
        assertMet(phone.meet("lock.accountDeleted"), closed)
    }

    /** With no notice left, VoiceOver has to meet the first line there: here the account's and the server's. */
    @Test
    fun onceTheLastNoticeOfTheLockScreenIsClosedTheNamingLinesHaveToBeMet() {
        val phone = lockScreen()
        val closed = phone.press("lock.accountDeleted.dismiss")
        assertMet(phone.meet("lock.naming"), closed)
    }

    /** As above, where the line of the session's end stands first. */
    @Test
    fun onceTheLastNoticeOfTheLockScreenIsClosedTheEndsLineHasToBeMet() {
        val phone = lockScreen { script.sessionEndedByServer() }
        val closed = phone.press("lock.accountDeleted.dismiss")
        assertMet(phone.meet("lock.end"), closed)
    }

    /** As above, where the line of a deletion without an answer stands first, above the press that offers to forget it. */
    @Test
    fun onceTheLastNoticeOfTheLockScreenIsClosedTheUnansweredDeletionsLineHasToBeMet() {
        val phone = lockScreen { script.deletionOutcomeUnknown = true }
        val closed = phone.press("lock.accountDeleted.dismiss")
        assertMet(phone.meet("lock.deletion"), closed)
    }

    /** The opposite: VoiceOver goes to the question's own line then. */
    @Test
    fun aQuestionThatOpensLeavesTheNoticeAsItIs() {
        val phone = lockScreen { script.deletionOutcomeUnknown = true }
        phone.press("lock.deletionForget.offer")
        assertNull(phone.meet("lock.accountDeleted"))
    }

    // ---- the open vault's own notice ----

    private val lostAtRest = CopyKey.EDITOR_LOST_AT_REST.english
    private val itemGone = CopyKey.ITEM_GONE_EDITOR_NOT_KEPT.english

    /** The iPhone over the vault that [api] has open, and the vault's own notice on it. */
    private class Vault(private val api: AppApi) {
        private var now = 60_000L
        private val crashes = Crashes()
        private val m = model(api, crashes, { now })
        private val screens = IphoneScreens(m, crashes.scope, {})

        private fun list(): IphoneRowList {
            m.onSnapshot(api.snapshot)
            return screens.rows
        }

        private fun notice(): List<IphoneRow> = list().rows.filter { it.id.startsWith("${IphoneVaultRows.CONTENT_NOTICE}.") }

        /** The notice's first line, which says [words]. */
        private fun line(words: String): IphoneRow.Line {
            val line = assertIs<IphoneRow.Line>(notice().firstOrNull(), "the bed: the vault's own notice")
            assertEquals(words, line.text.shown(), "the bed: what it says")
            return line
        }

        /** How the list names the notice that says [words], which stands. */
        fun meet(words: String): IphoneMeet? {
            val row = line(words).id
            return list().meets.singleOrNull { it.row == row }
        }

        /** The person reads the notice that says [words] and closes it; answers its Close's id. */
        fun close(words: String): String {
            line(words)
            now += 2_000
            val close = assertIs<IphoneRow.Press>(notice().last(), "the bed: its Close")
            close.tap.press(emptyMap())
            assertEquals(0, notice().filterIsInstance<IphoneRow.Line>().count { it.text.shown() == words }, "the bed: it went")
            crashes.none()
            return close.id
        }

        /** [ms] later. */
        fun later(ms: Long) {
            now += ms
        }
    }

    /** The vault says that an editor's work was lost as the app ended. */
    private suspend fun EditorDropRig.vault(): Vault {
        open()
        editingBank(addFile = false, removeFile = false)
        restart()
        unlockAgain()
        return Vault(app)
    }

    @Test
    fun onceTheVaultsOwnNoticeIsClosedTheNextOneHasToBeMet() = EditorDropRig.bounded {
        val w = EditorDropRig()
        val phone = w.vault()
        w.editingBank(addFile = false, removeFile = false).content.editorItemGone()
        val closed = phone.close(lostAtRest)
        assertMet(phone.meet(itemGone), closed)
    }

    /** VoiceOver can still be on its way from the Close that went. */
    @Test
    fun theVaultsNextNoticeHasToBeMetThoughItComesAMomentLater() = EditorDropRig.bounded {
        val w = EditorDropRig()
        val phone = w.vault()
        val editor = w.editingBank(addFile = false, removeFile = false)
        val closed = phone.close(lostAtRest)
        phone.later(500)
        editor.content.editorItemGone()
        assertMet(phone.meet(itemGone), closed)
    }

    /** The next one can also take the notice's place by itself, with VoiceOver on the Close that goes. */
    @Test
    fun theVaultsNextNoticeHasToBeMetWhereItTakesTheOthersPlaceByItself() {
        val b = LossBed { it.offlineSave("Bank") }
        val close = b.screens.rows.rows.single { it.id.startsWith("${IphoneVaultRows.CONTENT_NOTICE}.") && it.id.endsWith(".close") }.id
        b.engine.offlineSave("Shop")
        b.seen()
        assertEquals(0, b.all().count { it.id == close }, "the bed: that Close went")
        assertMet(b.screens.rows.meets.singleOrNull(), close)
        b.crashes.none()
    }

    /** The list gives its Close for its line. */
    @Test
    fun theLinesOfTheVaultsOwnNoticeStandForItsClose() {
        val list = LossBed { it.offlineSave("Bank") }.screens.rows
        val notice = list.rows.map { it.id }.filter { it.startsWith("${IphoneVaultRows.CONTENT_NOTICE}.") }
        assertEquals(2, notice.size, "the bed: a line and its Close")
        assertEquals(notice.last(), list.closes[notice.first()])
    }

    /** The opposite: a notice that comes later, where none stood, leaves VoiceOver where it is. */
    @Test
    fun theVaultsNoticeThatComesByItselfDoesNotHaveToBeMet() = EditorDropRig.bounded {
        val w = EditorDropRig()
        val phone = w.vault()
        val editor = w.editingBank(addFile = false, removeFile = false)
        phone.close(lostAtRest)
        phone.later(2_000)
        editor.content.editorItemGone()
        assertNull(phone.meet(itemGone))
    }
}
