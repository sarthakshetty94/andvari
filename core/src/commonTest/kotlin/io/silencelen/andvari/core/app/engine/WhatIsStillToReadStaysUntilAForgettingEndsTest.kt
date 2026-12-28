package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * andvari may still have something to tell the person about an account: that an editor's work wasn't kept, or that a rule of
 * the server removed a copy with changes in it. A forgetting takes that with its end, not before. Where the phone refuses the
 * end's first step, the account stays on the phone, and the person can still read it.
 */
class WhatIsStillToReadStaysUntilAForgettingEndsTest {
    private val crypto = createCryptoProvider()
    private val steps = HeldWipeSteps(crypto)

    /** The two questions over an account that is signed in, each counting the one change that waits. */
    private val questions = listOf<APhoneThatForgets.() -> (suspend () -> PlainResult)>(
        { forgettingTheServer(unsent = 1) }, { forgettingAfterAnUnansweredDeletion(unsent = 1) },
    )

    /**
     * [question] gets its yes on a phone where [before] happened. The copy goes, and the phone then refuses the mark that the
     * forgetting begins with, so the account stays, locked. The server answers again after that.
     */
    private suspend fun stoppedOnceTheCopyHadGone(
        question: APhoneThatForgets.() -> (suspend () -> PlainResult), before: suspend APhoneThatForgets.() -> Unit,
    ): APhoneThatForgets {
        val p = APhoneThatForgets(steps, failing = true)
        p.withALoginThatWaits()
        p.before()
        val yes = p.question()
        p.refuses = { it == SessionKeeper.OWN_ENDS_KEY }
        assertEquals(PlainResult.NOT_ALL_REMOVED, yes(), "rig: the phone couldn't write that the forgetting begins")
        assertEquals(AppPhase.LOCKED, p.app.snapshot.phase, "rig: the account stays, locked")
        assertTrue(p.files.caches.isEmpty(), "rig: the copy had gone")
        p.refuses = { false }
        p.server.down = false
        return p
    }

    /** An editor of a new item is open, with work that isn't saved. */
    private fun APhoneThatForgets.opensAnEditor() {
        val c = assertNotNull(app.content, "rig: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
    }

    /** A lock, and the person opens the vault again, while the server gives no answer. */
    private suspend fun APhoneThatForgets.opensAgainWithNoServer() {
        app.lock()
        assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), steps.strong), "rig: unlocked")
    }

    private fun APhoneThatForgets.saysOnceThatTheEditorsWorkWasNotKept() {
        val lines = assertNotNull(app.content, "rig: the vault is open").state.lockCut.map { it.line }
        assertEquals(listOf(CopyKey.LOCK_CUT_NEW_ITEM.english), lines, "nothing says that what the person had typed wasn't kept")
    }

    /** An editor with unsaved work was open at the yes. The person reads at the next opening that its work wasn't kept. */
    @Test fun theNextOpeningSaysThatAnOpenEditorsWorkWasNotKept() = runBlocking<Unit> {
        for (question in questions) {
            val p = stoppedOnceTheCopyHadGone(question) { opensAnEditor() }
            p.comesBack()
            p.saysOnceThatTheEditorsWorkWasNotKept()
        }
    }

    /** An earlier lock closed the editor, and the person hadn't read the line about it when they said yes. */
    @Test fun aLineThatThePersonHadNotReadIsStillSaid() = runBlocking<Unit> {
        for (question in questions) {
            val p = stoppedOnceTheCopyHadGone(question) {
                opensAnEditor()
                opensAgainWithNoServer()
            }
            p.comesBack()
            p.saysOnceThatTheEditorsWorkWasNotKept()
        }
    }

    /** A rule of the server had removed an earlier copy from this phone, and the person hadn't closed the notice about it. */
    @Test fun theNoticeOfARemovalStillStands() = runBlocking<Unit> {
        for (question in questions) {
            val p = stoppedOnceTheCopyHadGone(question) {
                state.set(PolicyWipeMarks.NOTICES_KEY, "${server.instance.origin}|${userId()}|2|0|0|0|0|0|0|0")
                opensAgainWithNoServer()
                assertEquals(2, assertNotNull(app.snapshot.policyWipe, "rig: the notice stands").notSent)
            }
            assertEquals(2, p.app.snapshot.policyWipe?.notSent, "the notice says how many changes the removal lost")
        }
    }

    /** The phone refuses nothing, and lines that the person hasn't read lie at rest. They stop no forgetting, and go with it. */
    @Test fun linesNotReadStopNoForgetting() = runBlocking<Unit> {
        for (serverToo in listOf(true, false)) {
            val e = RestoredStopRig.env(crypto)
            e.copyAtRest()
            e.app.lock()
            val (origin, userId) = e.account()
            val lines = e.records.record(ItemCacheNames.keptPrefix(crypto, origin, userId) + ContentStores.UNSHOWN_LINES)
            assertTrue(lines.write(byteArrayOf(1)), "rig: lines not yet read lie at rest")
            val answer = if (serverToo) {
                val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)), "rig: the server can be forgotten")
                e.app.instance.forgetServerConfirmed(check)
            } else {
                e.app.accountSettingsPart.setDeletionOutcomeUnknown(origin, userId, true)
                e.app.forgetAfterUnknownDeletion(assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands"))
            }
            assertEquals(PlainResult.DONE, answer, "the forgetting is made")
            assertNull(e.app.keeper.session, "the phone no longer has the account")
            assertNull(lines.read(), "the lines go with it")
        }
    }
}
