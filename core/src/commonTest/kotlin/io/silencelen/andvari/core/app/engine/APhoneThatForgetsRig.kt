package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.client.state.ContactRecord
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.SyncGrant
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import io.silencelen.andvari.core.trust.TrustGrammar
import io.silencelen.andvari.core.trust.VaultLog
import kotlinx.coroutines.Dispatchers
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rig of the tests of what a forgetting takes: a phone at a server of its own, over the real engine. The app's process
 * ends at the write that [stop] names: nothing it does after that reaches the phone's stores, its copies or the server.
 * With [failing], the phone's records can fail ([refuses], [unlisted]). This file is rig: a change to what it does needs a
 * written security review.
 */
internal class APhoneThatForgets(private val steps: HeldWipeSteps, private val failing: Boolean = false) {
    val server = steps.server()
    val state = MemoryDeviceState()
    val secure = MemoryDeviceState()
    val files = RestoredStopRig.Files()

    /** While true, no signed change to a shared vault reaches the server, and none is answered. */
    var lost = false

    /** The records, by key, that the phone refuses to change now ([FailingRecords]). */
    var refuses: (key: String) -> Boolean = { false }

    /** The phone can't say now which records it holds ([FailingRecords]). */
    var unlisted = false

    /** The running process's stop. */
    lateinit var stop: RestoredStopRig.Stop

    /** The app as its running process holds it. */
    lateinit var app: EngineAppApi

    init {
        start()
    }

    /** The app's first process, or the one after a process that ended. */
    fun start() {
        val end = RestoredStopRig.Stop()
        lateinit var mine: EngineAppApi
        val wire = WireOfAProcess(server.client { runCatching { mine.keeper.session?.userId }.getOrNull() }, end)
        val records = RestoredStopRig.Stoppable(state, end)
        mine = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.instance.origin to wire)),
                if (failing) FailingRecords(records) else records, RestoredStopRig.Stoppable(secure, end), steps.crypto, { server.instance.now }, baked = null,
                storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = TheVeryEntriesRig.FilesOfAProcess(files, end), keepsAtRest = { true }),
        )
        stop = end
        app = mine
        mine.linksFlow.answersPollMs = Long.MAX_VALUE
        mine.start()
    }

    /** The process ends, if it still runs: the app closes, and from then on nothing of it reaches the phone or the server. */
    fun ends() {
        stop.at = null
        runCatching { app.close() }
        stop.at = { _, _ -> true }
        runCatching { stop.write("anything", null) {} }
        assertTrue(stop.stopped, "rig: the process ended")
    }

    /** The process ends, if it still runs ([ends]). The server answers again, and the app starts once more. */
    fun startsAgain() {
        ends()
        lost = false
        server.down = false
        start()
    }

    /** [inner] as one process of the app reaches it: no route is answered once that process ended ([end]), nor a signed change while [lost]. */
    private inner class WireOfAProcess(private val inner: WireClient, private val end: RestoredStopRig.Stop) : WireClient by inner {
        private fun silent(route: WireRoute): Boolean = end.stopped || (lost && route == WireRoute.LOG_APPEND)
        private val none = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)

        override suspend fun <T> call(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
        ): WireResult<T> = if (silent(route)) none else inner.call(route, pathParams, query, bodyJson, authenticated, decode)

        override suspend fun <T> callProved(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T,
        ): WireResult<T> = if (silent(route)) none else inner.callProved(route, pathParams, query, bodyJson, proof, authenticated, decode)

        override suspend fun <T> callBytes(
            route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T,
        ): WireResult<T> = if (silent(route)) none else inner.callBytes(route, pathParams, query, body, authenticated, decode)

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> =
            if (silent(route)) none else inner.fetchBytes(route, pathParams, query, authenticated)

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean, maxBytes: Long?): WireResult<ByteArray> =
            if (silent(route)) none else inner.fetchBytes(route, pathParams, query, authenticated, maxBytes)
    }

    /**
     * [inner] as a store that fails: it refuses a change that [refuses] names and leaves the old value, as a store does whose
     * file can't be written just then. A write that would change nothing is none, so it isn't refused. While [unlisted], the
     * store can't list its keys.
     */
    private inner class FailingRecords(private val inner: DeviceState) : DeviceState {
        override fun get(key: String): String? = inner.get(key)
        override fun keys(): Set<String>? = if (unlisted) throw IllegalStateException("the records can't be listed now") else inner.keys()
        override fun set(key: String, value: String?) {
            if (refuses(key) && inner.get(key) != value) throw IllegalStateException("the phone refused to change $key")
            inner.set(key, value)
        }
    }

    // ---- the account and what waits ----

    /** The id of the account that this phone is signed in to. */
    fun userId(): String = assertNotNull(app.keeper.session, "rig: signed in").userId

    /** Signed up, with the copy at rest. */
    private suspend fun signsUp() {
        steps.signUp(app)
        app.lock()
        assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), steps.strong), "rig: unlocked")
        assertTrue(assertNotNull(app.vault).keptAtRest, "rig: the copy is at rest")
    }

    /** A login is saved while the server gives no answer: the id of the change that waits in the copy. */
    suspend fun withALoginThatWaits(): String {
        signsUp()
        server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(app.content).saveLogin(null, steps.login("Shop"), null), "rig: the login is saved")
        return assertNotNull(app.vault).queued().pending.single().mutationId
    }

    /** Signed up, with the copy at rest and the shared vault "Family", which this account owns. */
    private suspend fun withAFamilyVault() {
        signsUp()
        assertEquals(VaultActionResult.DONE, app.vaults.createVault("Family"), "rig: the vault is made")
    }

    private fun family(): SharedVaultRow = assertNotNull(app.snapshot.account).vaults.single { it.name == "Family" }

    /** Carol as a contact whose key was compared, confirmed on this phone. */
    private suspend fun carolIsAContact(): ContactRow {
        val key = Bytes.toB64(steps.crypto.randomBytes(32))
        val record = ContactRecord(
            CAROL, key, assertNotNull(TrustGrammar.encodeName("Carol")), verifiedAt = server.instance.now, compared = true,
            madeOn = "44444444-4444-4444-8444-444444444444",
            kemKey = Bytes.toB64(GenesisFieldsRig.ekOfSeed(steps.crypto, steps.crypto.sha256(Bytes.fromB64(key)))), pqSig = ContactRecord.PQ_SIG_NONE,
        )
        assertNotNull(app.vault).store.update { it.copy(contacts = it.contacts + (CAROL to record)) }
        fun row() = assertNotNull(app.snapshot.account?.contacts, "rig: the contacts are on show").contacts.single { it.userId == CAROL }
        app.contacts.openContacts()
        assertEquals(PlainResult.DONE, app.contacts.confirmOnThisDevice(row()), "rig: Carol is confirmed on this phone")
        return row().also { app.contacts.closeContacts() }
    }

    /** The person adds Carol to "Family": the answer they get. */
    private suspend fun addCarol(): VaultActionResult {
        val contact = carolIsAContact()
        assertEquals(VaultActionResult.DONE, app.vaults.openMembers(family()), "rig: the members are on show")
        return app.vaults.addMember(assertNotNull(app.snapshot.account?.members), contact, MemberRole.WRITER).also { app.vaults.closeMembers() }
    }

    /** Carol is added while the server gives no answer: the signed addition waits on the phone. */
    suspend fun withAnAdditionThatWaits() {
        withAFamilyVault()
        lost = true
        assertEquals(VaultActionResult.SENT_PENDING, addCarol(), "rig: the addition waits")
    }

    /** Carol is a member of "Family" and is removed while the server gives no answer: the signed removal waits. Its vault's id. */
    suspend fun withARemovalThatWaits(): String {
        withAFamilyVault()
        assertEquals(VaultActionResult.DONE, addCarol(), "rig: Carol is a member")
        val vaultId = family().vaultId
        server.grants[vaultId to CAROL] = SyncGrant(vaultId, CAROL, MemberRole.WRITER.literal, "", server.rev)
        lost = true
        assertEquals(VaultActionResult.DONE, app.vaults.openMembers(family()), "rig: the members are on show")
        val member = assertNotNull(app.snapshot.account?.members).members.single { it.userId == CAROL }
        assertEquals(VaultActionResult.SENT_PENDING, app.vaults.removeMember(member), "rig: the removal waits")
        app.vaults.closeMembers()
        return vaultId
    }

    /** Whether the server holds a signed entry that matches [isIt], in the log of any vault. */
    private fun serverHolds(isIt: (LogEntry) -> Boolean): Boolean =
        server.logs.values.flatten().any { frame -> VaultLog.parse(steps.crypto, Bytes.fromB64(frame)).valueOrNull()?.entry?.let(isIt) == true }

    fun carolWasAdded(): Boolean = serverHolds { it is LogEntry.Add && it.member == CAROL }

    fun carolWasRemoved(): Boolean = serverHolds { it is LogEntry.Remove && it.member == CAROL }

    /** What the phone's store still holds of the signed changes of [userId] that wait: each change's record, and the list of them. */
    fun signedChangesOf(userId: String): List<String> = state.keys().filter { it.startsWith("ovh.log|$userId|") && isOfASignedChange(it) }.sorted()

    /** Whether the record [key] holds a signed change that waits, or the list of them. */
    fun isOfASignedChange(key: String): Boolean = key.startsWith("ovh.log|") && (key.endsWith("|pending") || key.endsWith("|pending-index"))

    // ---- the person comes back ----

    /** The person goes to the sign-in at this server, with nobody signed in. */
    suspend fun atTheServersSignIn() {
        app.entry.openSignIn(steps.at(app))
        app.entry.openPasswordSignIn(steps.at(app))
        assertEquals(ServerResult.DONE, app.entry.chooseOwnServer(steps.at(app), server.instance.origin), "rig: the server answers")
        (app.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, app.entry.confirmTrustGate(it)) }
    }

    /**
     * The person opens the account of [email] in the running process: with the password where the phone still has that account,
     * else by signing in to it at the same server (at once where that sign-in is on show), after a sign-out of another account
     * that the phone has. A sync completes.
     */
    suspend fun comesBack(email: String = steps.alice) {
        val kept = app.keeper.session
        if (kept != null && kept.emailNorm == email) {
            assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), steps.strong), "rig: unlocked")
        } else {
            if (kept != null) signsOut()
            if (app.snapshot.entry !is EntryScreen.SignIn) atTheServersSignIn()
            assertEquals(SignInAnswer.DONE, app.entry.submitSignIn(steps.at(app), email, steps.strong), "rig: signed in again")
        }
        assertNotNull(app.vault, "rig: the vault is open").afterLogAction()
    }

    /** A lock, and the person opens the vault again: by now the phone knows the server's rules, so it opens a copy at rest. A sync completes. */
    suspend fun opensAgain() {
        app.lock()
        assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), steps.strong), "rig: unlocked")
        assertTrue(assertNotNull(app.vault).keptAtRest, "rig: the copy is at rest")
        assertNotNull(app.vault).afterLogAction()
    }

    /** The person signs out, which keeps a signed change that waits. */
    suspend fun signsOut() {
        assertEquals(PlainResult.DONE, app.signOutConfirmed(assertNotNull(app.signOutCheck())), "rig: signed out")
    }

    /** The phone loses its record of the session, as where its secure store was reset, and the app starts again: the copy stays. */
    fun losesItsSession() {
        ends()
        secure.set(SessionKeeper.KEY, null)
        start()
        assertNull(app.keeper.session, "rig: no account is signed in")
        assertTrue(files.caches.isNotEmpty(), "rig: the copy stays")
    }

    /** The account is deleted at its server, and another one is made there under the same address, on another device. The deleted one. */
    suspend fun theAddressGetsAnotherAccount(): FakeInstance.Account {
        val first = assertNotNull(server.instance.accounts.remove(steps.alice), "rig: the server has the account")
        val other = steps.otherDevice(server)
        steps.signUp(other)
        other.close()
        return first
    }

    /** The server has the deleted account [first] again under its address, as where its operator put a backup back. */
    fun theServerHasItAgain(first: FakeInstance.Account) {
        server.instance.accounts[steps.alice] = first
    }

    // ---- the three questions, each with its yes ----

    /** "Forget this server", asked now: the question counts [unsent] changes (null: it can't tell). What this gives is the yes to it. */
    fun forgettingTheServer(unsent: Int?): suspend () -> PlainResult {
        val check = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance)), "rig: the server can be forgotten")
        assertEquals(unsent, check.unsentChanges, "rig: what the question counts")
        return { app.instance.forgetServerConfirmed(check) }
    }

    /** The same for the forgetting of the account after a deletion with no answer ([forgettingTheServer]). */
    fun forgettingAfterAnUnansweredDeletion(unsent: Int?): suspend () -> PlainResult {
        val session = assertNotNull(app.keeper.session, "rig: signed in")
        app.accountSettingsPart.setDeletionOutcomeUnknown(session.origin, session.userId, true)
        val check = assertNotNull(app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        assertEquals(unsent, check.unsentChanges, "rig: what the question counts")
        return { app.forgetAfterUnknownDeletion(check) }
    }

    /**
     * The same for the forgetting of the earlier account ([forgettingTheServer]): nobody is signed in, and the server serves
     * another account under the address by now ([theAddressGetsAnotherAccount]), so the sign-in offers to forget the first one.
     */
    suspend fun forgettingTheEarlierAccount(unsent: Int?): suspend () -> ForgetEarlierResult {
        if (app.snapshot.earlierAccount == null) {
            atTheServersSignIn()
            assertEquals(SignInAnswer.IDENTITY_FAULT, app.entry.submitSignIn(steps.at(app), steps.alice, steps.strong), "rig: the address has another account")
        }
        val offer = assertNotNull(app.snapshot.earlierAccount, "rig: the offer to forget the earlier account stands")
        if (!offer.confirming) assertTrue(app.entry.askToForgetEarlierAccount(offer), "rig: its second step is on show")
        val confirmation = assertNotNull(app.snapshot.earlierAccount)
        assertEquals(unsent, confirmation.unsentChanges, "rig: what the question counts")
        return { app.entry.forgetEarlierAccount(confirmation) }
    }

    companion object {
        const val CAROL = "33333333-3333-4333-8333-333333333333"
    }
}
