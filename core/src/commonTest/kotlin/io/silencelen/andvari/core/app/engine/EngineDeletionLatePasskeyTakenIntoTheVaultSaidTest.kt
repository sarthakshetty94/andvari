package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Delete account and a passkey the iPhone's AutoFill extension writes for the account while the server is asked: the
 * extension read the key before the deletion held it back. The open content reads the extensions' queues meanwhile and
 * takes the passkey into the vault, and the server takes it there, before it answers the deletion. The passkey then
 * goes with the account, its only copy in the vault, so the first screen's notice says that it came after the yes and
 * went, as it does for one that still waits when the deletion ends ([EngineDeletionLatePasskeysSaidTest]).
 */
class EngineDeletionLatePasskeyTakenIntoTheVaultSaidTest {
    private val crypto = createCryptoProvider()

    /** Whose passkeys wait, as (origin, user id), in order; an entry whose outside does not read is left out. */
    private fun InMemorySaveQueue.waiting(): List<Pair<String, String>> =
        entries().values.mapNotNull { PasskeyQueue.outside(it) }.map { it.origin to it.userId }.sortedBy { "${it.first}|${it.second}" }

    /** As [RestoredStopRig.env] makes a first process, its content handed [passkeys] as the extension's passkey store. */
    private fun envOver(passkeys: InMemorySaveQueue): Env {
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

    /** A passkey as the extension makes one for [SITE]: a new key pair, its private half in the record. */
    private fun passkey() = PasskeyRecord(
        credentialId = Bytes.toB64(crypto.randomBytes(16)), rpId = SITE, userHandle = Bytes.toB64(byteArrayOf(1, 2, 3)), userName = "ana@example.com",
        alg = -7, privateKey = P256.generate().let { k -> k.pkcs8().let { b -> Bytes.toB64(b).also { b.fill(0) } }.also { k.wipe() } }, createdAt = 1L,
    )

    @Test fun aPasskeyTheVaultTookWhileTheServerWasAskedIsSaidWhenItGoes() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys).ready()
        val u = e.account().second
        val screen = e.question()
        assertEquals(0, screen.queuedPasskeys, "rig: the yes counts no passkey")
        // The extension reads the account's key before the deletion holds it back.
        val key = assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        val c = assertNotNull(e.app.content, "rig: the vault and its content are open")
        val made = passkey()
        var landed = false
        var read: ActionResult? = null
        var leftTheStore = false
        var inTheVault = false
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            // The extension writes the passkey while the server is asked: after the yes was counted.
            landed = PasskeyQueue.enqueueOrWhy(passkeys, key, crypto, made, null, e.instance.now) == null
            // The open content reads the extensions' queues meanwhile, as it does after a sync or on a return to the app.
            read = c.readSaveQueue()
            leftTheStore = passkeys.waiting().none { it.second == u }
            inTheVault = made.credentialId in c.passkeyExcludes(SITE)
        }
        val result = e.app.settings.deleteAccount(screen, EMAIL, STRONG, null)
        assertTrue(landed, "rig: the passkey landed while the server was asked")
        assertEquals(ActionResult.Ok, read, "rig: the content read the queues while the server was asked")
        assertEquals(DeletionResult.DONE, result, "rig: the deletion is done")
        val said = assertNotNull(assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "rig: the first screen").accountDeleted, "rig: the deletion is said")
        // Whether the content took the passkey into the vault at that read, or left it waiting while the account's key was
        // held back, it came after the yes and goes with the account, so the notice says it. Where it went is in the message.
        val where = if (leftTheStore && inTheVault) "the vault took it" else if (leftTheStore) "it left the store" else "it stayed waiting"
        assertEquals(
            CopyKey.ACCOUNT_DELETED_LATE_PASSKEYS_ONE, said.latePasskeysLine?.key,
            "the passkey made after the yes went with the account, and the notice says so (at the content's read, $where)",
        )
        assertTrue(passkeys.waiting().none { it.second == u }, "the passkey made after the yes does not stay waiting on this device")
    }

    private companion object {
        /** The site the passkey is made for. */
        const val SITE = "example.com"
    }
}
