package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.SaveKeyPublication
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * While an account's deletion is asked of its server, the account's key is held, and a read of what the extensions left
 * in their queues saves nothing by itself and takes no waiting passkey. Each reader asks once, after its listing, whether
 * it may: ContentSaves.sync asks mayApply before it saves a caught login, and ContentPasskeys.read asks mayTake before it
 * takes a waiting passkey. An answer of no, or an ask that throws, leaves every entry as it was. Beside each, a later read
 * of the same entries whose ask says yes saves them, so what was left waits and is not lost.
 */
class HeldReadFailsClosedTest {
    private val seed = ByteArray(32) { 4 }

    private fun unlock(r: ItemRig): OpenedAccount {
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private fun copyOf(entries: Map<String, ByteArray>): Map<String, List<Byte>> = entries.mapValues { it.value.toList() }

    // ---- caught logins: ContentSaves.sync and its mayApply ----

    /** The caught logins' reader as the content builds it, over the engine's own source, noting each password it writes. */
    private class Logins(val r: ItemRig, account: OpenedAccount) {
        val queue = InMemorySaveQueue()
        val written = ArrayList<String>()
        private val source = EngineContentSource(r.engine)
        val saves = ContentSaves(
            queue, InMemoryFillSnapshots(), LocalRecords(account, r.crypto), source, r.crypto, { r.now },
            write = { itemId, doc, vaultId, newItemId ->
                written += doc.login?.password.orEmpty()
                source.save(itemId, doc, vaultId, emptyList(), null, newItemId, null)
            },
            remove = { itemId -> source.remove(itemId) },
            personalWritable = { true },
            vaultName = { null },
            alive = { true },
            dropped = {},
        )
    }

    /** What one read of the caught logins answered, and how many logins it had listed at each ask. */
    private class LoginRead(val answer: ContentSaves.QueueRead, val listedAtAsk: List<Int>)

    /** A login caught at shop.test waits in the queue, sealed to the key the reader published at its first read. */
    private suspend fun caughtLogin(r: ItemRig): Logins {
        r.server.echo = true
        r.engine.sync()
        val l = Logins(r, unlock(r))
        // The first read publishes the key, runCatching { queue.publish(publication) }, finds nothing waiting, and answers:
        // if (unreadable) QueueRead.ENTRIES_REMOVED else QueueRead.READ
        assertEquals(ContentSaves.QueueRead.READ, l.saves.sync(ORIGIN, allowed = true, mayApply = { true }), "the first read finds nothing waiting")
        // SaveQueue.enqueue seals to the key published, so the login is taken into the queue.
        assertEquals(SaveQueued.QUEUED, SaveQueue.enqueue(l.queue, r.crypto, "https://shop.test/login", "ana", PASSWORD, r.now, "safari"), "the login is caught")
        return l
    }

    /** One read of the caught logins whose ask answers as hold does. */
    private suspend fun readLogins(l: Logins, hold: () -> Boolean): LoginRead {
        val listedAtAsk = ArrayList<Int>()
        val answer = l.saves.sync(ORIGIN, allowed = true, mayApply = {
            listedAtAsk += l.saves.pendingViews().size
            hold()
        })
        return LoginRead(answer, listedAtAsk)
    }

    /** Nothing of the caught login is saved: it waits in the queue byte for byte, listed for the person. */
    private fun assertLoginWaits(r: ItemRig, l: Logins, kept: Map<String, List<Byte>>, read: LoginRead, road: String) {
        // ContentSaves.sync asks once, after the loop that lists each login: if (runCatching { mayApply() }.getOrDefault(false)) applyAll()
        assertEquals(listOf(1), read.listedAtAsk, "$road: the ask comes once, with the caught login already listed")
        // Without a yes that line never runs applyAll, so writeCapture never calls write(null, doc, personal, itemId):
        // nothing is written, and nothing reaches the vault.
        assertTrue(l.written.isEmpty(), "$road: nothing is written")
        assertTrue(r.engine.items().isEmpty(), "$road: the vault holds no login")
        // Nor does finish run: runCatching { queue.remove(queueId) }
        assertEquals(kept, copyOf(l.queue.map), "$road: the entry waits in the queue byte for byte")
        // The loop before the ask lists it: Pending(login, personalTarget(vault, login), reason)
        assertEquals(1, l.saves.pendingViews().size, "$road: the caught login is listed for the person")
        // Nor does finish list it as saved: record.settled()
        assertTrue(l.saves.appliedViews().isEmpty(), "$road: nothing is listed as saved by itself")
        // The answer: if (unreadable) QueueRead.ENTRIES_REMOVED else QueueRead.READ
        assertEquals(ContentSaves.QueueRead.READ, read.answer, "$road: the read answers as a read")
    }

    /** The opposite: a later read whose ask says yes saves the same login, and its entry goes. */
    private suspend fun assertLaterYesSavesIt(r: ItemRig, l: Logins) {
        val read = readLogins(l) { true }
        // A yes at the same line runs applyAll: if (runCatching { mayApply() }.getOrDefault(false)) applyAll()
        assertEquals(listOf(1), read.listedAtAsk, "a yes: the ask comes once, with the caught login already listed")
        // applyAll, then writeCapture: write(null, doc, personal, itemId)
        assertEquals(listOf(PASSWORD), l.written, "a yes: the caught login is written")
        assertEquals(listOf(PASSWORD), r.engine.items().map { r.engine.open(it.itemId)?.doc?.login?.password }, "a yes: the vault holds it")
        // finish, once the vault shows the login: runCatching { queue.remove(queueId) }
        assertTrue(l.queue.map.isEmpty(), "a yes: its entry leaves the queue")
        // finish: pending.remove(queueId)
        assertTrue(l.saves.pendingViews().isEmpty(), "a yes: it is no longer listed as waiting")
        // finish lists it as saved: record.settled()
        assertEquals(listOf("shop.test"), l.saves.appliedViews().map { it.host }, "a yes: it is listed as saved by itself")
        // The answer: if (unreadable) QueueRead.ENTRIES_REMOVED else QueueRead.READ
        assertEquals(ContentSaves.QueueRead.READ, read.answer, "a yes: the read answers as a read")
    }

    @Test
    fun aCaughtLogin_whoseAskThrows_isNotSaved_andALaterYesSavesIt() = runBlocking<Unit> {
        val r = ItemRig()
        val l = caughtLogin(r)
        val kept = copyOf(l.queue.map)
        // A throw counts as no: runCatching { mayApply() }.getOrDefault(false)
        assertLoginWaits(r, l, kept, readLogins(l) { throw IllegalStateException("the hold could not be read") }, "an ask that throws")
        assertLaterYesSavesIt(r, l)
    }

    @Test
    fun aCaughtLogin_whoseAskSaysNo_isNotSaved_andALaterYesSavesIt() = runBlocking<Unit> {
        val r = ItemRig()
        val l = caughtLogin(r)
        val kept = copyOf(l.queue.map)
        assertLoginWaits(r, l, kept, readLogins(l) { false }, "an ask that says no")
        assertLaterYesSavesIt(r, l)
    }

    // ---- waiting passkeys: ContentPasskeys.read and its mayTake ----

    /** The passkeys' store, counting its listings and noting each entry removed. */
    private class Waiting : SaveQueueStore {
        val store = InMemorySaveQueue()
        val removals = ArrayList<String>()
        var listings = 0
        val map get() = store.map
        override fun publication(): ByteArray? = store.publication()
        override fun publish(bytes: ByteArray?) = store.publish(bytes)
        override fun entries(): Map<String, ByteArray> {
            listings++
            return store.entries()
        }
        override fun add(id: String, bytes: ByteArray): Boolean = store.add(id, bytes)
        override fun remove(id: String) {
            removals += id
            store.remove(id)
        }
        override fun clear() = store.clear()
        override fun count(): Int = store.count()
    }

    /** The crypto provider, counting the sealed entries it opens. */
    private class Opening(val inner: CryptoProvider) : CryptoProvider by inner {
        var opened = 0
        override fun sealOpen(publicKey: ByteArray, privateKey: ByteArray, sealed: ByteArray): ByteArray {
            opened++
            return inner.sealOpen(publicKey, privateKey, sealed)
        }
    }

    /** A personal vault as the read sees it: each passkey saved is taken by the server at once. */
    private class Vault {
        val saved = ArrayList<String>()
        val taken = ArrayList<PasskeyRecord>()
        fun held(pk: PasskeyRecord): ContentPasskeys.Held = if (pk in taken) ContentPasskeys.Held.TAKEN else ContentPasskeys.Held.NO
        fun save(pk: PasskeyRecord): ActionResult {
            saved += pk.credentialId
            taken += pk
            return ActionResult.Ok
        }
    }

    /** What one read of the waiting passkeys did. */
    private class PasskeyRead(val listedAtAsk: List<Int>, val opened: Int, val judged: List<String>, val saved: List<String>, val removed: List<String>)

    private fun publication(r: ItemRig): ByteArray = Json.encodeToString(
        SaveKeyPublication.serializer(),
        SaveKeyPublication(origin = ORIGIN, userId = r.userId, identityPub = Bytes.toB64(r.crypto.boxKeypairFromSeed(seed).publicKey)),
    ).encodeToByteArray()

    private fun record(r: ItemRig, handle: ByteArray) = PasskeyRecord(
        credentialId = Bytes.toB64(r.crypto.randomBytes(16)), rpId = "example.com", userHandle = Bytes.toB64(handle), userName = "ana@example.com",
        alg = -7, privateKey = P256.generate().let { k -> k.pkcs8().let { b -> Bytes.toB64(b).also { b.fill(0) } }.also { k.wipe() } }, createdAt = 1L,
    )

    private fun put(r: ItemRig, w: Waiting, pk: PasskeyRecord, at: Long, id: String) {
        val mint: () -> String = { id }
        // PasskeyQueue.enqueueOrWhy answers null once the entry is filed.
        assertEquals(null, PasskeyQueue.enqueueOrWhy(w, publication(r), r.crypto, pk, "https://example.com/join", at, mint), "the passkey waits in its own entry")
    }

    /** Two passkeys of two users, each waiting in its own entry, the first made earlier. */
    private fun twoWaiting(r: ItemRig, w: Waiting): List<PasskeyRecord> {
        val first = record(r, byteArrayOf(1, 2, 3))
        val second = record(r, byteArrayOf(9))
        put(r, w, first, r.now - 2_000, FIRST)
        put(r, w, second, r.now - 1_000, SECOND)
        return listOf(first, second)
    }

    /** One read of the waiting passkeys, over a fresh unlock of the same account, whose ask answers as hold does. */
    private suspend fun readPasskeys(r: ItemRig, w: Waiting, hold: () -> Boolean): PasskeyRead {
        val listedBefore = w.listings
        val removedBefore = w.removals.size
        val listedAtAsk = ArrayList<Int>()
        val judged = ArrayList<String>()
        val opening = Opening(r.crypto)
        val v = Vault()
        ContentPasskeys(w, LocalRecords(unlock(r), opening)).read(
            ORIGIN,
            { true },
            { pk ->
                judged += pk.credentialId
                v.held(pk)
            },
            mayTake = {
                listedAtAsk += w.listings - listedBefore
                hold()
            },
        ) { pk, _ -> v.save(pk) }
        return PasskeyRead(listedAtAsk, opening.opened, judged, v.saved, w.removals.drop(removedBefore))
    }

    /** A read whose ask did not say yes: asked once, after its one listing, and nothing opened, judged, saved or removed. */
    private fun assertNothingTaken(w: Waiting, kept: Map<String, List<Byte>>, read: PasskeyRead, road: String) {
        // ContentPasskeys.read lists first, store.entriesStrict(), then asks once: if (!runCatching { mayTake() }.getOrDefault(false)) return
        assertEquals(listOf(1), read.listedAtAsk, "$road: the ask comes once, after the one listing")
        // That return comes before the loop that opens each entry: when (val o = open(here, bytes))
        assertEquals(0, read.opened, "$road: no entry is opened")
        // and before the vault is asked about a passkey: when (held(passkey))
        assertTrue(read.judged.isEmpty(), "$road: the vault is asked about no passkey")
        // and before a save: Held.NO -> when (save(passkey, waiting.site))
        assertTrue(read.saved.isEmpty(), "$road: no passkey is saved")
        // and before a removal: runCatching { store.remove(id) }
        assertTrue(read.removed.isEmpty(), "$road: no entry is removed")
        // The same return leaves the store as the listing found it.
        assertEquals(kept, copyOf(w.map), "$road: every entry waits byte for byte")
    }

    /** The opposite: a later read whose ask says yes takes each passkey, saves it, and removes its entry once the vault holds it. */
    private suspend fun assertLaterYesTakesThem(r: ItemRig, w: Waiting, made: List<PasskeyRecord>) {
        val read = readPasskeys(r, w) { true }
        // A yes at the same line goes on: if (!runCatching { mayTake() }.getOrDefault(false)) return
        assertEquals(listOf(1), read.listedAtAsk, "a yes: the ask comes once, after the one listing")
        // The loop opens each entry: when (val o = open(here, bytes))
        assertEquals(2, read.opened, "a yes: each entry is opened")
        // The vault is asked about each: when (held(passkey))
        assertEquals(made.map { it.credentialId }.toSet(), read.judged.toSet(), "a yes: the vault is asked about each passkey")
        // Each is saved, oldest first by the time it was made: Held.NO -> when (save(passkey, waiting.site))
        assertEquals(made.map { it.credentialId }, read.saved, "a yes: each passkey is saved, oldest first")
        // Each entry goes once the vault holds its passkey as taken: runCatching { store.remove(id) }
        assertEquals(listOf(FIRST, SECOND), read.removed, "a yes: each entry is removed once the vault holds its passkey")
        assertTrue(w.map.isEmpty(), "a yes: no entry is left")
    }

    @Test
    fun waitingPasskeys_whoseAskSaysNo_areNotOpenedSavedOrRemoved_andALaterYesTakesThem() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting()
        val made = twoWaiting(r, w)
        val kept = copyOf(w.map)
        assertNothingTaken(w, kept, readPasskeys(r, w) { false }, "an ask that says no")
        assertLaterYesTakesThem(r, w, made)
    }

    @Test
    fun waitingPasskeys_whoseAskThrows_areNotOpenedSavedOrRemoved_andALaterYesTakesThem() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting()
        val made = twoWaiting(r, w)
        val kept = copyOf(w.map)
        // A throw counts as no, and the read does not pass it on: runCatching { mayTake() }.getOrDefault(false)
        assertNothingTaken(w, kept, readPasskeys(r, w) { throw IllegalStateException("the hold could not be read") }, "an ask that throws")
        assertLaterYesTakesThem(r, w, made)
    }

    private companion object {
        const val ORIGIN = "https://vault.example.com"
        const val PASSWORD = "s3cret"
        val FIRST = "p-" + "a".repeat(32)
        val SECOND = "p-" + "b".repeat(32)
    }
}
