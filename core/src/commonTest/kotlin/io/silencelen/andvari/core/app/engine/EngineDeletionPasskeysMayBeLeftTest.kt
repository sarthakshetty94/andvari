package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.StrictSaveQueueStore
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The notice after a deletion says that passkeys from autofill may still be on this device where the deletion's removal
 * of them could not read their store at its end, or still found one of the account's there; where it removed every one
 * it found, it says nothing of them. Compiles only where the notice has its passkeys line.
 */
class EngineDeletionPasskeysMayBeLeftTest {
    private val crypto = createCryptoProvider()

    /** The passkey store, whose strict listing throws while [failing], and which keeps every entry while [refusing]. */
    private class Passkeys(val inner: InMemorySaveQueue = InMemorySaveQueue()) : SaveQueueStore by inner, StrictSaveQueueStore {
        var failing = false
        var refusing = false
        override fun entriesOrThrow(): Map<String, ByteArray> {
            if (failing) throw IllegalStateException("the store cannot be read now")
            return inner.entries()
        }

        override fun remove(id: String) {
            if (!refusing) inner.remove(id)
        }
    }

    private fun Passkeys.plant(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertNotNull(PasskeyQueue.outside(bytes), "rig: the outside reads")
        assertTrue(inner.add(PasskeyQueue.newId(crypto), bytes), "rig: the passkey waits")
    }

    /** As [RestoredStopRig.env] makes a first process, its content handed [passkeys] as the extension's passkey store. */
    private fun envOver(passkeys: SaveQueueStore): Env {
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

    private fun Env.said(): AccountDeletedNotice = assertNotNull(assertIs<EntryScreen.FirstRun>(app.snapshot.entry).accountDeleted, "the deletion is said")

    @Test fun theLineIsVoicesWordsAndStandsOnlyWhereSomeMayBeLeft() {
        val label = InstanceLabel("h.example", "https://h.example", ServerKind.PRIVATE_SERVER, selfNamed = true)
        assertNull(AccountDeletedNotice("alice@example.com", label).passkeysLine, "nothing said by default")
        val line = assertNotNull(AccountDeletedNotice("alice@example.com", label, passkeysMayBeLeft = true).passkeysLine)
        assertEquals(CopyKey.ACCOUNT_DELETED_PASSKEYS_MAYBE_LEFT, line.key)
        assertEquals(emptyList(), line.values)
        assertEquals(
            "Passkeys from autofill may still be on this device. They can't be used, so make sure you can sign in to their sites another way.",
            CopyKey.ACCOUNT_DELETED_PASSKEYS_MAYBE_LEFT.english,
        )
    }

    @Test fun aStoreThatCannotBeReadAtTheEndSaysPasskeysMayBeLeft() = runBlocking<Unit> {
        val passkeys = Passkeys()
        val e = envOver(passkeys).ready()
        val (o, u) = e.account()
        passkeys.plant(o, u)
        val screen = e.question()
        // Readable at the question and at the yes's count; not once the server is asked.
        e.server.during[WireRoute.ACCOUNT_DELETE] = { passkeys.failing = true }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null))
        assertEquals(CopyKey.ACCOUNT_DELETED_PASSKEYS_MAYBE_LEFT, e.said().passkeysLine?.key, "the removal could not tell: they may be left")
        assertEquals(1, passkeys.inner.entries().size, "a store that cannot be read loses nothing")
    }

    @Test fun aRemovalTheStoreRefusesSaysPasskeysMayBeLeft() = runBlocking<Unit> {
        val passkeys = Passkeys()
        val e = envOver(passkeys).ready()
        val (o, u) = e.account()
        passkeys.plant(o, u)
        passkeys.refusing = true
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(e.question(), EMAIL, STRONG, null))
        assertEquals(CopyKey.ACCOUNT_DELETED_PASSKEYS_MAYBE_LEFT, e.said().passkeysLine?.key, "one is still found: it may be left")
    }

    @Test fun aRemovalOfEveryOneSaysNothingOfThem() = runBlocking<Unit> {
        val passkeys = Passkeys()
        val e = envOver(passkeys).ready()
        val (o, u) = e.account()
        passkeys.plant(o, u)
        passkeys.plant(o, u)
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(e.question(), EMAIL, STRONG, null))
        assertNull(e.said().passkeysLine, "every one went: nothing to say")
        assertTrue(passkeys.inner.entries().isEmpty())
    }
}
