package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.StrictRecordStore
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The rig of the forgetting roads' cases over a note of what a lock cut short, for an account whose vault is not open: the
 * note's own record written at rest as a lock leaves it, with no holder of it in memory; the session's account still held
 * at a former address of its server, which keeps no pin, as a followed move leaves it before its carry; a moved server's
 * new address that this device pins already, with another account's copy held there; and the rig's records with one
 * record there but unreadable.
 */
internal object ForgettingRoadsNoteRig {
    val crypto = createCryptoProvider()

    /** A former address of the session's server: the account is held there, and no pin is kept there. */
    val former: String = OriginCanon.canonicalOrigin("https://former.example")

    /** A moved server's new address, which this device pins already. */
    const val MOVED = "https://moved.example"

    /** The account whose copy is held at [MOVED]. */
    const val THERE = "0d0d0d0d-0000-4000-8000-000000000004"

    /** The name of the own record of the note of [userId] at [origin]. */
    fun noteName(origin: String, userId: String): String = ItemCacheNames.keptPrefix(crypto, origin, userId) + ContentStores.UNSAVED

    /** A note of [userId] at [origin] at rest, holding one save that was not kept, with no holder of it in memory. */
    fun Env.noteAt(origin: String, userId: String) {
        val bytes = UnsavedAtLock.encode(UnsavedAtLock.AtRest(1, 0, 0, emptyList()))
        assertTrue(records.record(noteName(origin, userId)).write(bytes), "rig: the note is at rest")
        assertNotNull(note(origin, userId), "rig: the note reads back")
    }

    /** The own record of the note of [userId] at [origin], as it lies at rest; null where it is not there. */
    fun Env.note(origin: String, userId: String): ByteArray? = records.record(noteName(origin, userId)).read()

    /** A vault open with its copy at rest, whose server answers the deletion's preview and its request. */
    suspend fun Env.readyForDeletion(): Env {
        copyAtRest()
        val personal = assertNotNull(app.keeper.established?.account?.personalVaultId)
        server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        return this
    }

    /** The deletion's screen, opened and on show. */
    suspend fun Env.deletionScreen(): DeletionScreen {
        assertEquals(PlainResult.DONE, app.settings.openDeletion(), "rig: the deletion's screen opens")
        return assertNotNull(app.snapshot.account?.deletion, "rig: the deletion's screen is on show")
    }

    class Bed(val e: Env, val store: PinStore)

    /** The operator signs the next card of [s]'s chain, at [origin]. */
    private fun nextCard(s: FakeInstance, origin: String) {
        s.cards += io.silencelen.andvari.core.trust.InstanceCard.sign(
            crypto, s.operatorSign,
            io.silencelen.andvari.core.trust.CardFields(
                s.instanceId, s.cards.size.toLong(), io.silencelen.andvari.core.trust.SignedFrame.hash(crypto, s.cards.last()), origin, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", io.silencelen.andvari.core.crypto.Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp,
                s.now - 10_000 + s.cards.size * 1_000L,
            ),
        )
    }

    /**
     * A session with its copy at rest; this device pins a server at [MOVED] and holds another account's copy there, with
     * nothing waiting in it; the session's server signs a move there.
     */
    fun bed(): Bed = runBlocking {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val store = PinStore(e.state)
        store.put(assertNotNull(store.get(e.server.origin)).copy(origin = MOVED, instanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"))
        e.files.open(EngineVault.cacheName(e.app, MOVED, THERE), THERE).close()
        e.app.noteHeld(MOVED, THERE)
        nextCard(e.server.instance, MOVED)
        Bed(e, store)
    }

    /** The card on show, refreshed and a follow tried: refused because this device pins the new address already. */
    suspend fun Bed.pinnedThere(): InstanceCardState.Moved {
        (e.app.instance as EngineInstance).refresh()
        val first = assertIs<InstanceCardState.Moved>(e.app.snapshot.instance!!.card)
        assertEquals(MoveResult.ALREADY_PINNED_THERE, e.app.instance.followMove(first))
        return onShow()
    }

    fun Bed.onShow(): InstanceCardState.Moved {
        val card = assertIs<InstanceCardState.Moved>(e.app.snapshot.instance!!.card)
        assertTrue(card.alreadyPinnedThere)
        assertEquals(MOVED, card.toOrigin)
        return card
    }

    /** A record that is there but cannot be read: its plain read answers null, as every host's does for such a file, and its strict read throws. */
    object Unreadable : FillSnapshotStore, StrictRecordStore {
        override fun write(bytes: ByteArray): Boolean = false
        override fun read(): ByteArray? = null
        override fun readOrThrow(): ByteArray? = throw IllegalStateException("there, but it cannot be read")
        override fun delete() {}
    }

    /** The rig's records, with the record named [broken] (none while it is null) in place of [Unreadable]. */
    class Storage(val inner: RestoredStopRig.Records = RestoredStopRig.Records()) : KeptStorage by inner {
        var broken: String? = null

        override fun record(name: String): FillSnapshotStore = if (name == broken) Unreadable else inner.record(name)
    }

    /** As [RestoredStopRig.env] makes a first process, its content's records read through [storage]. */
    fun envOver(storage: Storage): Env {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, storage, queue), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return Env(instance, server, files, state, secure, storage.inner, queue, consent, app, stop)
    }
}
