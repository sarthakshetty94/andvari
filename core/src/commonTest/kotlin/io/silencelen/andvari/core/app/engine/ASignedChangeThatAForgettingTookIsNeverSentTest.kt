package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.filedFor
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A member is added to a shared vault, or removed from it, while the server gives no answer: the change is signed and waits
 * here, and the next completed sync within its day sends it. "Forget this server", and the forgetting of an account after a
 * deletion with no answer, count it among the changes that go, and take it before anything else of the end: wherever the app
 * stops after that, no later sign-in sends it. The same holds for an account that signed out here, and for another account
 * that the phone holds at that server. Where an account is known at another server too, its change isn't counted: it stays,
 * and is sent.
 */
class ASignedChangeThatAForgettingTookIsNeverSentTest {
    private val crypto = createCryptoProvider()
    private val steps = HeldWipeSteps(crypto)

    // ---- wherever the app stops, no later sign-in sends what the yes covers ----

    /**
     * What a process left that ended at [where]: [begun], the forgetting's own mark stood at rest; [left], something of the
     * change still lay on the phone at the next start; [here], the phone still had the account that was open, or, where nobody
     * was signed in, still knew the server; [sent], the server got the change once the person had come back.
     */
    private class Cut(val where: String, val begun: Boolean, val left: Boolean, val here: Boolean, val sent: Boolean)

    /**
     * [question] gets its yes on a new phone each time, and the app's process ends at the first write that the yes makes to
     * the phone's stores, then at the second, and so on, until a yes runs whole. After each of these the server answers
     * again, the app starts, and the person opens Alice's account again. Where the yes hadn't taken anything yet, the phone
     * still has the account, and its change is sent. Everywhere else nothing of the change is left, and it is never sent.
     */
    private suspend fun sendsNothingLater(question: suspend APhoneThatForgets.() -> (suspend () -> PlainResult)) {
        val cuts = ArrayList<Cut>()
        val notBack = ArrayList<String>()
        var whole = false
        while (!whole) {
            val at = cuts.size
            val p = APhoneThatForgets(steps)
            p.withAnAdditionThatWaits()
            val alice = p.userId()
            val yes = p.question()
            val signedIn = p.app.keeper.session != null
            var writes = 0
            var endedAt = ""
            p.stop.at = { key, _ -> (writes++ == at).also { if (it) endedAt = key } }
            val answer = runCatching { yes() }
            whole = !p.stop.stopped
            if (whole) assertEquals(PlainResult.DONE, answer.getOrThrow(), "rig: the yes that nothing cut is taken")
            val where = if (whole) "not cut" else "write ${at + 1} ($endedAt)"
            p.ends()
            val begun = p.state.get(SessionKeeper.OWN_ENDS_KEY) != null
            p.startsAgain()
            val left = p.signedChangesOf(alice).isNotEmpty()
            val here = if (signedIn) p.app.keeper.session != null else PinStore(p.state).get(p.server.instance.origin) != null
            val back = runCatching { p.comesBack() }
            if (back.isFailure) notBack += "$where: ${back.exceptionOrNull()?.message}"
            cuts += Cut(where, begun, left, here, sent = p.carolWasAdded())
            assertTrue(at < 200, "rig: the yes ends")
        }
        fun ended(which: (Cut) -> Boolean): List<String> = cuts.filter(which).map { it.where }
        assertTrue(cuts.size > 3, "rig: the process ended at ${cuts.size - 1} places, too few to tell")
        assertEquals(emptyList(), ended { it.sent && !it.here }, "the person signed in again, and the change that the yes covers was sent; the process had ended at")
        assertEquals(emptyList(), ended { it.left && (it.begun || !it.here) }, "the forgetting had begun, and the change still lay on the phone; the process had ended at")
        assertEquals(emptyList(), ended { it.left && it.here && !it.sent }, "the yes had taken nothing, and the change was lost; the process had ended at")
        assertEquals(emptyList(), notBack, "rig: the person opened the account again; where the process had ended")
    }

    @Test fun afterForgettingTheServer() = runBlocking<Unit> { sendsNothingLater { forgettingTheServer(unsent = 1) } }

    @Test fun afterForgettingTheAccountThatADeletionGotNoAnswerFor() = runBlocking<Unit> {
        sendsNothingLater { forgettingAfterAnUnansweredDeletion(unsent = 1) }
    }

    /** The account signed out here, which keeps its change; the person then forgets the server at its sign-in. */
    @Test fun afterForgettingTheServerOfAnAccountThatSignedOut() = runBlocking<Unit> {
        sendsNothingLater {
            signsOut()
            atTheServersSignIn()
            val check = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance)), "rig: the server can be forgotten")
            assertEquals(1, check.unsentChanges, "the question counts the change of the account that signed out")
            return@sendsNothingLater { app.instance.forgetServerConfirmed(check) }
        }
    }

    /**
     * Alice's session is lost, and Bob signs up at the same server on this phone, which still holds Alice's copy. "Forget this
     * server" in Bob's account takes everything that the phone keeps for that server: it can't count what waits for Alice, says
     * so, and takes that too.
     */
    @Test fun afterForgettingTheServerWhereThePhoneHoldsAnotherAccountToo() = runBlocking<Unit> {
        sendsNothingLater {
            losesItsSession()
            lost = false
            steps.signUp(app, email = steps.bob)
            forgettingTheServer(unsent = null)
        }
    }

    // ---- the same at a moved server's new address ----

    /** Another account's copy that this device holds at a moved server's new address, with a signed change of it that waits. */
    private class AtTheNewAddress(val q: TheVeryEntriesRig.Question, val origin: String, val userId: String) {
        val change = StoredVaultLogs.recordKey(userId, VAULT, "pending")
        private val index = "ovh.log|$userId|pending-index"

        init {
            q.e.state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}$origin|carol@example.com", "$userId|key")
            q.e.state.set(change, "a signed change")
            q.e.state.set(index, VAULT)
        }

        /** Whether anything of the change is still on the device. */
        fun left(): Boolean = q.e.state.get(change) != null || q.e.state.get(index) != null

        /** Whether the device still knows the server there, and holds the account's copy. */
        fun known(): Boolean = PinStore(q.e.state).get(origin) != null && EngineVault.cacheName(q.e.app, origin, userId) in q.e.files.caches

        /** The process ends, if it still runs, and the app starts once more. */
        fun startsAgain() {
            q.e.stop.at = null
            runCatching { q.e.app.close() }
            RestoredStopRig.env(q.e.app.crypto, from = q.e).app.close()
        }
    }

    private suspend fun atTheNewAddress(): AtTheNewAddress {
        val q = TheVeryEntriesRig.forgettingTheServerAtTheNewAddress()
        return AtTheNewAddress(q, q.of.first, q.of.second)
    }

    /**
     * The question at the new address says that changes that haven't synced are lost. The app's process ends at each write that
     * the yes makes, as in [sendsNothingLater]. Where anything of that server went, nothing of the change is left at the next
     * start, so nothing can send it.
     */
    @Test fun afterForgettingTheServerAtTheNewAddress() = runBlocking<Unit> {
        val left = ArrayList<String>()
        var at = 0
        var whole = false
        while (!whole) {
            val n = atTheNewAddress()
            val e = n.q.e
            assertEquals(false, e.app.knownAfterItsEnd(n.userId, n.origin, null), "rig: nothing else ties the account to this device")
            val asked = n.q.ask()
            assertNull((asked as ForgetServerCheck).unsentChanges, "rig: the question can't tell how many changes wait in another account's copy")
            var writes = 0
            var endedAt = ""
            e.stop.at = { key, _ -> (writes++ == at).also { if (it) endedAt = key } }
            val answer = runCatching { n.q.yes(asked) }
            whole = !e.stop.stopped
            if (whole) assertEquals(n.q.done, answer.getOrThrow(), "rig: the yes that nothing cut is taken")
            val known = n.known()
            n.startsAgain()
            if (n.left() && !known) left += if (whole) "not cut" else "write ${at + 1} ($endedAt)"
            at++
            assertTrue(at < 200, "rig: the yes ends")
        }
        assertTrue(at > 3, "rig: the process ended at ${at - 1} places, too few to tell")
        assertEquals(emptyList(), left, "the forgetting had begun, and the change still lay on the device; the process had ended at")
    }

    /** The app's process ends before the yes has written anything: the device still knows the server there, with the copy and its change. */
    @Test fun aForgettingAtTheNewAddressThatStoppedBeforeItsFirstWriteTookNothing() = runBlocking<Unit> {
        val n = atTheNewAddress()
        val asked = n.q.ask()
        n.q.e.stop.at = { _, _ -> true }
        runCatching { n.q.yes(asked) }
        assertTrue(n.q.e.stop.stopped, "rig: the yes writes")
        n.startsAgain()
        assertTrue(n.known(), "the device still knows the server there")
        assertNotNull(n.q.e.state.get(n.change), "the change still waits on the device")
    }

    /** A login is caught there after the question was asked: the yes is refused, and takes nothing. */
    @Test fun aYesToAnOlderQuestionAtTheNewAddressTakesNothing() = runBlocking<Unit> {
        val n = atTheNewAddress()
        val asked = n.q.ask()
        n.q.fileByHand()
        assertEquals(n.q.refused, n.q.yes(asked), "the yes is refused")
        assertTrue(n.known(), "the device still knows the server there")
        assertNotNull(n.q.e.state.get(n.change), "the change still waits on the device")
    }

    /** The account there is known at a third server too: its change stays when the server at the new address is forgotten. */
    @Test fun theChangeOfAnAccountAtTheNewAddressThatIsKnownElsewhereStays() = runBlocking<Unit> {
        val n = atTheNewAddress()
        n.q.e.state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}https://other.example|carol@example.com", "${n.userId}|key")
        assertEquals(n.q.done, n.q.yes(n.q.ask()), "rig: the server there is forgotten")
        assertFalse(n.known(), "rig: the device no longer knows the server there")
        assertNotNull(n.q.e.state.get(n.change), "the change still waits on the device")
    }

    // ---- what the yes doesn't cover is sent ----

    /** A sign-out keeps the change, and the next sign-in to the account sends it. */
    @Test fun aSignOutKeepsTheChange_andTheNextSignInSendsIt() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps)
        p.withAnAdditionThatWaits()
        p.signsOut()
        p.startsAgain()
        p.comesBack()
        assertTrue(p.carolWasAdded(), "the server holds the addition")
    }

    /** The two questions over an account that is signed in, each counting the one change that waits. */
    private val questions = listOf<APhoneThatForgets.() -> (suspend () -> PlainResult)>(
        { forgettingTheServer(unsent = 1) }, { forgettingAfterAnUnansweredDeletion(unsent = 1) },
    )

    /**
     * The app's process ends before the yes has written anything: nothing was forgotten. The phone still has the account, and
     * the change still waits there and is sent.
     */
    @Test fun aForgettingThatStoppedBeforeItsFirstWriteTookNothing() = runBlocking<Unit> {
        for (question in questions) {
            val p = APhoneThatForgets(steps)
            p.withAnAdditionThatWaits()
            val yes = p.question()
            p.stop.at = { _, _ -> true }
            runCatching { yes() }
            assertTrue(p.stop.stopped, "rig: the yes writes")
            p.startsAgain()
            assertNotNull(p.app.snapshot.locked, "the phone still has the account")
            p.comesBack()
            assertTrue(p.carolWasAdded(), "the server holds the addition")
        }
    }

    /** Another change comes to wait after the question was asked: the yes to that question is refused, and takes nothing. */
    @Test fun aYesToAnOlderQuestionTakesNothing() = runBlocking<Unit> {
        for (question in questions) {
            val p = APhoneThatForgets(steps)
            p.withAnAdditionThatWaits()
            val yes = p.question()
            p.server.down = true
            assertEquals(ActionResult.Ok, assertNotNull(p.app.content).saveLogin(null, steps.login("Later"), null), "rig: a login waits as well")
            assertEquals(PlainResult.STALE, yes(), "the yes is refused")
            p.startsAgain()
            assertNotNull(p.app.snapshot.locked, "the phone still has the account")
            p.comesBack()
            assertTrue(p.carolWasAdded(), "the server holds the addition")
        }
    }

    /**
     * The phone also knows the account at another server, so what it keeps under the account's id stays when this server is
     * forgotten. The question doesn't count the change, and the next sign-in here sends it. (It is a removal: this phone's
     * record that a contact was confirmed goes with the server, and without it no addition is sent.)
     */
    @Test fun theChangeOfAnAccountThatIsKnownAtAnotherServerStays_andIsSent() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps)
        val vaultId = p.withARemovalThatWaits()
        val alice = p.userId()
        p.state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}https://other.example|${steps.alice}", "$alice|key")
        val yes = p.forgettingTheServer(unsent = 0)
        assertEquals(PlainResult.DONE, yes(), "rig: the server is forgotten")
        assertNotNull(p.state.get(StoredVaultLogs.recordKey(alice, vaultId, "pending")), "the change still waits on the phone")
        p.startsAgain()
        p.comesBack()
        assertTrue(p.carolWasRemoved(), "the server holds the removal")
    }

    /**
     * A deletion of the account at another server got no answer, so the phone can't tell whether it will still know the account:
     * the question says that it can't tell what goes. The change stays, and the next sign-in here sends it.
     */
    @Test fun whereThePhoneCannotTellWhetherItStillKnowsTheAccountTheQuestionSaysSo_andTheChangeStays() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps)
        val vaultId = p.withARemovalThatWaits()
        val alice = p.userId()
        p.state.set("${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}https://other.example|$alice", "1")
        assertNull(p.app.knownAfterItsEnd(alice, p.server.instance.origin, null), "rig: the phone can't tell whether it will still know the account")
        val yes = p.forgettingTheServer(unsent = null)
        assertEquals(PlainResult.DONE, yes(), "rig: the server is forgotten")
        assertNotNull(p.state.get(StoredVaultLogs.recordKey(alice, vaultId, "pending")), "the change still waits on the phone")
        p.startsAgain()
        p.comesBack()
        assertTrue(p.carolWasRemoved(), "the server holds the removal")
    }

    // ---- an account that signed out here ----

    /**
     * A sign-out keeps the change for the next sign-in to the account. If the person then forgets the server instead, the
     * change goes with it: the question counts it, nothing goes without a yes, and the yes takes it.
     */
    @Test fun forgettingTheServerCountsTheChangeOfAnAccountThatSignedOut_andItsYesTakesIt() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps)
        p.withARemovalThatWaits()
        val alice = p.userId()
        p.signsOut()
        p.atTheServersSignIn()
        assertEquals(2, p.signedChangesOf(alice).size, "rig: the sign-out keeps the change, and the list that names it")
        val unasked = p.app.instance.forgetServer(assertNotNull(p.app.snapshot.instance))
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, unasked, "the server was forgotten without a word about the removal that waits")
        assertEquals(2, p.signedChangesOf(alice).size, "the change still waits")
        val check = assertNotNull(p.app.instance.forgetServerCheck(assertNotNull(p.app.snapshot.instance)))
        assertEquals(1, check.unsentChanges, "the question counts the change")
        assertEquals("1 change made on this device hasn't synced. If the server doesn't have it, it's lost when you forget this server.", check.countLine?.english)
        assertEquals(PlainResult.DONE, p.app.instance.forgetServerConfirmed(check), "the yes is taken")
        assertEquals(emptyList(), p.signedChangesOf(alice), "the change goes")
        p.startsAgain()
        p.comesBack()
        assertFalse(p.carolWasRemoved(), "the server holds a removal that the yes had taken")
    }

    /**
     * The account that signed out is known at another server too, and so is an account that was never here: what this phone
     * keeps under their ids stays. The check counts none of it, so the server goes with no question, and the change is sent.
     */
    @Test fun theChangeOfASignedOutAccountThatIsKnownAtAnotherServerStays_andIsSent() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps)
        val vaultId = p.withARemovalThatWaits()
        val alice = p.userId()
        val dave = "55555555-5555-4555-8555-555555555555"
        val changes = listOf(StoredVaultLogs.recordKey(alice, vaultId, "pending"), StoredVaultLogs.recordKey(dave, VAULT, "pending"))
        p.signsOut()
        p.atTheServersSignIn()
        p.state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}https://other.example|${steps.alice}", "$alice|key")
        p.state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}https://other.example|dave@example.com", "$dave|key")
        p.state.set(changes.last(), "a signed change")
        assertEquals(0, assertNotNull(p.app.instance.forgetServerCheck(assertNotNull(p.app.snapshot.instance))).unsentChanges, "nothing goes that waits")
        assertEquals(PlainResult.DONE, p.app.instance.forgetServer(assertNotNull(p.app.snapshot.instance)), "the server is forgotten")
        assertEquals(changes, changes.filter { p.state.get(it) != null }, "both changes still wait on the phone")
        p.startsAgain()
        p.comesBack()
        assertTrue(p.carolWasRemoved(), "the server holds the removal")
    }

    /** The phone can't list what it keeps just then: the question says that it can't tell, and nothing goes without a yes. */
    @Test fun aPhoneThatCannotListWhatItKeepsSaysSo() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps, failing = true)
        p.withARemovalThatWaits()
        p.signsOut()
        p.atTheServersSignIn()
        p.unlisted = true
        val check = assertNotNull(p.app.instance.forgetServerCheck(assertNotNull(p.app.snapshot.instance)))
        assertNull(check.unsentChanges, "the question can't tell what waits")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, p.app.instance.forgetServer(assertNotNull(p.app.snapshot.instance)), "nothing goes without a yes")
    }

    // ---- several changes, a session that is over, a copy that stays ----

    /** Two changes wait, in two vaults, and the app stops right after the yes took the first of them: no later sync sends the other. */
    @Test fun twoChangesThatWaitGoInOneStep() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps)
        p.withAnAdditionThatWaits()
        assertEquals(VaultActionResult.SENT_PENDING, p.app.vaults.createVault("Work"), "rig: a new vault waits as well")
        val yes = p.forgettingAfterAnUnansweredDeletion(unsent = 2)
        val held = p.server.logs.values.sumOf { it.size }
        p.stop.after = { key, value -> value == null && key.split(',').any { it.endsWith("|pending") } }
        runCatching { yes() }
        assertTrue(p.stop.stopped, "rig: the yes takes a signed change")
        p.startsAgain()
        p.comesBack()
        assertEquals(held, p.server.logs.values.sumOf { it.size }, "a signed change that the yes covers was sent")
    }

    /**
     * The server ended the session, so the phone has nothing left to end there, and the account is still on it when the person
     * forgets it: the yes is taken as any other. The copy goes, and so does the change.
     */
    @Test fun anAccountWhoseSessionTheServerEndedIsForgottenWithItsCopyAndItsChange() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps)
        p.withAnAdditionThatWaits()
        val alice = p.userId()
        p.app.keeper.endedByServer(p.server.instance.origin)
        assertNotNull(p.app.snapshot.locked, "rig: the account is still on the phone")
        val yes = p.forgettingAfterAnUnansweredDeletion(unsent = null)
        assertEquals(PlainResult.DONE, yes(), "the yes is taken")
        assertEquals(AppPhase.ENTRY, p.app.snapshot.phase, "the phone no longer has the account")
        assertEquals(emptySet(), p.files.caches.keys.toSet(), "the copy goes")
        assertEquals(emptyList(), p.signedChangesOf(alice), "the change goes")
        p.startsAgain()
        p.comesBack()
        assertFalse(p.carolWasAdded(), "a change that the yes had taken was sent")
    }

    /**
     * The account's own copy stands stopped at rest (the server's change counter had jumped), and its vault is open in memory
     * beside it. While a login saved there is on its way to the server, the person forgets the account after a deletion with
     * no answer. That isn't the stop's own end: the copy stays, with what waits in it and the login that the phone caught
     * beside it. The yes is taken, and the login that was on its way isn't sent at the next sign-in.
     */
    @Test fun aStoppedCopyBesideAVaultInMemoryStays_andWhatWaitedInMemoryIsNeverSent() = runBlocking<Unit> {
        val before = RestoredStopRig.env(crypto)
        before.copyAtRest()
        before.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(before.app.content).saveLogin(null, RestoredStopRig.login("Unsent"), null), "rig: a login waits in the copy")
        before.app.lock()
        before.writeMark()
        before.server.down = false
        before.app.close()
        before.secure.set(SessionKeeper.KEY, null)
        before.consent.on = false
        val e = RestoredStopRig.env(crypto, from = before)
        e.files.memoryOnly = true
        assertEquals(SignInAnswer.DONE, e.signInAgain(), "rig: signed in")
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "rig: the vault is open in memory")
        val copy = e.cacheName()
        val (origin, alice) = e.account()
        val caught = e.queue.filedFor(origin, alice)
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(origin, alice, true)
        val sent = e.server.takenIds.toSet()
        var waits: String? = null
        var ownStop: Boolean? = null
        var answer: PlainResult? = null
        e.server.during[WireRoute.PUSH] = {
            waits = e.app.vault?.queued()?.pending?.map { it.mutationId }?.singleOrNull { it !in sent }
            val check = e.app.forgetAfterUnknownDeletionCheck()
            ownStop = check?.restoredStop
            answer = check?.let { e.app.forgetAfterUnknownDeletion(it) }
            e.server.down = true
        }
        assertNotNull(e.app.content).saveLogin(null, RestoredStopRig.login("Memory"), null)
        assertNotNull(waits, "rig: the login was on its way, and it waited in memory")
        assertEquals(false, ownStop, "rig: the question isn't the stop's own")
        assertEquals(PlainResult.DONE, answer, "the yes is taken")
        assertEquals(1, assertNotNull(e.files.caches[copy], "the stopped copy stays").pending().size, "with the login that waits in it")
        assertEquals(setOf(caught), e.queue.entries().keys, "the login that the phone caught stays")
        e.server.down = false
        assertEquals(SignInAnswer.DONE, e.signInAgain(), "rig: signed in again")
        assertNotNull(e.app.vault, "rig: the vault is open").afterLogAction()
        assertFalse(waits in e.server.takenIds, "the login that waited in memory was sent")
    }

    private companion object {
        const val VAULT = "BBBBBBBBBBBBBBBBBBBBBB"
    }
}
