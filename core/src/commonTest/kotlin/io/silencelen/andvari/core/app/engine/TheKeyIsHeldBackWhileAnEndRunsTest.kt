package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.bed
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.onShow
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.pinnedThere
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.Question
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.catches
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.crypto
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.serverTakesTheDeletion
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.shop
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * While an account's end runs, the key that autofill seals to is held back from before the end's first write: autofill
 * refuses a login caught meanwhile, and the person sees that at the site. (One that read the key before can still file its
 * login: [AnEndCutShortTakesOnlyTheLoginsItsQuestionCountedTest].) Where the end doesn't happen and the account stays
 * signed in, its key is published again: at once while the app runs, and at the vault's next opening where the app stopped.
 * The end of one account never touches the key of another, nor the hold of a deletion that is still on its way.
 */
class TheKeyIsHeldBackWhileAnEndRunsTest {

    /** Autofill tries to catch a login at every write that the yes makes to the device's stores, from the first to the last. */
    private suspend fun caughtAtEveryWrite(q: Question) {
        val e = q.e
        assertNotNull(e.queue.publication(), "rig: the account's key is published while the question stands")
        val asked = q.ask()
        assertEquals(1, q.caughtLogins(asked), "rig: the question counts the login that waits")
        val answers = LinkedHashMap<String, SaveQueued>()
        e.stop.at = { key, _ ->
            answers["write ${answers.size + 1} ($key)"] = ContentCapture.queue(e.queue, crypto, shop, "caught@example.com", "since", e.instance.now)
            false
        }
        assertEquals(q.done, q.yes(asked), "rig: the yes is taken")
        assertTrue(answers.size > 2, "rig: the yes made ${answers.size} writes, too few to tell")
        val taken = answers.filterValues { it != SaveQueued.NO_ACCOUNT }
        assertEquals(emptyMap(), taken, "autofill refuses the login where it was typed: nothing is filed for an account that goes; what it answered, by write")
        assertEquals(emptySet(), q.waiting(), "nothing waits for the account that went")
    }

    @Test fun signingOut() = runBlocking<Unit> { caughtAtEveryWrite(TheVeryEntriesRig.signingOut()) }

    @Test fun forgettingTheServer() = runBlocking<Unit> { caughtAtEveryWrite(TheVeryEntriesRig.forgettingTheServer()) }

    @Test fun removingAnAccountHeldAsItsServersOperator() = runBlocking<Unit> { caughtAtEveryWrite(TheVeryEntriesRig.removingAHeldOperatorAccount()) }

    // ---- guards: the account stays, and so does its key ----

    @Test fun aSignOutThatCantBeWrittenDownLeavesTheKeyPublished() = runBlocking<Unit> {
        val q = TheVeryEntriesRig.signingOut()
        val e = q.e
        val published = assertNotNull(e.queue.publication(), "rig: the account's key is published while the question stands")
        val asked = q.ask()
        e.stop.at = { key, _ -> if (key == SessionKeeper.OWN_ENDS_KEY) throw IllegalStateException("the phone's store takes no write") else false }
        runCatching { q.yes(asked) }
        assertFalse(e.stop.stopped, "rig: the app runs on")
        assertNotNull(e.app.keeper.session, "rig: the sign-out can't begin, and the account stays signed in")
        assertContentEquals(published, e.queue.publication(), "its key is published")
        val later = e.catches("later")
        assertEquals(setOf(q.counted, later), q.waiting(), "autofill takes the next login, and the one that waited is still there")
    }

    @Test fun aForgettingCutBeforeItsFirstMarkLeavesTheKeyToTheNextOpening() = runBlocking<Unit> {
        val q = TheVeryEntriesRig.forgettingTheServer()
        val e = q.e
        val asked = q.ask()
        e.stop.at = { _, _ -> true }
        runCatching { q.yes(asked) }
        assertTrue(e.stop.stopped, "rig: the process ended at the first write, which wasn't made")
        runCatching { e.app.close() }
        val next = RestoredStopRig.env(crypto, from = e)
        assertNotNull(next.app.keeper.session, "rig: the account stays signed in")
        next.unlock()
        next.app.returnedToForeground()
        assertEquals(setOf(q.counted), q.waiting(), "the login that waited is still there")
        val later = ContentCapture.queue(e.queue, crypto, shop, "caught@example.com", "later", e.instance.now)
        assertEquals(SaveQueued.QUEUED, later, "the account's key is published again at that opening: autofill takes the next login")
        assertEquals(2, q.waiting().size, "and it waits beside the other one")
    }

    // ---- guards: another account, and a deletion on its way ----

    @Test fun forgettingTheServerAtTheNewAddressLeavesTheOpenAccountsKeyPublished() = runBlocking<Unit> {
        val q = TheVeryEntriesRig.forgettingTheServerAtTheNewAddress()
        val e = q.e
        val published = assertNotNull(e.queue.publication(), "rig: the open account's key is published")
        val asked = q.ask()
        val answers = ArrayList<SaveQueued>()
        e.stop.at = { _, _ ->
            answers += ContentCapture.queue(e.queue, crypto, shop, "caught@example.com", "since", e.instance.now)
            false
        }
        assertEquals(q.done, q.yes(asked), "rig: the yes is taken")
        assertEquals(setOf(SaveQueued.QUEUED), answers.toSet(), "autofill goes on taking logins for the open account, at every write")
        assertContentEquals(published, e.queue.publication(), "its key is still published")
    }

    @Test fun aDeletionOnItsWayKeepsItsHoldWhileAnotherServerIsForgotten() = runBlocking<Unit> {
        val b = bed()
        b.pinnedThere()
        val e = b.e
        e.serverTakesTheDeletion()
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "rig: the page opens")
        val screen = assertNotNull(e.app.snapshot.account?.deletion, "rig: the page is on show")
        assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        var other: PlainResult? = null
        var published: ByteArray? = byteArrayOf(1)
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            other = e.app.instance.forgetServerAtNewAddressConfirmed(assertNotNull(e.app.instance.forgetServerAtNewAddressCheck(b.onShow())))
            assertEquals(ActionResult.Ok, assertNotNull(e.app.content, "rig: the vault is open").readSaveQueue(), "rig: the content read the queue")
            published = e.queue.publication()
        }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "rig: the account is deleted")
        assertEquals(PlainResult.DONE, other, "rig: the other server was forgotten while the deletion was on its way")
        assertNull(published, "the account's key stays held back until the deletion ends")
        assertNull(e.queue.publication(), "and isn't published after it")
    }
}
