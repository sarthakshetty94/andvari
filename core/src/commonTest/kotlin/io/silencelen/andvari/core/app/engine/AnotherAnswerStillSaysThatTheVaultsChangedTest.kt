package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.engine.ADeletionsPlanRig.Companion.FAMILY
import io.silencelen.andvari.core.app.engine.ADeletionsPlanRig.Companion.FAMILY_IS_SHARED
import io.silencelen.andvari.core.app.engine.ADeletionsPlanRig.Companion.TRAVEL
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Delete account is refused because it needs a two-step code, or because something stands in the way. The page then reads the
 * server's plan again. Where nothing stands in the way by that plan, and it takes other vaults than the page named, the answer
 * says that the question changed.
 */
class AnotherAnswerStillSaysThatTheVaultsChangedTest {
    private val crypto = createCryptoProvider()

    /** The page names the personal vault alone. At the yes the plan reads [atTheYes], and at the page's next read [after]. */
    private suspend fun answered(atTheYes: ADeletionsPlanRig.() -> Unit, after: ADeletionsPlanRig.() -> Unit): Pair<ADeletionsPlanRig, DeletionResult> {
        val b = ADeletionsPlanRig.make(crypto)
        b.serverSays(goes = listOf(b.own))
        val screen = b.open()
        val during = b.e.server.during
        during[WireRoute.ACCOUNT_DELETE_PREVIEW] = {
            b.atTheYes()
            during[WireRoute.ACCOUNT_DELETE_PREVIEW] = { b.after() }
        }
        return b to b.yes(screen)
    }

    @Test fun aCodeIsNeeded() = runBlocking<Unit> {
        val (b, answer) = answered({ serverSays(goes = listOf(own), code = true) }, { serverSays(goes = listOf(own, TRAVEL), code = true) })
        assertEquals(DeletionResult.STALE, answer, "the page names a second vault now, and the answer doesn't say so")
        assertEquals(0, b.requests(), "nothing was sent")
        assertEquals(2 to 0, b.counts(), "the page names both vaults")
        assertTrue(b.plan().codeNeeded, "and asks for the code")
    }

    @Test fun theServerAsksForTheCode() = runBlocking<Unit> {
        val (b, answer) = answered({ refuses(400, "totp_code_required") }, { serverSays(goes = listOf(own, TRAVEL), code = true) })
        assertEquals(1, b.requests(), "rig: one request went, and the server asked for a code")
        assertEquals(DeletionResult.STALE, answer, "the page names a second vault now, and the answer only asks for the code")
        assertEquals(2 to 0, b.counts(), "the page names both vaults")
        assertTrue(b.plan().codeNeeded, "and asks for the code")
    }

    @Test fun whatStoodInTheWayIsGone() = runBlocking<Unit> {
        val (b, answer) = answered({ serverSays(goes = listOf(own), blockers = FAMILY_IS_SHARED) }, { serverSays(goes = listOf(own, FAMILY)) })
        assertEquals(DeletionResult.STALE, answer, "nothing stands in the way now, and the page names a second vault")
        assertEquals(0, b.requests(), "nothing was sent")
        assertEquals(2 to 0, b.counts(), "the page names both vaults")
    }

    @Test fun forTheSameVaultsTheCodeIsAskedFor() = runBlocking<Unit> {
        val (b, answer) = answered({ serverSays(goes = listOf(own), code = true) }, {})
        assertEquals(DeletionResult.CODE_NEEDED, answer)
        assertTrue(b.plan().codeNeeded, "the page asks for the code")
        assertEquals(DeletionResult.DONE, b.yes(b.page(), code = "123456"), "the next yes, with a code, deletes")
    }

    @Test fun whatStillStandsInTheWayIsSaid() = runBlocking<Unit> {
        val (b, answer) = answered({ serverSays(goes = listOf(own), blockers = FAMILY_IS_SHARED) }, { serverSays(goes = listOf(own, TRAVEL), blockers = FAMILY_IS_SHARED) })
        assertEquals(DeletionResult.BLOCKED, answer)
        assertEquals(1, b.plan().blockers.size, "the page says what stands in the way")
    }
}
