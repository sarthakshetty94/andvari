package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.confirmingTheEarlierAccount
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.crypto
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.heldCard
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.hold
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.kept
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.serverTakesTheDeletion
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A yes that deletes the vaults kept under Recently removed holds for the very vaults its question counted, not for how
 * many they are. A sync between the question and the yes can bring one of them back to the account and take another one
 * away: the number reads the same, and the vault kept now is another one. The yes is refused, nothing is deleted, and the
 * question is put again as a new one, whose yes is taken.
 */
class AYesTakesOnlyTheKeptVaultsItsQuestionCountedTest {

    /**
     * One question and its yes, over a device that keeps the vault "kept-1". [store]: works on the place where it is kept,
     * and [keptNow] reads that place. [refused] and [done]: what the yes answers.
     */
    private class Question(
        val e: Env?,
        val ask: suspend () -> Any,
        val heldCopies: (Any) -> Int?,
        val yes: suspend (Any) -> Any?,
        val refused: Any,
        val done: Any,
        val store: ((VaultCache) -> Unit) -> Unit,
        val keptNow: () -> List<String>,
    )

    private suspend fun anotherVaultTookItsPlace(q: Question) {
        val asked = q.ask()
        assertEquals(1, q.heldCopies(asked), "rig: the question counts the vault that is kept")
        assertSame(asked, q.ask(), "rig: while nothing changes, the question on show stands")
        q.store {
            it.removeHeld("kept-1")
            it.putHeld(kept("kept-2"))
        }
        assertEquals(listOf("kept-2"), q.keptNow(), "rig: one vault is kept, and it is another one")
        assertEquals(q.refused, q.yes(asked), "the yes was given for a vault that is kept no more: it takes no other")
        assertEquals(listOf("kept-2"), q.keptNow(), "the vault that is kept now stays")
        val again = q.ask()
        assertNotSame(asked, again, "the question is put again as a new one")
        assertEquals(1, q.heldCopies(again), "it counts the vault that is kept now")
        assertEquals(q.done, q.yes(again), "a yes to that question is taken")
        assertEquals(emptyList(), q.keptNow(), "and takes the vault that it counted")
    }

    // ---- the vault open, with its copy at rest ----

    /** The vault open with its copy at rest, which keeps "kept-1" under Recently removed. */
    private suspend fun open(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        assertNotNull(e.files.caches[e.cacheName()], "rig: the copy at rest").putHeld(kept("kept-1"))
        return e
    }

    private fun over(e: Env, ask: suspend () -> Any, heldCopies: (Any) -> Int?, yes: suspend (Any) -> Any?, refused: Any, done: Any): Question {
        val name = e.cacheName()
        return Question(
            e, ask, heldCopies, yes, refused, done,
            store = { it(assertNotNull(e.files.caches[name], "rig: the copy at rest")) },
            keptNow = { e.files.caches[name]?.heldVaults()?.map { it.vault.vaultId }.orEmpty() },
        )
    }

    private fun signingOutOver(e: Env): Question = over(
        e, { assertNotNull(e.app.signOutCheck(), "rig: signed in") }, { (it as SignOutCheck).heldCopies },
        { e.app.signOutConfirmed(it as SignOutCheck) }, PlainResult.UNSENT_NOT_CONFIRMED, PlainResult.DONE,
    )

    private fun forgettingTheServerOver(e: Env): Question = over(
        e, { assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance, "rig: the server on show")), "rig: it can be forgotten") },
        { (it as ForgetServerCheck).heldCopies }, { e.app.instance.forgetServerConfirmed(it as ForgetServerCheck) }, PlainResult.STALE, PlainResult.DONE,
    )

    private fun forgettingAfterADeletionWithNoAnswerOver(e: Env): Question {
        val (origin, userId) = e.account()
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(origin, userId, true)
        return over(
            e, { assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands") },
            { (it as ForgetUnknownDeletion).heldCopies }, { e.app.forgetAfterUnknownDeletion(it as ForgetUnknownDeletion) }, PlainResult.STALE, PlainResult.DONE,
        )
    }

    @Test fun signingOut() = runBlocking<Unit> { anotherVaultTookItsPlace(signingOutOver(open())) }

    @Test fun forgettingTheServer() = runBlocking<Unit> { anotherVaultTookItsPlace(forgettingTheServerOver(open())) }

    @Test fun forgettingTheAccountAfterADeletionWithNoAnswer() = runBlocking<Unit> { anotherVaultTookItsPlace(forgettingAfterADeletionWithNoAnswerOver(open())) }

    @Test fun deletingTheAccount() = runBlocking<Unit> {
        val e = open()
        e.serverTakesTheDeletion()
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "rig: the page opens")
        var yeses = 0
        anotherVaultTookItsPlace(
            over(
                e, { assertNotNull(e.app.snapshot.account?.deletion, "rig: the page is on show") }, { (it as DeletionScreen).heldCopies },
                { page ->
                    e.app.settings.deleteAccount(page as DeletionScreen, EMAIL, STRONG, null).also {
                        if (++yeses == 1) assertFalse(e.server.sent.any { r -> r.route == WireRoute.ACCOUNT_DELETE }, "nothing was sent: the account stands")
                    }
                },
                DeletionResult.STALE, DeletionResult.DONE,
            ),
        )
    }

    @Test fun switchingToAnotherServersInvitation() = runBlocking<Unit> {
        val w = TheVeryEntriesRig.invited()
        val (origin, userId) = w.account()
        val name = EngineVault.cacheName(w.app, origin, userId)
        assertNotNull(w.files.caches[name], "rig: the copy at rest").putHeld(kept("kept-1"))
        anotherVaultTookItsPlace(
            Question(
                null, { assertNotNull(w.app.signOutCheck(), "rig: signed in") }, { (it as SignOutCheck).heldCopies },
                { w.app.links.switchInstanceConfirmed(w.invitation(), it as SignOutCheck) }, ServerResult.UNSENT_NOT_CONFIRMED, ServerResult.DONE,
                store = { it(assertNotNull(w.files.caches[name], "rig: the copy at rest")) },
                keptNow = { w.files.caches[name]?.heldVaults()?.map { it.vault.vaultId }.orEmpty() },
            ),
        )
    }

    // ---- no copy at rest: the store that keeps such vaults by itself ----

    private fun overTheStore(
        e: Env, of: Pair<String, String>, ask: suspend () -> Any, heldCopies: (Any) -> Int?, yes: suspend (Any) -> Any?, refused: Any, done: Any,
    ): Question = Question(
        e, ask, heldCopies, yes, refused, done,
        store = { work ->
            assertNotNull(
                EngineHeldStore.using(e.app, of.first, of.second, make = true) {
                    work(it)
                    true
                },
                "rig: the store of kept vaults opens",
            )
        },
        keptNow = { EngineHeldStore.records(e.app, of.first, of.second).map { it.vault.vaultId } },
    )

    @Test fun forgettingAnEarlierAccount() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val earlier = e.confirmingTheEarlierAccount { origin, userId ->
            assertNotNull(EngineHeldStore.using(e.app, origin, userId, make = true) { it.putHeld(kept("kept-1")); true }, "rig: the store of kept vaults opens")
        }
        anotherVaultTookItsPlace(
            overTheStore(
                e, earlier, { assertNotNull(e.app.snapshot.earlierAccount, "rig: the confirmation is on show") }, { (it as EarlierAccountKnown).heldCopies },
                { e.app.entry.forgetEarlierAccount(it as EarlierAccountKnown) }, ForgetEarlierResult.NOT_CONFIRMED, ForgetEarlierResult.FORGOTTEN,
            ),
        )
    }

    /** The account isn't open here, so its card can't tell how many vaults are kept. It says so, and its yes takes what is there. */
    @Test fun removingAnAccountHeldAsItsServersOperatorTakesWhatIsKept() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).also { it.consent.on = false }
        e.signUp()
        val (origin, userId) = e.account()
        EngineHeldStore.using(e.app, origin, userId, make = true) { it.putHeld(kept("kept-1")) }
        e.hold()
        val card: HeldOperatorAccount = e.heldCard()
        assertEquals(io.silencelen.andvari.core.app.CopyKey.OPERATOR_HELD_REMOVE_HELD_UNKNOWN, card.heldLine?.key, "the card says that it can't tell")
        EngineHeldStore.using(e.app, origin, userId, make = true) { s -> s.putHeld(kept("kept-2")); assertEquals(2, s.heldVaults().size, "rig: two are kept") }
        assertEquals(PlainResult.DONE, e.app.entry.removeHeldOperatorAccount(card), "a yes to that card holds for whatever is kept")
        assertEquals(emptyList(), EngineHeldStore.records(e.app, origin, userId).map { it.vault.vaultId }, "and takes it")
    }

    // ---- the yes waits for a run of the server's rule ----

    /** Another vault is kept beside the first one while a run of the policy's removal holds the yes back. */
    private suspend fun anotherVaultIsKeptWhileTheYesWaits(q: Question) = coroutineScope {
        val e = assertNotNull(q.e)
        val asked = q.ask()
        assertEquals(1, q.heldCopies(asked), "rig: the question counts the vault that is kept")
        val gate = CompletableDeferred<Unit>()
        val run = launch(Dispatchers.Unconfined) { e.app.policyWipe.lock.hold { gate.await() } }
        assertTrue(e.app.policyWipe.lock.held, "rig: a run is under way")
        val answer = async(Dispatchers.Unconfined) { q.yes(asked) }
        q.store { it.putHeld(kept("kept-2")) }
        val answeredDuringTheRun = answer.isCompleted
        gate.complete(Unit)
        run.join()
        assertEquals(q.refused, answer.await(), "the run kept one vault more than the question counted: the yes doesn't cover it")
        assertFalse(answeredDuringTheRun, "the yes waits as long as the run holds the lock, also where the answer is a refusal")
        assertEquals(listOf("kept-1", "kept-2"), q.keptNow().sorted(), "both vaults stay")
        val again = q.ask()
        assertEquals(2, q.heldCopies(again), "the question is put again, and counts both")
        assertEquals(q.done, q.yes(again), "a yes to that question is taken")
        assertEquals(emptyList(), q.keptNow(), "and takes both")
    }

    @Test fun forgettingTheServerWaitsForARunAndReadsAgain() = runBlocking<Unit> { anotherVaultIsKeptWhileTheYesWaits(forgettingTheServerOver(open())) }

    @Test fun forgettingAfterADeletionWithNoAnswerWaitsForARunAndReadsAgain() = runBlocking<Unit> {
        anotherVaultIsKeptWhileTheYesWaits(forgettingAfterADeletionWithNoAnswerOver(open()))
    }

    // ---- by the server's own answers ----

    /** The server takes "Family" away with no reason that this device can check, serves it again, and takes "Work" away. */
    @Test fun aSyncBringsOneVaultBackAndTakesAnother() = runBlocking<Unit> {
        val k = HeldWipeSteps(crypto)
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        val c = assertNotNull(d.app.content, "rig: the vault is open")
        suspend fun shared(name: String): String {
            assertEquals(VaultActionResult.DONE, d.app.vaults.createVault(name), "rig: the vault is made")
            val id = d.home.logs.keys.last()
            assertEquals(ActionResult.Ok, c.saveLogin(null, k.login("inside$name"), id))
            return id
        }
        val family = shared("Family")
        val work = shared("Work")
        val copy = assertNotNull(d.files.caches[k.account(d).let { (origin, userId) -> k.copyName(d, origin, userId) }], "rig: the copy at rest")
        d.home.gone[family] = "removed"
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(listOf(family), EngineHeldStore.takenAway(copy), "rig: Family is kept here, taken away")
        val asked = assertNotNull(d.app.signOutCheck(), "rig: signed in")
        assertEquals(1, asked.heldCopies, "rig: the question counts it")
        d.home.gone.remove(family)
        d.home.gone[work] = "removed"
        repeat(3) { assertEquals(ActionResult.Ok, c.syncQuietly()) }
        assertEquals(listOf(work), EngineHeldStore.takenAway(copy), "rig: Family is back, and Work is taken away")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, d.app.signOutConfirmed(asked), "the yes was given for Family: it takes no other vault")
        assertEquals(listOf(work), EngineHeldStore.takenAway(copy), "Work is still kept here")
        assertNotNull(d.app.keeper.session, "and the account stays signed in")
        val again = assertNotNull(d.app.signOutCheck())
        assertNotSame(asked, again, "the question is put again as a new one")
        assertEquals(said(asked), said(again), "rig: it says what the first one said, so nothing but the vault itself refused the yes")
        assertEquals(PlainResult.DONE, d.app.signOutConfirmed(again), "a yes to that question is taken")
    }

    /** Everything that a sign-out's question says or is drawn by. */
    private fun said(c: SignOutCheck): List<Any?> = listOf(
        c.unsentChanges, c.canSendFirst, c.restoredStop, c.unopenableCopy, c.unlockTriesAgain, c.heldCopies, c.vaultOpen, c.caughtLogins, c.caughtKept, c.queuedPasskeys, c.untold,
    )

    // ---- guard ----

    @Test fun aYesToAQuestionWhoseVaultsAreTheSameIsTaken() = runBlocking<Unit> {
        val q = signingOutOver(open())
        val asked = q.ask()
        assertEquals(1, q.heldCopies(asked), "rig: the question counts the vault that is kept")
        assertEquals(q.done, q.yes(asked), "the vault is the one that the question counted")
        assertEquals(emptyList(), q.keptNow(), "it goes with the sign-out")
    }
}
