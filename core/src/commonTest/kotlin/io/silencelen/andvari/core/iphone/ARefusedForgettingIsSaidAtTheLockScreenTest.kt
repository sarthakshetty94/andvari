package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * This iPhone refused to remove something that a forgetting takes, asked with the vault open: nothing is forgotten, and the
 * vault is locked. The screen it was asked on is gone, so the lock screen says it.
 */
class ARefusedForgettingIsSaidAtTheLockScreenTest {
    private class Bed {
        val crashes = Crashes()
        val api: FakeAppApi = fake(FakeScene.VAULTS)
        var t = 5_000L
        val m = model(api, crashes, clock = { t })
        val actions = IphoneScreens(m, crashes.scope, {}).actions

        init {
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "rig: the vault is open")
            api.script.forgettingRefused = true
        }

        /** The time that a question has to stand before its yes counts. */
        fun theQuestionStoodLongEnough() {
            t += IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
        }

        fun theLockScreenSaysIt() {
            m.onSnapshot(api.snapshot)
            crashes.none()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "rig: the forgetting that stopped left the vault locked")
            assertEquals(CopyKey.FORGET_NOT_ALL_REMOVED, m.saidOn(api.snapshot)?.words?.key, "the lock screen doesn't say that the forgetting stopped")
        }
    }

    @Test
    fun forgettingTheServer() {
        val b = Bed()
        b.actions.openSettings()
        assertTrue(b.m.settingsOnShow(), "rig: the page that offers it")
        b.m.askToForgetServer(assertNotNull(b.api.snapshot.instance, "rig: the server of the open vault"))
        val asked = assertNotNull(b.m.forgetServerAsked.value, "rig: the question is on show")
        b.theQuestionStoodLongEnough()
        assertNotNull(b.m.forgetServerAnswering(asked) {}, "rig: the yes was taken")
        b.theLockScreenSaysIt()
    }

    @Test
    fun forgettingTheAccountThatADeletionGotNoAnswerFor() {
        val b = Bed()
        b.api.script.deletionOutcomeUnknown = true
        b.m.askToForgetUnknownDeletion()
        val asked = assertNotNull(b.m.forgetUnknownAsked.value, "rig: the question is on show")
        b.theQuestionStoodLongEnough()
        assertNotNull(b.m.forgetUnknownAnswering(asked) {}, "rig: the yes was taken")
        b.theLockScreenSaysIt()
    }
}
