package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.engine.ADeletionsPlanRig.Companion.FAMILY
import io.silencelen.andvari.core.app.engine.ADeletionsPlanRig.Companion.FAMILY_IS_SHARED
import io.silencelen.andvari.core.app.engine.ADeletionsPlanRig.Companion.GARDEN
import io.silencelen.andvari.core.app.engine.ADeletionsPlanRig.Companion.TRAVEL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The yes of Delete account stands for the vaults its page named: those that go with the account and those the account
 * leaves. The server's plan is read again at the yes and before every retry. Where its vaults aren't those any more, nothing
 * more is sent, the page says what holds now, and the yes answers STALE (BLOCKED where something stands in the way). The
 * request names the page's vaults too. Where the server says that it found others, the app asks again and sends nothing more.
 */
class EngineDeletionNamedVaultsTest {
    private val crypto = createCryptoProvider()

    private suspend fun rig(): ADeletionsPlanRig = ADeletionsPlanRig.make(crypto)

    @Test fun aVaultNamedAsLeftThatGoesNowIsAskedAgain() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY))
        val screen = b.open()
        assertEquals(1 to 1, b.counts(), "rig: the page names one vault that goes and one that is left")
        b.serverSays(goes = listOf(b.own, FAMILY))
        assertEquals(DeletionResult.STALE, b.yes(screen), "the page named this vault among those left")
        assertEquals(0, b.requests(), "nothing was sent")
        assertEquals(2 to 0, b.counts(), "the page names it among those that go now")
        assertEquals(DeletionResult.DONE, b.yes(b.page()), "the yes to that page deletes")
        assertEquals(1, b.requests(), "with one request")
    }

    @Test fun aVaultOfItsOwnThePageDidNotNameIsAskedAgain() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own))
        val screen = b.open()
        b.serverSays(goes = listOf(b.own, TRAVEL))
        assertEquals(DeletionResult.STALE, b.yes(screen), "the page did not name the second vault")
        assertEquals(0, b.requests(), "nothing was sent")
        assertEquals(2 to 0, b.counts(), "the page names two vaults that go now")
    }

    @Test fun aVaultNamedAsGoingThatIsLeftNowIsAskedAgain() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own, FAMILY))
        val screen = b.open()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY))
        assertEquals(DeletionResult.STALE, b.yes(screen), "the page named this vault among those that go")
        assertEquals(0, b.requests(), "nothing was sent")
        assertEquals(1 to 1, b.counts(), "the page names it among those left now")
    }

    @Test fun aSharedVaultJoinedSinceThePageOpenedIsAskedAgain() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own))
        val screen = b.open()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY))
        assertEquals(DeletionResult.STALE, b.yes(screen), "the page did not name the vault the account leaves now")
        assertEquals(0, b.requests(), "nothing was sent")
        assertEquals(1 to 1, b.counts(), "the page names it now")
    }

    /** The server wants a leave for a vault that its list of the vaults left doesn't name. */
    @Test fun aLeaveForAVaultThatNoListNamesIsAskedAgain() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY), leaves = listOf(FAMILY))
        val screen = b.open()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY), leaves = listOf(FAMILY, GARDEN))
        assertEquals(DeletionResult.STALE, b.yes(screen), "the page did not name the vault that the account would leave with this request")
        assertEquals(0, b.requests(), "nothing was sent")
        assertEquals(1 to 2, b.counts(), "the page names it among those left now")
        assertEquals(DeletionResult.DONE, b.yes(b.page()), "the yes to that page deletes")
        assertEquals(listOf(FAMILY, GARDEN), b.named("leftVaults"), "and its request names that vault too")
    }

    // ---- as many vaults as the page named, and not the same ones ----

    /** The page names [goes] and [left]; at the yes the server's plan has as many of each, and other ones. */
    private suspend fun askedAgainThoughAsMany(goes: (String) -> List<String>, left: List<String>, goesNow: (String) -> List<String>, leftNow: List<String>) {
        val b = rig()
        b.serverSays(goes = goes(b.own), left = left)
        val screen = b.open()
        b.serverSays(goes = goesNow(b.own), left = leftNow)
        assertEquals(DeletionResult.STALE, b.yes(screen), "the page named other vaults")
        assertEquals(0, b.requests(), "nothing was sent")
        assertEquals(DeletionResult.DONE, b.yes(b.page()), "the yes to the page as it stands now deletes")
        assertEquals(goesNow(b.own).sorted() to leftNow, b.named("deletedVaults") to b.named("leftVaults"), "that yes stands for the vaults of the plan now")
    }

    @Test fun anotherVaultGoesInTheNamedOnesPlace() = runBlocking<Unit> {
        askedAgainThoughAsMany(goes = { listOf(it, TRAVEL) }, left = listOf(FAMILY), goesNow = { listOf(it, GARDEN) }, leftNow = listOf(FAMILY))
    }

    @Test fun anotherVaultIsLeftInTheNamedOnesPlace() = runBlocking<Unit> {
        askedAgainThoughAsMany(goes = { listOf(it) }, left = listOf(FAMILY), goesNow = { listOf(it) }, leftNow = listOf(GARDEN))
    }

    @Test fun aVaultThatGoesAndOneThatIsLeftChangePlaces() = runBlocking<Unit> {
        askedAgainThoughAsMany(goes = { listOf(it, TRAVEL) }, left = listOf(FAMILY), goesNow = { listOf(it, FAMILY) }, leftNow = listOf(TRAVEL))
    }

    @Test fun aPlanThatChangedBeforeARetryIsAskedAgain() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own))
        val screen = b.open()
        val server = b.e.server
        // The first request goes with the plan the page named, and a vault's history has moved on. Before the retry reads
        // the plan again, the account holds one vault more.
        b.refuses(409, "account_delete_log_stale", listOf(FAMILY))
        server.during[WireRoute.ACCOUNT_DELETE] = {
            server.during[WireRoute.ACCOUNT_DELETE_PREVIEW] = {
                b.serverSays(goes = listOf(b.own, TRAVEL))
                b.deletes()
            }
        }
        assertEquals(DeletionResult.STALE, b.yes(screen), "the retry read a plan the page did not name")
        assertEquals(1, b.requests(), "only the first request went")
        assertEquals(2 to 0, b.counts(), "the page names both vaults now")
    }

    @Test fun thePageSaysWhatTheYesReadWhereNoLaterReadIsAnswered() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY))
        val screen = b.open()
        val server = b.e.server
        server.during[WireRoute.ACCOUNT_DELETE_PREVIEW] = {
            b.serverSays(goes = listOf(b.own, FAMILY))
            server.during[WireRoute.ACCOUNT_DELETE_PREVIEW] = {
                server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
        }
        assertEquals(DeletionResult.STALE, b.yes(screen), "the page still named this vault among those left")
        assertEquals(2 to 0, b.counts(), "the page says what the yes read")
    }

    @Test fun aYesThatSentNothingGivesTheAccountsKeyBack() = runBlocking<Unit> {
        val b = rig()
        val (origin, user) = b.e.account()
        b.serverSays(goes = listOf(b.own))
        val screen = b.open()
        b.serverSays(goes = listOf(b.own, TRAVEL))
        assertEquals(DeletionResult.STALE, b.yes(screen), "the page named no second vault")
        assertFalse(b.e.app.stores.keyBarred(OriginCanon.canonicalOrigin(origin), user), "the account's key may be published again")
    }

    @Test fun whatStandsInTheWayIsSaidWhereTheVaultsChangedToo() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY))
        val screen = b.open()
        b.serverSays(goes = listOf(b.own), blockers = FAMILY_IS_SHARED)
        assertEquals(DeletionResult.BLOCKED, b.yes(screen), "the account owns a vault that others hold")
        assertEquals(0, b.requests(), "nothing was sent")
        assertEquals(1, b.plan().blockers.size, "the page says what stands in the way")
    }

    @Test fun theSameVaultsInAnotherOrderAreTheSamePlan() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own, TRAVEL), left = listOf(FAMILY, GARDEN))
        val screen = b.open()
        b.serverSays(goes = listOf(TRAVEL, b.own), left = listOf(GARDEN, FAMILY))
        assertEquals(DeletionResult.DONE, b.yes(screen), "the page named these vaults")
        assertEquals(1, b.requests(), "one request went")
    }

    /** What the server wants signed for a vault may change. Which vaults go and stay doesn't. */
    @Test fun aLeaveMoreForAVaultThatThePageNamedIsTheSamePlan() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY))
        val screen = b.open()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY), leaves = listOf(FAMILY))
        assertEquals(DeletionResult.DONE, b.yes(screen), "the page named this vault")
        assertEquals(1, b.requests(), "one request went")
    }

    @Test fun anUnchangedPlanIsSentOnce() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY))
        val screen = b.open()
        assertEquals(DeletionResult.DONE, b.yes(screen), "the plan is the one the page named")
        assertEquals(1, b.requests(), "one request went")
    }

    // ---- what the server is told, and what it answers ----

    @Test fun theRequestNamesBothListsSorted() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(TRAVEL, b.own), left = listOf(GARDEN, FAMILY))
        assertEquals(DeletionResult.DONE, b.yes(b.open()))
        assertEquals(listOf(b.own, TRAVEL).sorted(), b.named("deletedVaults"), "the vaults that go, sorted")
        assertEquals(listOf(FAMILY, GARDEN), b.named("leftVaults"), "and those the account leaves")
    }

    @Test fun aVaultMadeWhileTheRequestIsOutIsAskedAgain() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own))
        val screen = b.open()
        b.refuses(409, "account_delete_vaults_changed", listOf(TRAVEL))
        b.e.server.during[WireRoute.ACCOUNT_DELETE] = { b.serverSays(goes = listOf(b.own, TRAVEL)) }
        assertEquals(DeletionResult.STALE, b.yes(screen), "the server found a vault that the page did not name")
        assertEquals(1, b.requests(), "it is not asked to delete again")
        assertEquals(2 to 0, b.counts(), "the page names both vaults now")
    }

    @Test fun theServersRefusalAsksAgainAlsoWhereThePlanReadsAsThePageNamedIt() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY))
        val screen = b.open()
        b.refuses(409, "account_delete_vaults_changed", listOf(TRAVEL))
        assertEquals(DeletionResult.STALE, b.yes(screen), "the server found other vaults than the page named")
        assertEquals(1, b.requests(), "the app sends nothing again by itself")
        assertEquals(1 to 1, b.counts(), "the page names what the plan reads now")
        b.deletes()
        assertEquals(DeletionResult.DONE, b.yes(b.page()), "the yes to that page deletes")
        assertEquals(2, b.requests(), "with a request of its own")
    }

    @Test fun afterThatRefusalThePlanIsReadOnceMore() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own))
        val screen = b.open()
        b.refuses(409, "account_delete_vaults_changed", listOf(TRAVEL))
        val before = b.plansRead()
        b.yes(screen)
        assertEquals(2, b.plansRead() - before, "the plan is read before the request and once after its refusal")
    }

    @Test fun aRefusalWithNoPlanAfterItSendsNothingMore() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own))
        val screen = b.open()
        val server = b.e.server
        b.refuses(409, "account_delete_vaults_changed", listOf(TRAVEL))
        server.during[WireRoute.ACCOUNT_DELETE] = {
            server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        }
        assertEquals(DeletionResult.UNREACHABLE, b.yes(screen), "nothing was deleted, and the plan can't be read now")
        assertEquals(1, b.requests(), "nothing goes again")
        b.deletes()
        b.serverSays(goes = listOf(b.own, TRAVEL))
        assertEquals(DeletionResult.STALE, b.yes(b.page()), "the next yes reads the plan again: it names a vault more than the page")
        assertEquals(1, b.requests(), "nothing was sent for it")
        assertEquals(2 to 0, b.counts(), "the page names both vaults now")
    }

    @Test fun aRefusalWhereSomethingStandsInTheWayNowSaysSo() = runBlocking<Unit> {
        val b = rig()
        b.serverSays(goes = listOf(b.own), left = listOf(FAMILY))
        val screen = b.open()
        b.refuses(409, "account_delete_vaults_changed", listOf(FAMILY))
        b.e.server.during[WireRoute.ACCOUNT_DELETE] = { b.serverSays(goes = listOf(b.own), blockers = FAMILY_IS_SHARED) }
        assertEquals(DeletionResult.BLOCKED, b.yes(screen), "the account owns a vault now that others hold")
        assertEquals(1, b.requests(), "nothing goes again")
        assertEquals(1, b.plan().blockers.size, "the page says what stands in the way")
    }
}
