package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The page of Delete account goes while the request is out: andvari locks, or the server ends the session. Then the server
 * refuses the request, or no answer comes. Some refusals prove that nothing was deleted, and the answer says so. The others
 * don't prove it: an earlier copy of the same request may have deleted the account. There, as where no answer came, the
 * answer says that the outcome isn't known, and the lock screen on show says it at once.
 */
class ADeletionWhosePageWentMeanwhileTest {
    private val crypto = createCryptoProvider()

    private val provesNothing = listOf(
        401 to "unauthorized", 403 to "reauth_failed", 404 to "not_found", 410 to "gone", 426 to "upgrade_required",
        429 to "rate_limited", 400 to "bad_leaves", 400 to "not_a_known_code",
    )

    private val nothingWasDeleted = listOf(
        409 to "account_delete_blocked", 409 to "account_delete_log_stale", 409 to "account_delete_vaults_changed",
        400 to "at_ahead", 400 to "totp_code_required", 400 to "bad_totp_code", 400 to "confirm_email_mismatch",
    )

    /** The person says yes, [meanwhile] happens while the request is out, and the server refuses the request. */
    private suspend fun refusedAfter(status: Int, code: String, meanwhile: suspend Env.() -> Unit): Pair<Env, DeletionResult> {
        val b = ADeletionsPlanRig.make(crypto)
        b.serverSays(goes = listOf(b.own))
        val screen = b.open()
        b.refuses(status, code)
        b.e.server.during[WireRoute.ACCOUNT_DELETE] = { b.e.meanwhile() }
        val answer = b.yes(screen)
        assertEquals(1, b.requests(), "rig: one request went")
        return b.e to answer
    }

    /** On the lock screen the person forgets the server, and says yes to the question. */
    private suspend fun Env.forgetsTheServer() {
        val question = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance)), "rig: the lock screen asks first")
        assertEquals(PlainResult.DONE, app.instance.forgetServerConfirmed(question), "rig: the server is forgotten")
    }

    private fun Env.lockScreenSaysNotKnown(): Boolean = assertNotNull(app.snapshot.locked, "rig: the lock screen stands").deletionOutcomeUnknown

    @Test fun theServerSignedThisDeviceOut() = runBlocking<Unit> {
        val (e, answer) = refusedAfter(401, "unauthorized") { app.keeper.endedByServer(account().first) }
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, answer, "nobody can tell whether the account was deleted, and the answer claims to know")
        assertTrue(e.lockScreenSaysNotKnown(), "the lock screen doesn't say that the outcome isn't known")
    }

    @Test fun thePersonLocked() = runBlocking<Unit> {
        val (e, answer) = refusedAfter(429, "rate_limited") { app.lock() }
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, answer, "the refusal doesn't prove that nothing was deleted, and the answer claims to know")
        assertTrue(e.lockScreenSaysNotKnown(), "the lock screen doesn't say that the outcome isn't known")
        e.unlock()
        val (o, u) = e.account()
        e.app.readAccountKeys(o, u)
        e.app.lock()
        assertFalse(e.lockScreenSaysNotKnown(), "the server answered that the account is there, and the lock screen still says that the outcome isn't known")
    }

    @Test fun thePersonLockedAndUnlockedAgain() = runBlocking<Unit> {
        val wrong = provesNothing.mapNotNull { (status, code) ->
            val (_, answer) = refusedAfter(status, code) { app.lock(); unlock() }
            "$status $code: $answer".takeIf { answer != DeletionResult.OUTCOME_UNKNOWN }
        }
        assertEquals(emptyList(), wrong, "these refusals don't prove that nothing was deleted, and the answers claim to know")
    }

    @Test fun noAnswerCameAndThePersonLocked() = runBlocking<Unit> {
        val b = ADeletionsPlanRig.make(crypto)
        b.serverSays(goes = listOf(b.own))
        val screen = b.open()
        b.e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        b.e.server.during[WireRoute.ACCOUNT_DELETE] = { b.e.app.lock() }
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, b.yes(screen), "rig: nobody can tell what became of the request")
        assertTrue(b.e.lockScreenSaysNotKnown(), "the lock screen on show doesn't say that the outcome isn't known")
    }

    @Test fun theServerWasForgottenHere() = runBlocking<Unit> {
        val (e, answer) = refusedAfter(401, "unauthorized") { app.lock(); forgetsTheServer() }
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, answer, "nobody can tell whether the account was deleted, and the answer claims to know")
        assertEquals(emptyList(), e.state.keys().filter { it.startsWith(EngineAccountSettings.OUTCOME_UNKNOWN_KEY) }, "a record of the account stays after its server was forgotten")
    }

    @Test fun theAnswerSaysThatNothingWasDeletedWhereTheRefusalProvesIt() = runBlocking<Unit> {
        val wrong = nothingWasDeleted.mapNotNull { (status, code) ->
            val (e, answer) = refusedAfter(status, code) { app.lock() }
            "$status $code: $answer".takeIf { answer != DeletionResult.STALE || e.lockScreenSaysNotKnown() }
        }
        assertEquals(emptyList(), wrong, "these refusals prove that nothing was deleted, and andvari doesn't go by them")
    }
}
