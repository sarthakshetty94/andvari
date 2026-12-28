package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Every keeping that ContentStores makes reaches the extensions' queue through a queue that answers whether a key is held
 * now. The content asks it before it saves by itself what waits in the queue, so a keeping whose queue could not answer
 * would let a waiting login into the vault while an account's deletion is asked of its server. Each road that makes a
 * keeping is read here: a copy allowed with its records on disk, no copy allowed, no disk, and the policy's wipe on disk
 * and in memory. On each, the queue says that no key is held before a hold, that one is held while the hold stands, and
 * that none is once the hold is let go.
 */
class ContentKeepingsCarryTheHeldKeyQueueTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://vault.example.com"
    private val alice = "55555555-5555-4555-8555-555555555555"

    private class Disk : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
    }

    private fun account(userId: String): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = crypto.boxKeypairFromSeed(seed)
        val personal = "44444444-4444-4444-8444-444444444444"
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(userId, Bytes.toB64(identity.publicKey), "instance", personal, 0), "00".repeat(32))
        return OpenedAccount(userId, ByteArray(32) { 1 }, identity, crypto.signKeypairFromSeed(seed), genesis, personal, ByteArray(32) { 7 })
    }

    /** The queue the keeping carries answers for the stores that made it: before a hold, while it stands, and once it is let go. */
    private fun answersForItsStores(stores: ContentStores, keeping: ContentKeeping, road: String) {
        val queue = assertNotNull(keeping.queue as? ContentStores.HeldKeyQueue, "$road: the keeping's queue answers whether a key is held")
        assertFalse(queue.keyHeld(), "$road: no hold stands, so no key is held")
        val hold = stores.holdKey(origin, alice)
        assertTrue(queue.keyHeld(), "$road: while the hold stands, the key is held")
        stores.releaseKey(hold, publishAgain = false)
        assertFalse(queue.keyHeld(), "$road: once the hold is let go, no key is held")
    }

    @Test fun aKeepingWithACopyAllowedOnDiskCarriesTheQueueThatAnswers() {
        val stores = ContentStores(crypto, Disk(), InMemorySaveQueue())
        answersForItsStores(stores, stores.keeping(account(alice), origin, offlineCacheAllowed = true), "a copy allowed, its records on disk")
    }

    @Test fun aKeepingWithNoCopyAllowedCarriesTheQueueThatAnswers() {
        val stores = ContentStores(crypto, Disk(), InMemorySaveQueue())
        answersForItsStores(stores, stores.keeping(account(alice), origin, offlineCacheAllowed = false), "no copy allowed, its records in memory")
    }

    @Test fun aKeepingWithNoDiskCarriesTheQueueThatAnswers() {
        val stores = ContentStores(crypto, null, InMemorySaveQueue())
        answersForItsStores(stores, stores.keeping(account(alice), origin, offlineCacheAllowed = true), "no disk, its records in memory")
    }

    @Test fun aKeepingForThePolicysWipeOnDiskCarriesTheQueueThatAnswers() {
        val stores = ContentStores(crypto, Disk(), InMemorySaveQueue())
        answersForItsStores(stores, stores.keepingForWipe(account(alice), origin), "the policy's wipe, its records on disk")
    }

    @Test fun aKeepingForThePolicysWipeInMemoryCarriesTheQueueThatAnswers() {
        val stores = ContentStores(crypto, null, InMemorySaveQueue())
        answersForItsStores(stores, stores.keepingForWipe(account(alice), origin), "the policy's wipe, its records in memory")
    }
}
