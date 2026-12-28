package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A deletion's finish delayed to a start reads the former addresses its yes kept in its mark. An address among them that
 * has gained a pin since the yes is a server this device knows again, where the same account may be kept and live: a login
 * autofill caught for that account there stays. One under a former address that still has no pin goes with the deletion.
 * The notice's word that passkeys may be left still reads every former address the yes read, also one that has gained a
 * pin since: it says so exactly where a passkey of the account's id still waits on this device, and not where none does.
 *
 * The device keeps a passkey store, as a host whose AutoFill extension makes passkeys does, so the mark keeps its former
 * addresses when a start writes it again. The mark is one a stop after the yes leaves at the rig's address, naming as
 * former addresses a second address (which serves the same instance and the same accounts) and a third that never had a
 * pin. The account is kept at the second address now, with its pin. No road of the engine stages that whole history (a
 * yes while the second address had no pin, a stop, starts that could not read the session's record, then a sign-in at the
 * second address once its pin was set again), so the mark it leaves is written as the device keeps it; the start that
 * finishes it is the engine's own.
 */
class EngineDeletionFormerAddressPinnedSinceTest {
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

    /** A process of the app over [from]'s files and stores (a restart), or a first one; its content keeps [passkeys]. */
    private fun Servers.process(passkeys: InMemorySaveQueue, from: Env? = null): Env {
        val files = from?.files ?: RestoredStopRig.Files()
        val state = from?.state ?: MemoryDeviceState()
        val secure = from?.secure ?: MemoryDeviceState()
        val records = from?.records ?: RestoredStopRig.Records()
        val queue = from?.queue ?: InMemorySaveQueue()
        val consent = from?.consent ?: RestoredStopRig.Consent()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(home.origin to homeServer, copy.origin to copyServer)),
            state, secure, crypto, { home.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined,
            work = Dispatchers.Unconfined, cacheFiles = files, keepsAtRest = { consent.on },
            contentStores = ContentStores(crypto, records, queue, passkeys = passkeys), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return Env(home, homeServer, files, state, secure, records, queue, consent, app)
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

    /** The copies held, one `origin|userId` to a line. */
    private fun Env.held(): List<String> = state.get(EngineAppApi.HELD_KEY).orEmpty().split(Char(0x0A)).filter { it.isNotEmpty() }

    /** A login autofill caught for [userId] at [origin], as the extensions' queue keeps it: its id. */
    private fun Env.caught(origin: String, userId: String): String {
        val id = SaveQueue.newId(crypto)
        val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA"))
        assertTrue(queue.add(id, bytes), "rig: the login waits in the extensions' queue")
        return id
    }

    /** A passkey the AutoFill extension made for [userId] at [origin], as its outside reads; nothing here opens the seal. */
    private fun InMemorySaveQueue.plant(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertNotNull(PasskeyQueue.outside(bytes), "rig: the passkey's outside reads")
        assertTrue(add(PasskeyQueue.newId(crypto), bytes), "rig: the passkey waits")
    }

    /** Whether a passkey of [userId] waits in this store, under any address, as its outside reads. */
    private fun InMemorySaveQueue.holdsPasskeyOf(userId: String): Boolean =
        entries().values.any { PasskeyQueue.outside(it)?.userId == userId }

    /**
     * The record of deletions begun, with one mark of eleven fields: [userId]'s deletion at [origin], tied elsewhere, no
     * other account kept there, no caught login counted by its yes, passkeys it could not count, and [former] as the former
     * addresses its yes read.
     */
    private fun mark(origin: String, userId: String, former: List<String>): String =
        JsonArray(listOf(JsonArray(listOf(
            origin, userId, EMAIL, "tie:yes", "others:no", "", "counted:", "late:", "passkeys:?", "passkeysLate:",
            "former:" + former.joinToString(Char(0x0A).toString()),
        ).map { JsonPrimitive(it) }))).toString()

    /**
     * The account made at the rig's address; the platform lost the session's record, and the same account signed in at the
     * second address, which set its pin. Kept there now, and nothing is open over the queues. Answers the process and the
     * account's user id.
     */
    private suspend fun Servers.keptAtTheSecond(passkeys: InMemorySaveQueue): Pair<Env, String> {
        val made = process(passkeys)
        made.signUp()
        copy.accounts[EMAIL] = assertNotNull(home.accounts[EMAIL], "rig: the account made at the rig's address")
        made.app.lock()
        made.app.close()
        made.secure.set(SessionKeeper.KEY, null)
        val e = process(passkeys, from = made)
        e.signInAt(copy.origin)
        e.app.lock()
        assertEquals(VaultUnlockResult.DONE, e.app.unlock(assertNotNull(e.app.snapshot.locked, "rig: the lock screen is on show"), STRONG),
            "rig: unlocked with the password")
        val u = e.account().second
        assertEquals(copy.origin to u, e.account(), "rig: the account is kept at the second address")
        assertTrue(e.app.trust.pinState(copy.origin) != PinState.None, "rig: the second address has a pin")
        assertEquals(PinState.None, e.app.trust.pinState(NO_PIN), "rig: the third address has no pin")
        assertTrue(e.app.stores.keepsPasskeys, "rig: this device keeps a passkey store, so a start writes the mark again with its former addresses")
        e.app.close()
        return e to u
    }

    /** The mark of [userId]'s deletion at the rig's address, written as the device keeps it; then the next start over it. */
    private fun Servers.startOverTheMark(e: Env, userId: String, passkeys: InMemorySaveQueue): Env {
        val text = mark(home.origin, userId, listOf(copy.origin, NO_PIN))
        val m = assertNotNull(EngineAccountSettings.deletionEntries(text)?.singleOrNull(), "rig: the mark reads")
        assertEquals(listOf(copy.origin, NO_PIN), m.former, "rig: the mark names the second and the third address as former ones")
        e.state.set(EngineAccountSettings.DELETION_KEY, text)
        val next = process(passkeys, from = e)
        val begun = EngineAccountSettings.deletionEntries(next.state.get(EngineAccountSettings.DELETION_KEY) ?: "[]").orEmpty()
        assertTrue(begun.none { it?.userId == userId }, "rig: the start finished the deletion its mark names")
        return next
    }

    @Test fun aFormerAddressThatGainedAPinBeforeADelayedFinishKeepsTheCaughtLoginOfTheAccountKeptThere() = runBlocking<Unit> {
        val s = servers()
        val passkeys = InMemorySaveQueue()
        val (e, u) = s.keptAtTheSecond(passkeys)
        // A login caught for the account at the second address, and one under the third.
        val live = e.caught(s.copy.origin, u)
        val left = e.caught(NO_PIN, u)
        val next = s.startOverTheMark(e, u, passkeys)
        val ids = next.queue.entries().keys
        assertTrue(live in ids,
            "a login caught for the account kept at an address that gained a pin after the yes stays, also where the deletion is finished at a start")
        assertTrue(left !in ids, "a login under a former address that still has no pin goes with the deletion")
        assertTrue("${s.copy.origin}|$u" in next.held(), "the copy held at the address that gained a pin stays held: ${next.held()}")
    }

    /**
     * The account kept at the second address, a login caught for it under the third (so the finish at the start has a
     * notice to make), and, where [passkeyThere], a passkey the AutoFill extension made for it under the second, which the
     * yes could not count; then the start over the mark. Answers the notice the lock screen says, and whether a passkey of
     * the account still waits on this device after the start.
     */
    private suspend fun Servers.noticeAfterTheStart(passkeyThere: Boolean): Pair<AccountDeletedNotice, Boolean> {
        val passkeys = InMemorySaveQueue()
        val (e, u) = keptAtTheSecond(passkeys)
        e.caught(NO_PIN, u)
        if (passkeyThere) passkeys.plant(copy.origin, u)
        val next = startOverTheMark(e, u, passkeys)
        val locked = assertNotNull(next.app.snapshot.locked, "rig: the lock screen of the account kept at the second address is on show")
        val notice = assertNotNull(locked.accountDeleted, "rig: the lock screen says the deletion the start finished")
        return notice to passkeys.holdsPasskeyOf(u)
    }

    @Test fun aPasskeyOfTheAccountUnderAnAddressThatGainedAPinIsSaidAsMaybeLeft() = runBlocking<Unit> {
        val (notice, waits) = servers().noticeAfterTheStart(passkeyThere = true)
        assertTrue(waits, "rig: the yes could not count the passkeys, so none went, and the account's passkey still waits under the second address")
        assertEquals(waits, notice.passkeysMayBeLeft,
            "the notice says that passkeys may be left where a passkey of the account still waits on this device, also under a former address that has gained a pin since")
    }

    @Test fun noPasskeyOfTheAccountLeftIsNotSaidAsMaybeLeft() = runBlocking<Unit> {
        val (notice, waits) = servers().noticeAfterTheStart(passkeyThere = false)
        assertFalse(waits, "rig: no passkey of the account waits on this device")
        assertEquals(waits, notice.passkeysMayBeLeft,
            "the notice does not say that passkeys may be left where no passkey of the account waits on this device")
    }

    private companion object {
        const val SECOND = "https://copy.example"
        const val NO_PIN = "https://gone.example"
    }
}
