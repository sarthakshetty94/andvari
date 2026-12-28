package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Where the phone refuses a removal, a forgetting stops there and says so ([PlainResult.NOT_ALL_REMOVED],
 * [ForgetEarlierResult.NOT_ALL_REMOVED]). The account stays on the phone, locked where its vault was open, and nothing of it is
 * sent while it's locked. What still waits is sent once the person opens the vault again; or they say yes again.
 */
class ARefusedForgettingLeavesTheAccountOnThePhoneTest {
    private val crypto = createCryptoProvider()
    private val steps = HeldWipeSteps(crypto)

    /** The two questions over an account that is signed in, each counting the one change that waits. */
    private val questions = listOf<APhoneThatForgets.() -> (suspend () -> PlainResult)>(
        { forgettingTheServer(unsent = 1) }, { forgettingAfterAnUnansweredDeletion(unsent = 1) },
    )

    /** The phone still has the account of [userId], locked, and still knows its server. */
    private fun APhoneThatForgets.hasItLocked(userId: String) {
        assertEquals(AppPhase.LOCKED, app.snapshot.phase, "the vault is locked")
        assertEquals(userId, app.keeper.session?.userId, "the phone still has the account")
        assertNotNull(PinStore(state).get(server.instance.origin), "the phone still knows the server")
    }

    /** Nothing goes after the first refused removal, nor by that yes once more, and nothing is sent until the person opens the vault. */
    @Test fun whatStillWaitsIsSentOnceThePersonOpensTheVaultAgain() = runBlocking<Unit> {
        for (question in questions) {
            val p = APhoneThatForgets(steps, failing = true)
            p.withARemovalThatWaits()
            val alice = p.userId()
            val yes = p.question()
            p.refuses = { p.isOfASignedChange(it) }
            assertEquals(PlainResult.NOT_ALL_REMOVED, yes(), "the phone couldn't remove everything")
            p.hasItLocked(alice)
            assertEquals(2, p.signedChangesOf(alice).size, "the change still waits, with the list that names it")
            assertTrue(p.files.caches.isNotEmpty(), "the copy stays")
            p.refuses = { false }
            assertEquals(PlainResult.STALE, yes(), "the yes that the phone refused was taken again, with no question put again")
            p.hasItLocked(alice)
            assertEquals(2, p.signedChangesOf(alice).size, "the change still waits")
            p.startsAgain()
            p.hasItLocked(alice)
            assertFalse(p.carolWasRemoved(), "a change was sent while the vault was locked")
            p.comesBack()
            assertTrue(p.carolWasRemoved(), "the server holds the change that still waited")
        }
    }

    /** The phone is full, and neither its records nor the copy can be changed: what waits is still there, and is sent later. */
    @Test fun aPhoneThatRefusesEveryChangeKeepsWhatWaits() = runBlocking<Unit> {
        for (question in questions) {
            val p = APhoneThatForgets(steps, failing = true)
            val change = p.withALoginThatWaits()
            val alice = p.userId()
            val yes = p.question()
            p.refuses = { true }
            p.files.failDelete = true
            assertEquals(PlainResult.NOT_ALL_REMOVED, yes(), "the phone couldn't remove everything")
            p.hasItLocked(alice)
            p.refuses = { false }
            p.files.failDelete = false
            p.server.down = false
            p.comesBack()
            assertTrue(change in p.server.taken, "the server holds the login that still waited")
        }
    }

    /**
     * What waits has gone, and the phone then refuses the mark that a forgetting begins with: the session isn't ended, and what
     * the yes took isn't sent. The next yes is taken.
     */
    @Test fun aRefusedFirstMarkLeavesTheAccountWithoutWhatTheYesTook() = runBlocking<Unit> {
        for ((n, question) in questions.withIndex()) {
            val p = APhoneThatForgets(steps, failing = true)
            val change = p.withALoginThatWaits()
            val alice = p.userId()
            val yes = p.question()
            p.refuses = { it == SessionKeeper.OWN_ENDS_KEY }
            assertEquals(PlainResult.NOT_ALL_REMOVED, yes(), "the phone couldn't write that the forgetting begins")
            p.hasItLocked(alice)
            p.refuses = { false }
            p.server.down = false
            p.comesBack()
            assertFalse(change in p.server.taken, "a login that the yes had taken was sent")
            val again = if (n == 0) p.forgettingTheServer(unsent = 0) else p.forgettingAfterAnUnansweredDeletion(unsent = 0)
            assertEquals(PlainResult.DONE, again(), "the next yes is taken")
            assertNull(p.app.keeper.session, "the phone no longer has the account")
        }
    }

    /** The address still names the earlier account, the offer to forget it stands at its first step, and no forgetting is left begun. */
    @Test fun anEarlierAccountStaysAndCanBeForgottenAgain() = runBlocking<Unit> {
        val refusals = listOf<APhoneThatForgets.(String) -> Boolean>({ isOfASignedChange(it) }, { it == EngineAppApi.FORGETTING_KEY })
        for (refusal in refusals) {
            val p = APhoneThatForgets(steps, failing = true)
            p.withARemovalThatWaits()
            val alice = p.userId()
            p.signsOut()
            p.theAddressGetsAnotherAccount()
            val yes = p.forgettingTheEarlierAccount(unsent = 1)
            p.refuses = { p.refusal(it) }
            assertEquals(ForgetEarlierResult.NOT_ALL_REMOVED, yes(), "the phone couldn't remove everything")
            assertFalse(assertNotNull(p.app.snapshot.earlierAccount, "the offer to forget the account stands").confirming, "at its first step")
            assertEquals(alice, p.app.keeper.addressBinding(p.server.instance.origin, steps.alice)?.userId, "the address still names the earlier account")
            assertNull(p.state.get(EngineAppApi.FORGETTING_KEY), "no forgetting is left begun")
            assertEquals(2, p.signedChangesOf(alice).size, "the change still waits, with the list that names it")
        }
    }

    /** The same at a moved server's new address: the device still knows the server there, and holds the copy until a yes is taken. */
    @Test fun theServerAtTheNewAddressStaysKnown() = runBlocking<Unit> {
        val q = TheVeryEntriesRig.forgettingTheServerAtTheNewAddress()
        val e = q.e
        val asked = q.ask()
        e.files.failDelete = true
        assertEquals(PlainResult.NOT_ALL_REMOVED, q.yes(asked), "the device couldn't remove everything")
        assertNotNull(PinStore(e.state).get(q.of.first), "the device still knows the server there")
        assertTrue(q.copy in e.files.caches, "the copy stays")
        assertEquals(setOf(q.counted), q.waiting(), "the login that the device caught still waits")
        e.files.failDelete = false
        assertEquals(q.done, q.yes(q.ask()), "the yes is taken once the device refuses nothing")
        assertNull(PinStore(e.state).get(q.of.first), "the device no longer knows the server there")
        assertFalse(q.copy in e.files.caches, "the copy goes")
        assertEquals(emptySet(), q.waiting(), "the login goes")
    }

    /**
     * An editor with unsaved work was open. A forgetting notes that for the first screen that follows it. Where the forgetting
     * stops, no such screen follows: the note goes again, but one that an earlier forgetting left stays.
     */
    @Test fun aRefusedForgettingOwesNoLineAboutAnEditor() = runBlocking<Unit> {
        for (earlier in listOf(null, "1")) {
            val p = APhoneThatForgets(steps, failing = true)
            p.withALoginThatWaits()
            p.state.set(EngineAppApi.EDITOR_NOT_KEPT_KEY, earlier)
            val c = assertNotNull(p.app.content, "rig: the vault is open")
            c.openAttachmentDraft(null)
            c.editorUnsaved(true)
            val yes = p.forgettingTheServer(unsent = 1)
            p.files.failDelete = true
            assertEquals(PlainResult.NOT_ALL_REMOVED, yes(), "the phone couldn't remove everything")
            assertEquals(earlier, p.state.get(EngineAppApi.EDITOR_NOT_KEPT_KEY), "what the first screen still has to say about an editor")
        }
    }
}
