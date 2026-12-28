package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Delete account stops because the server's plan can't be read. The line says that nothing was deleted this time, since the
 * request wasn't sent, or the server refused it. Where the request may have arrived, and nobody can tell what became of it, the
 * line doesn't say that.
 */
class ADeletionSaysThatNothingWasDeletedOnlyWhereItKnowsTest {
    private val crypto = createCryptoProvider()
    private val nothing = "DELETION_NOTHING_DELETED"
    private val noAnswer: WireResult<String> = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)

    /** The page stands on the server's plan; then the server answers as [then] sets it, and the person says yes. */
    private suspend fun answered(then: ADeletionsPlanRig.() -> Unit): Pair<ADeletionsPlanRig, DeletionResult> {
        val b = ADeletionsPlanRig.make(crypto)
        b.serverSays(goes = listOf(b.own))
        val screen = b.open()
        b.then()
        return b to b.yes(screen)
    }

    /** While the next request to delete is out, the server's plan can't be read any more. */
    private fun ADeletionsPlanRig.noPlanAfterTheRequest() {
        e.server.during[WireRoute.ACCOUNT_DELETE] = { e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = noAnswer }
    }

    @Test fun thePlanCantBeReadAtTheYes() = runBlocking<Unit> {
        val (b, answer) = answered { e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = noAnswer }
        assertEquals(nothing, answer.sentence?.name, "no request went, and the line doesn't say that nothing was deleted")
        assertEquals(0, b.requests(), "nothing was sent")
    }

    @Test fun thePlanCantBeReadBeforeTheRetry() = runBlocking<Unit> {
        val (b, answer) = answered { refuses(409, "account_delete_log_stale", listOf(own)); noPlanAfterTheRequest() }
        assertEquals(1, b.requests(), "rig: the server refused one request")
        assertEquals(nothing, answer.sentence?.name, "the server refused the request, and the line doesn't say that nothing was deleted")
    }

    @Test fun thePlanCantBeReadAfterTheServerFoundOtherVaults() = runBlocking<Unit> {
        val (b, answer) = answered { refuses(409, "account_delete_vaults_changed", listOf(own)); noPlanAfterTheRequest() }
        assertEquals(1, b.requests(), "rig: the server refused one request")
        assertEquals(nothing, answer.sentence?.name, "the server found other vaults, and the line doesn't say that nothing was deleted")
    }

    /** What became of the request isn't known: the page keeps that, and the line doesn't say that nothing was deleted. */
    private suspend fun notKnown(then: ADeletionsPlanRig.() -> Unit) {
        val (b, answer) = answered(then)
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, answer)
        assertNotEquals(nothing, answer.sentence?.name, "the request may have arrived, and the line says that nothing was deleted")
        assertTrue(b.page().outcomeUnknown, "the page keeps that the outcome isn't known")
    }

    @Test fun theRequestGotNoAnswer() = runBlocking<Unit> { notKnown { e.server.override[WireRoute.ACCOUNT_DELETE] = noAnswer } }

    @Test fun theServerAnsweredWithAFault() = runBlocking<Unit> { notKnown { refuses(503, "unavailable") } }

    @Test fun theProofsChallengeGotNoAnswer() = runBlocking<Unit> { notKnown { e.server.override[WireRoute.ACCOUNT_CHALLENGE] = noAnswer } }
}
