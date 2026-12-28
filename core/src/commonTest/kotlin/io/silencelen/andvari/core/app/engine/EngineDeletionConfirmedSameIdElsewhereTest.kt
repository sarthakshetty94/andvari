package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.keysStarting
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Delete account, and while its request is out the same account (the same user id) comes to be kept here at a second
 * address that serves the same instance and the same accounts: a server this device knows, with a pin of its own, so not
 * a former address of the one the deletion was sent to. The server answers that the account is deleted. Nothing of the
 * deletion is finished here then. The account's key is held back by two marks that outlast a restart: one at the address
 * the account is kept at, one at the address the deletion was sent to. The first is written first, so a stop right after
 * it still leaves the address the account is kept at barred: its key is not published at the next start's read.
 *
 * No road a device takes reaches this state. The first screen, where a sign-in starts, is not on show while a session is
 * kept, the screens refuse a press while the request is out, and a followed move makes the old address a former one of
 * the new. So the test stands in for it: while the request is out, the keeper is told directly that the session is kept
 * at the second address, with no pin moved and no sign-in. After a restart that is the first address's session, kept at
 * the second. What the test pins is the order of the two marks, which holds whatever road comes there.
 *
 * The device keeps the account at both addresses as a sign-in at each leaves it: both copies held, both addresses pinned.
 * Before each restart the second address stops answering a read of the account's keys, as a server that deleted the
 * account no longer serves them. An answer with them would settle the outcome by design and lift the bar. The vault still
 * opens there from its copy, and the content still reads the extensions' queue.
 */
class EngineDeletionConfirmedSameIdElsewhereTest {
    private val crypto = createCryptoProvider()

    /** The rig's server at its own address, and a second address that serves the same instance and the same accounts. */
    private class Servers(
        val home: FakeInstance, val homeServer: RestoredStopRig.Server,
        val copy: FakeInstance, val copyServer: RestoredStopRig.Server,
    )

    private fun servers(): Servers {
        val home = FakeInstance(crypto)
        val copy = FakeInstance(crypto, origin = SECOND, instanceId = home.instanceId)
        return Servers(home, RestoredStopRig.Server(home), copy, RestoredStopRig.Server(copy))
    }

    /** A process of the app over [from]'s files and stores (a restart), or a first one; each with a stop of its own. */
    private fun Servers.process(from: Env? = null): Env {
        val files = from?.files ?: RestoredStopRig.Files()
        val state = from?.state ?: MemoryDeviceState()
        val secure = from?.secure ?: MemoryDeviceState()
        val records = from?.records ?: RestoredStopRig.Records()
        val queue = from?.queue ?: InMemorySaveQueue()
        val consent = from?.consent ?: RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(home.origin to homeServer, copy.origin to copyServer)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { home.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, records, queue), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return Env(home, homeServer, files, state, secure, records, queue, consent, app, stop)
    }

    /** The platform lost the kept session's record: the copies stay held, and the app starts again over the same stores. */
    private fun Servers.loseSession(e: Env): Env {
        e.app.lock()
        e.app.close()
        e.secure.set(SessionKeeper.KEY, null)
        return process(from = e)
    }

    /** From the first screen, the account signs in at [origin] with its password, through a Trust Gate where one is shown. */
    private suspend fun Env.signInAt(origin: String) {
        val a = app
        a.entry.openSignIn(a.at())
        a.entry.openPasswordSignIn(a.at())
        assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), origin), "rig: the server at $origin is chosen")
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it), "rig: its Trust Gate is confirmed") }
        assertEquals(SignInAnswer.DONE, a.entry.submitSignIn(a.at(), EMAIL, STRONG), "rig: the account signs in at $origin")
    }

    private suspend fun Env.unlockOnly() {
        assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked, "rig: the lock screen is on show"), STRONG),
            "rig: unlocked with the password")
    }

    /** Locked, and unlocked again with the password: the vault is open. */
    private suspend fun Env.reopen() {
        app.lock()
        unlockOnly()
    }

    /** The copies held, one `origin|userId` to a line. */
    private fun Env.held(): List<String> = state.get(EngineAppApi.HELD_KEY).orEmpty().split(Char(0x0A)).filter { it.isNotEmpty() }

    /** How many reads of the account's keys this server has had, answered or not. */
    private fun RestoredStopRig.Server.keysAsked(): Int = sent.count { it.route == WireRoute.ACCOUNT_KEYS }

    /**
     * Before a restart: from now on the second address gives no answer to a read of the account's keys, as a server that
     * deleted the account no longer serves them. Answers how many such reads it has had so far.
     */
    private fun Servers.keysNotServedAtTheSecond(): Int {
        copyServer.override[WireRoute.ACCOUNT_KEYS] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        return copyServer.keysAsked()
    }

    private class Ready(val e: Env, val userId: String, val screen: DeletionScreen)

    /**
     * The account made at the rig's address, signed in at the second address too, then at the rig's address again: the
     * session kept at the rig's address with its vault open, both copies held, both addresses pinned. The rig's server
     * answers the deletion's preview, and its request with "deleted"; the question is on show.
     */
    private suspend fun Servers.ready(): Ready {
        val made = process()
        made.signUp()
        copy.accounts[EMAIL] = assertNotNull(home.accounts[EMAIL], "rig: the account made at the rig's address")
        val second = loseSession(made)
        second.signInAt(copy.origin)
        second.reopen()
        val e = loseSession(second)
        e.signInAt(home.origin)
        e.reopen()
        val u = e.account().second
        assertEquals(home.origin to u, e.account(), "rig: the account is kept at the rig's address")
        assertTrue(e.held().containsAll(listOf("${home.origin}|$u", "${copy.origin}|$u")), "rig: the account's copy is held at both addresses: ${e.held()}")
        assertTrue(e.app.trust.pinState(copy.origin) != PinState.None, "rig: the second address has a pin")
        assertEquals(emptyList<String>(), e.app.formerAddresses(copy.origin, u), "rig: the rig's address keeps its pin, so it is not a former address of the second")
        val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId, "rig: the account's own vault")
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "rig: the deletion's question opens")
        val screen = assertNotNull(e.app.snapshot.account?.deletion, "rig: the question is on show")
        return Ready(e, u, screen)
    }

    /**
     * While the deletion's request is out, the keeper is told that the session is kept at the second address (a stand-in:
     * no pin moves and no sign-in runs); then [also] runs.
     */
    private fun Servers.keptAtTheSecondWhileOut(e: Env, also: () -> Unit = {}) {
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            withTimeout(10_000) {
                e.app.keeper.moved(home.origin, copy.origin)
                also()
            }
        }
    }

    @Test fun aStopRightAfterTheFirstOutcomeMarkLeavesTheAddressTheAccountIsKeptAtBarredAfterARestart() = runBlocking<Unit> {
        val s = servers()
        val r = s.ready()
        val e = r.e
        s.keptAtTheSecondWhileOut(e) {
            // The process stops right after the first write of a mark of an outcome not known: no write after it lands.
            e.stop.after = { key, value -> key.startsWith(OUTCOME) && value != null }
        }
        runCatching { e.app.settings.deleteAccount(r.screen, EMAIL, STRONG, null) }
        assertTrue(e.stop.stopped, "rig: the process stopped right after the first mark of an outcome not known")
        assertEquals(s.copy.origin to r.userId, e.account(), "rig: when the server answered, the same account was kept at the second address")
        // The process ends at the stop; the next one starts over the same stores, and the second address does not serve the
        // account's keys.
        val asked = s.keysNotServedAtTheSecond()
        val next = s.process(from = e)
        assertEquals(s.copy.origin to r.userId, next.account(), "rig: after the restart the same account is kept at the second address")
        next.unlockOnly()
        val content = assertNotNull(next.app.content, "rig: the content is open at the second address")
        assertEquals(ActionResult.Ok, content.readSaveQueue(), "rig: the content read the extensions' queue")
        assertTrue(s.copyServer.keysAsked() > asked, "rig: the restarted process asked the second address for the account's keys, and had no answer")
        assertNull(next.queue.publication(),
            "an account its server said is deleted has no key published at the address it is kept at, also after a stop right after the first mark of an outcome not known, and a restart")
        assertTrue("$OUTCOME${s.copy.origin}|${r.userId}" in next.keysStarting(OUTCOME),
            "the mark that outlasts the restart names the address the account is kept at")
    }

    @Test fun theServersYesWhileTheSameAccountIsKeptAtAnotherServerMarksBothAddressesAndFinishesNothing() = runBlocking<Unit> {
        val s = servers()
        val r = s.ready()
        val e = r.e
        s.keptAtTheSecondWhileOut(e)
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(r.screen, EMAIL, STRONG, null), "rig: the server answered that the account is deleted")
        val marks = e.keysStarting(OUTCOME)
        assertTrue("$OUTCOME${s.home.origin}|${r.userId}" in marks, "a mark that outlasts a restart names the address the deletion was sent to: $marks")
        assertTrue("$OUTCOME${s.copy.origin}|${r.userId}" in marks, "a mark that outlasts a restart names the address the account is kept at: $marks")
        assertEquals(s.copy.origin to r.userId, e.account(), "nothing of the deletion is finished: the account is still kept at the second address")
        val begun = EngineAccountSettings.deletionEntries(e.state.get(EngineAccountSettings.DELETION_KEY) ?: "[]").orEmpty()
        assertTrue(begun.none { it?.userId == r.userId }, "no deletion of the account is begun here, so no start finishes one")
        e.app.close()
        val asked = s.keysNotServedAtTheSecond()
        val next = s.process(from = e)
        next.unlockOnly()
        assertEquals(ActionResult.Ok, assertNotNull(next.app.content, "rig: the content is open at the second address").readSaveQueue(),
            "rig: the content read the extensions' queue")
        assertTrue(s.copyServer.keysAsked() > asked, "rig: the restarted process asked the second address for the account's keys, and had no answer")
        assertNull(next.queue.publication(), "after a restart, the account's key is not published at the address it is kept at")
    }

    private companion object {
        const val SECOND = "https://copy.example"
        const val OUTCOME = EngineAccountSettings.OUTCOME_UNKNOWN_KEY
    }
}
