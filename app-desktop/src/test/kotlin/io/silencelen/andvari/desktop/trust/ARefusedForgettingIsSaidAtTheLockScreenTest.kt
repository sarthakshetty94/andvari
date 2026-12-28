package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * This computer refused to remove something that a forgetting takes, asked with the vault open: nothing is forgotten, and
 * the vault is locked. The screen it was asked on is gone, so the lock screen says it.
 */
class ARefusedForgettingIsSaidAtTheLockScreenTest {
    private fun openVault(): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "rig: the vault is open")
        api.script.forgettingRefused = true
        return api to m
    }

    private fun theLockScreenSaysIt(api: FakeDesktopAppApi, m: TrustModel) {
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "rig: the forgetting that stopped left the vault locked")
        val line = UiText.of(CopyKey.FORGET_NOT_ALL_REMOVED).shown()
        assertEquals(line, m.saidOn(api.snapshot)?.text?.shown(), "the lock screen doesn't say that the forgetting stopped")
    }

    @Test
    fun forgettingTheServer() {
        val (api, m) = openVault()
        val here = assertNotNull(api.snapshot.instance, "rig: the server of the open vault")
        val check = assertNotNull(m.forgetCheck(here), "rig: the question is on show")
        if (check.needsConfirmation) m.forgetServerConfirmed(check) else m.forgetServer(here)
        theLockScreenSaysIt(api, m)
    }

    @Test
    fun forgettingTheAccountThatADeletionGotNoAnswerFor() {
        val (api, m) = openVault()
        api.script.deletionOutcomeUnknown = true
        val check = assertNotNull(m.forgetUnknownCheck(), "rig: the forgetting is offered")
        m.askToForgetAfterUnknownDeletion(check)
        assertNotNull(m.forgetAfterUnknownDeletion(check), "rig: the question is on show")
        theLockScreenSaysIt(api, m)
    }
}
