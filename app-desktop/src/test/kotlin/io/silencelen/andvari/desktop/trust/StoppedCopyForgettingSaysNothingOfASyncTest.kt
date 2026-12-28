package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Forgetting an account whose deletion got no answer, over a copy stopped at a jump of the server's change counter. Such a
 * copy may hold saves that the server no longer has, and the second step asks about a backup file for them: it counts the
 * changes that wait, and says nothing of a sync where none does.
 */
class StoppedCopyForgettingSaysNothingOfASyncTest {
    private class At(val api: FakeDesktopAppApi, val m: TrustModel) {
        val check: ForgetUnknownDeletion get() = assertNotNull(m.forgetUnknownCheck(), "bed: the forgetting is offered")
    }

    private val cancel = UiText.of(CopyKey.CANCEL).shown()
    private val forget = UiText.ph(Placeholder.FORGET_UNKNOWN_CONFIRM).shown()
    private val backup = UiText.ph(Placeholder.EXPORT_BACKUP).shown()

    private fun said(line: CopyLine?): String = UiText.of(assertNotNull(line, "bed: the shared code has this line")).shown()

    /** The deletion got no answer, and the copy, open here with [kept] vaults under Recently removed, stopped. */
    private fun stopped(changeWaits: Boolean = false, kept: Int? = 0): At {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "bed: open")
        if (changeWaits) {
            val c = assertNotNull(api.fakeContent, "bed: the vault is open")
            c.setOffline(true)
            val saved = runBlocking { c.saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), null) }
            assertEquals(ActionResult.Ok, saved, "bed: the change is kept here")
        }
        api.script.heldCopiesAtForget(kept)
        api.script.deletionOutcomeUnknown = true
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        return At(api, m).also { assertTrue(it.check.restoredStop, "bed: the copy is stopped") }
    }

    /** The lines of the second step, top to bottom, with its buttons. */
    private fun At.secondStep(): List<String> {
        val shown = check
        m.askToForgetAfterUnknownDeletion(shown)
        assertSame(shown, m.forgetUnknownAsked.value, "bed: the second step is on show")
        val d = RestoreTestKit.Drawn { ForgetUnknownDeletionOffer(m, api.snapshot) }
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    @Test
    fun whereNoChangeWaitsTheStepSaysNothingOfASync() {
        val a = stopped()
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT, a.check.unsentLine.key, "bed: no change waits")
        assertEquals(listOf(said(a.check.restoredLine), backup, said(a.check.confirmLine), cancel, forget), a.secondStep())
    }

    @Test
    fun whereOnlyKeptVaultsGoTheStepSaysNothingOfASyncEither() {
        val a = stopped(kept = 2)
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT_KEPT, a.check.unsentLine.key, "bed: no change waits, and vaults are kept")
        assertEquals(listOf(said(a.check.restoredLine), backup, said(a.check.confirmLine), said(a.check.heldLine), cancel, forget), a.secondStep())
    }

    @Test
    fun aChangeThatWaitsIsStillCounted() {
        val a = stopped(changeWaits = true)
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ONE_UNSENT, a.check.unsentLine.key, "bed: one change waits")
        assertEquals(listOf(said(a.check.restoredLine), backup, said(a.check.confirmLine), said(a.check.unsentLine), cancel, forget), a.secondStep())
    }

    @Test
    fun lockedTheStepStillSaysThatThisComputerCannotTell() {
        val a = stopped()
        a.m.lockNow()
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase, "bed: locked")
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_UNSENT_CANNOT_TELL, a.check.unsentLine.key, "bed: it cannot tell")
        assertEquals(listOf(said(a.check.restoredLine), said(a.check.confirmLine), said(a.check.unsentLine), cancel, forget), a.secondStep())
    }
}
