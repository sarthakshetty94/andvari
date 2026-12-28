package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.StrictSaveQueueStore
import io.silencelen.andvari.core.app.engine.EngineAccountSettings.Companion.DeletionMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Delete account where a passkey of the account waits at a former address of its server (an address a followed move
 * left the account held at, where no pin stands), and the yes could not count the passkeys, so none goes. The first
 * finish reads that address, finds the passkey and says that passkeys may still be on this device; then its end lets go
 * of the address in the list of held accounts, and a stop cuts the deletion there, before its mark goes. The next start
 * finishes the deletion from the mark. The passkey still waits at the former address, so that start's notice says too
 * that passkeys may still be on this device: a passkey left here is never left unsaid.
 */
class EngineDeletionPasskeyAtAFormerAddressSaidTest {
    private val crypto = createCryptoProvider()

    /** A passkey waiting for [userId] at [origin], as its outside reads; nothing here opens the seal. */
    private fun InMemorySaveQueue.plant(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertNotNull(PasskeyQueue.outside(bytes), "rig: the outside reads")
        assertTrue(add(PasskeyQueue.newId(crypto), bytes), "rig: the passkey waits")
    }

    /** Whose passkeys wait, as (origin, user id), in order; an entry whose outside does not read is left out. */
    private fun InMemorySaveQueue.waiting(): List<Pair<String, String>> =
        entries().values.mapNotNull { PasskeyQueue.outside(it) }.map { it.origin to it.userId }.sortedBy { "${it.first}|${it.second}" }

    /** Whether this text of the list of held accounts has the line of [userId] at [origin]. */
    private fun String?.holds(origin: String, userId: String): Boolean = orEmpty().split('\n').any { it == "$origin|$userId" }

    /** The passkey store over [inner], whose strict listing throws while [failing]: no count can read it then. */
    private class Unreadable(val inner: InMemorySaveQueue = InMemorySaveQueue()) : SaveQueueStore by inner, StrictSaveQueueStore {
        var failing = false
        override fun entriesOrThrow(): Map<String, ByteArray> {
            if (failing) throw IllegalStateException("the store cannot be read now")
            return inner.entries()
        }
    }

    /** As [RestoredStopRig.env] makes a first process, its content handed [passkeys], a store of any kind, as the extension's passkey store. */
    private fun envOverStore(passkeys: SaveQueueStore): Env {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, records, queue, passkeys = passkeys), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return Env(instance, server, files, state, secure, records, queue, consent, app, stop)
    }

    /** The next process over [from]'s server, files and stores, its content handed the same [passkeys]. */
    private fun nextOverStore(from: Env, passkeys: SaveQueueStore): Env {
        from.server.sent.clear()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(from.instance.origin to from.server)),
            RestoredStopRig.Stoppable(from.state, stop), RestoredStopRig.Stoppable(from.secure, stop), crypto,
            { from.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = from.files, keepsAtRest = { from.consent.on }, contentStores = ContentStores(crypto, from.records, from.queue, passkeys = passkeys), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return Env(from.instance, from.server, from.files, from.state, from.secure, from.records, from.queue, from.consent, app, stop)
    }

    /** A vault open with its copy at rest, whose server answers the deletion's preview and its request. */
    private suspend fun Env.ready(): Env {
        copyAtRest()
        val personal = assertNotNull(app.keeper.established?.account?.personalVaultId)
        server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        return this
    }

    private suspend fun Env.question(): DeletionScreen {
        assertEquals(PlainResult.DONE, app.settings.openDeletion())
        return assertNotNull(app.snapshot.account?.deletion)
    }

    @Test fun aPasskeyAtAFormerAddressIsSaidByTheNextStartWhereAStopCameAfterTheEndLetGoOfThatAddress() = runBlocking<Unit> {
        val passkeys = Unreadable()
        val e = envOverStore(passkeys).ready()
        val (o, u) = e.account()
        // A followed move left the account held at its former address too, where no pin stands, and a passkey of the
        // account waits there.
        e.state.set(EngineAppApi.HELD_KEY, listOfNotNull(e.state.get(EngineAppApi.HELD_KEY), "$FORMER|$u").joinToString("\n"))
        assertEquals(listOf(FORMER), e.app.formerAddresses(o, u), "rig: the question reads the former address")
        passkeys.inner.plant(FORMER, u)
        // The store cannot be read at the question or at the yes's count: the yes cannot count the passkeys, so none goes.
        passkeys.failing = true
        val screen = e.question()
        assertNull(screen.queuedPasskeys, "rig: the question cannot tell whether passkeys wait")
        // Readable again while the server is asked, so the finish's reads can be done.
        e.server.during[WireRoute.ACCOUNT_DELETE] = { passkeys.failing = false }
        // The process stops right after the list of held accounts is written without the former address: every later
        // write is refused.
        e.stop.after = { key, value -> key == EngineAppApi.HELD_KEY && !value.holds(FORMER, u) }
        runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        assertTrue(e.stop.stopped, "rig: the process stopped once the list of held accounts let go of the former address")
        assertNotNull(e.state.get(EngineAccountSettings.DELETION_KEY), "rig: the stop came before the deletion's mark went")
        assertFalse(e.state.get(EngineAppApi.HELD_KEY).holds(FORMER, u), "rig: the list of held accounts no longer names the former address")
        assertEquals(listOf(OriginCanon.canonicalOrigin(FORMER) to u), passkeys.inner.waiting(), "rig: the passkey still waits at the former address")
        runCatching { e.app.close() }
        val next = nextOverStore(e, passkeys)
        val first = assertIs<EntryScreen.FirstRun>(next.app.snapshot.entry, "rig: the next start shows the first screen")
        val left = next.state.get(EngineAccountSettings.DELETION_KEY)
        assertTrue(
            left == null || EngineAccountSettings.deletionEntries(left) == emptyList<DeletionMark?>(),
            "rig: the next start finished the deletion, so no mark of it is left: $left",
        )
        assertTrue(
            first.accountDeleted?.lines.orEmpty().any { it.key == CopyKey.ACCOUNT_DELETED_PASSKEYS_MAYBE_LEFT },
            "the passkey still waits at the former address, so the next start says that passkeys may still be on this device",
        )
    }

    private companion object {
        /** The address the account was held at before a followed move: no pin stands there. */
        const val FORMER = "https://old.example.com"
    }
}
