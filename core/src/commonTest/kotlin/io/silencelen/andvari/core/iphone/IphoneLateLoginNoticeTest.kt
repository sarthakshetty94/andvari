package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.engine.EditorLineOverTheDeletionNoticeRig
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A login that autofill caught after the yes goes with the deleted account, and only the deletion's notice says so. Only
 * that notice's own Dismiss takes it away. Until then, every start of the app says it again. The real engine takes every
 * step but the end of a recovery ([IphoneFirstScreenBed.aRecoveryEnds]).
 */
class IphoneLateLoginNoticeTest {
    private val late = CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE.english
    private val editorsWork = CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT.english

    /** The first screen with the deletion's notice, and above it the one on an editor's work that wasn't kept. */
    private suspend fun phone(): IphoneFirstScreenBed {
        val phone = IphoneFirstScreenBed(EditorLineOverTheDeletionNoticeRig().bed().e)
        assertEquals(1, phone.says(late), "the bed: the deletion's notice")
        return phone
    }

    @Test
    fun aRecoverysDismissLeavesIt() = runBlocking<Unit> {
        val phone = phone()
        phone.aRecoveryEnds()
        phone.close(IphoneFirstScreenBed.RECOVERED)
        assertEquals(1, phone.says(late), "the recovery's Dismiss leaves it")
    }

    @Test
    fun theDismissOfTheNoticeOnAnEditorsWorkTakesThatOneAlone() = runBlocking<Unit> {
        val phone = phone()
        phone.dismiss(editorsWork)
        assertEquals(0 to 1, phone.says(editorsWork) to phone.says(late), "that notice goes, and this one stays")
    }

    @Test
    fun theNextStartSaysItAgain() = runBlocking<Unit> {
        assertEquals(1, phone().nextStart().says(late), "the next start says it again")
    }

    @Test
    fun itGoesAtItsOwnDismiss() = runBlocking<Unit> {
        val phone = phone()
        phone.dismiss(late)
        assertEquals(0, phone.says(late), "its own Dismiss takes it away")
    }

    @Test
    fun afterItsOwnDismissTheNextStartDoesNotSayIt() = runBlocking<Unit> {
        val phone = phone()
        phone.dismiss(late)
        assertEquals(0, phone.nextStart().says(late), "the next start doesn't say it")
    }

    /** As the notice above goes, this one moves up to where the finger is. */
    @Test
    fun twoQuickTouchesOnTheNoticeAboveLeaveIt() = runBlocking<Unit> {
        val phone = phone()
        phone.aRecoveryEnds()
        phone.closeWithTwoTouches(IphoneFirstScreenBed.RECOVERED)
        assertEquals(1, phone.says(late), "it still stands after both touches")
    }
}
