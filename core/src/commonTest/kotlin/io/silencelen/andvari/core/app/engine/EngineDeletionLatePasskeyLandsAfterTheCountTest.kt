package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Delete account and a passkey the iPhone's AutoFill extension writes while the server is asked: the extension read
 * the key the extensions seal to before the deletion held it back, so its entry still lands. Written in the hook of
 * the deletion's request, the entry is in the store while the server holds the request. That is after the yes was
 * counted, since the deletion counts what waits before it sends the request.
 *
 * [EngineDeletionLatePasskeysSaidTest] builds on this and cannot be compiled where a deletion counts no passkeys. This
 * class makes only calls that such code has too, so it holds there as well.
 */
class EngineDeletionLatePasskeyLandsAfterTheCountTest {
    private val crypto = createCryptoProvider()

    /** A passkey waiting for [userId] at [origin], as its outside reads; nothing here opens the seal. */
    private fun InMemorySaveQueue.plant(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertNotNull(PasskeyQueue.outside(bytes), "rig: the outside reads")
        assertTrue(add(PasskeyQueue.newId(crypto), bytes), "rig: the passkey waits")
    }

    private fun List<Pair<String, String>>.inOrder(): List<Pair<String, String>> = sortedBy { "${it.first}|${it.second}" }

    /** Whose passkeys wait, as (origin, user id), in order; an entry whose outside does not read is left out. */
    private fun InMemorySaveQueue.waiting(): List<Pair<String, String>> =
        entries().values.mapNotNull { PasskeyQueue.outside(it) }.map { it.origin to it.userId }.inOrder()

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

    @Test fun aPasskeyWrittenWhileTheServerIsAskedLandsAfterTheYesWasCounted() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys).ready()
        val (o, u) = e.account()
        passkeys.plant(o, u)
        val screen = e.question()
        var during = -1
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            passkeys.plant(o, u)
            during = passkeys.waiting().count { it.second == u }
        }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "rig: the deletion is done")
        assertEquals(2, during, "the second passkey landed while the request was out: after the yes's count, which read one")
    }
}
