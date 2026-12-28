package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What a Dismiss on the first screen takes. Only one notice says that an editor's work wasn't kept, and only one says that
 * the server didn't confirm a sign-out. Each of the two goes at its own Dismiss alone. The real engine takes every step but
 * the end of a recovery ([IphoneFirstScreenBed.aRecoveryEnds]).
 */
class IphoneFirstScreenDismissTest {
    private val editorsWork = CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT.english
    private val signOut = IphoneSentences.placeholder(IphonePlaceholder.NOTICE_SIGN_OUT_NOT_CONFIRMED).shown()

    /** The first screen after Forget this server over an open editor. */
    private suspend fun forgotten(): IphoneFirstScreenBed {
        val phone = IphoneFirstScreenBed.afterForgettingTheServerOverAnEditor()
        assertEquals(1, phone.says(editorsWork), "the bed: the notice on the editor's work")
        return phone
    }

    /** The first screen after a sign-out that the server didn't confirm. */
    private suspend fun signedOut(): IphoneFirstScreenBed {
        val phone = IphoneFirstScreenBed.afterASignOutWithoutAnAnswer()
        assertEquals(1, phone.says(signOut), "the bed: the notice of the sign-out")
        return phone
    }

    @Test
    fun aRecoverysDismissLeavesTheNoticeOnAnEditorsWork() = runBlocking<Unit> {
        val phone = forgotten()
        phone.aRecoveryEnds()
        phone.close(IphoneFirstScreenBed.RECOVERED)
        assertEquals(1, phone.says(editorsWork), "the recovery's Dismiss leaves it")
    }

    @Test
    fun theNextStartSaysAgainThatAnEditorsWorkWasNotKept() = runBlocking<Unit> {
        assertEquals(1, forgotten().nextStart().says(editorsWork), "the next start says it again")
    }

    @Test
    fun theNoticeOnAnEditorsWorkGoesAtItsOwnDismiss() = runBlocking<Unit> {
        val phone = forgotten()
        phone.dismiss(editorsWork)
        assertEquals(0, phone.says(editorsWork), "its own Dismiss takes it away")
    }

    @Test
    fun afterItsOwnDismissTheNextStartDoesNotSayThatAnEditorsWorkWasNotKept() = runBlocking<Unit> {
        val phone = forgotten()
        phone.dismiss(editorsWork)
        assertEquals(0, phone.nextStart().says(editorsWork), "the next start doesn't say it")
    }

    @Test
    fun aRecoverysDismissLeavesTheNoticeOfASignOut() = runBlocking<Unit> {
        val phone = signedOut()
        phone.aRecoveryEnds()
        phone.close(IphoneFirstScreenBed.RECOVERED)
        assertEquals(1, phone.says(signOut), "the recovery's Dismiss leaves it")
    }

    @Test
    fun theNextStartSaysAgainThatASignOutWasNotConfirmed() = runBlocking<Unit> {
        assertEquals(1, signedOut().nextStart().says(signOut), "the next start says it again")
    }

    @Test
    fun theNoticeOfASignOutGoesAtItsOwnDismiss() = runBlocking<Unit> {
        val phone = signedOut()
        phone.dismiss(signOut)
        assertEquals(0, phone.says(signOut), "its own Dismiss takes it away")
    }

    @Test
    fun afterItsOwnDismissTheNextStartDoesNotSayThatASignOutWasNotConfirmed() = runBlocking<Unit> {
        val phone = signedOut()
        phone.dismiss(signOut)
        assertEquals(0, phone.nextStart().says(signOut), "the next start doesn't say it")
    }
}
