package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A login or a passkey from autofill that came in after the yes to Delete account is said only by the deletion's notice. The
 * app stops before anything draws that notice: the next start says it, on the first screen. Where nothing came late and no
 * passkey may be left, nothing is owed, and the next start says nothing of the deletion.
 */
class EngineDeletionNoticeOutlivesTheProcessTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))

    /** The account's key as the extensions' road reads it before the yes. */
    private fun Env.keyBeforeTheYes(): ByteArray = assertNotNull(queue.publication(), "rig: the account's key is published before the yes")

    /** A login whose capture began before the yes, sealed to [key], the key it read then: its entry lands now, after the count. */
    private fun Env.captureBegunBefore(key: ByteArray, user: String): SaveQueued =
        ContentCapture.queue(KeyReadBefore(queue, key), crypto, site, "$user@example.com", "secret-$user", instance.now)

    /** [inner] as a capture that read [key] before the yes sees it: that key published, the entries the queue's own. */
    private class KeyReadBefore(private val inner: SaveQueueStore, private val key: ByteArray) : SaveQueueStore by inner {
        override fun publication(): ByteArray? = key
    }

    /** A passkey waiting for [userId] at [origin], as its outside reads; nothing here opens the seal. */
    private fun InMemorySaveQueue.plant(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertNotNull(PasskeyQueue.outside(bytes), "rig: the outside reads")
        assertTrue(add(PasskeyQueue.newId(crypto), bytes), "rig: the passkey waits")
    }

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

    /** The next process over [from]'s server, files and stores, its content handed the same [passkeys]. */
    private fun nextOver(from: Env, passkeys: InMemorySaveQueue): Env {
        from.server.sent.clear()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(from.instance.origin to from.server)),
            RestoredStopRig.Stoppable(from.state, stop), RestoredStopRig.Stoppable(from.secure, stop), crypto,
            { from.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = from.files, keepsAtRest = { from.consent.on }, contentStores = ContentStores(crypto, from.records, from.queue, passkeys = passkeys), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return Env(from.instance, from.server, from.files, from.state, from.secure, from.records, from.queue, from.consent, app, stop)
    }

    /** A session with its copy at rest, whose server answers the deletion's preview and its request. */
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

    /** The first screen a start shows. */
    private fun Env.firstScreen(): EntryScreen.FirstRun = assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "rig: the start shows the first screen")

    /** The record of deletions begun names no deletion still to finish. */
    private fun Env.noMarkLeft(): Boolean =
        EngineAccountSettings.deletionEntries(state.get(EngineAccountSettings.DELETION_KEY) ?: "[]").orEmpty().isEmpty()

    @Test fun aLoginThatCameAfterTheYesIsSaidAtTheNextStartWhereTheAppStoppedBeforeTheNoticeWasDrawn() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val screen = e.question()
        val keyRead = e.keyBeforeTheYes()
        var late: SaveQueued? = null
        e.server.during[WireRoute.ACCOUNT_DELETE] = { late = e.captureBegunBefore(keyRead, "late") }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "rig: the server deleted the account")
        assertEquals(SaveQueued.QUEUED, late, "rig: caught while the server held the request")
        assertTrue(e.noMarkLeft(), "rig: the deletion finished, so no mark is left for a start to finish it again")
        // The app stops before anything draws the first screen's notice.
        runCatching { e.app.close() }
        val next = RestoredStopRig.env(crypto, from = e)
        assertEquals(
            CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, next.firstScreen().accountDeleted?.lateLine?.key,
            "the login that came after the yes went with the account, and the next start says so",
        )
    }

    @Test fun aPasskeyThatCameAfterTheYesIsSaidAtTheNextStartWhereTheAppStoppedBeforeTheNoticeWasDrawn() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys).ready()
        val (o, u) = e.account()
        val screen = e.question()
        assertEquals(0, screen.queuedPasskeys, "rig: the yes counts no passkey")
        // The extension read the key before the hold, and writes its entry while the server is asked: after the count.
        e.server.during[WireRoute.ACCOUNT_DELETE] = { passkeys.plant(o, u) }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "rig: the server deleted the account")
        assertTrue(passkeys.entries().values.mapNotNull { PasskeyQueue.outside(it) }.none { it.userId == u }, "rig: the late passkey went with the account")
        assertTrue(e.noMarkLeft(), "rig: the deletion finished, so no mark is left for a start to finish it again")
        // The app stops before anything draws the first screen's notice.
        runCatching { e.app.close() }
        val next = nextOver(e, passkeys)
        assertEquals(
            CopyKey.ACCOUNT_DELETED_LATE_PASSKEYS_ONE, next.firstScreen().accountDeleted?.latePasskeysLine?.key,
            "the passkey that came after the yes went with the account, and the next start says so",
        )
    }

    @Test fun whereNothingCameLateNothingIsOwedAndTheNextStartSaysNothing() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys).ready()
        val screen = e.question()
        assertEquals(0, screen.queuedPasskeys, "rig: the yes counts no passkey")
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "rig: the server deleted the account")
        assertNull(e.state.get(EngineAccountSettings.DELETION_KEY), "nothing came late, so the record of deletions begun keeps nothing")
        runCatching { e.app.close() }
        val next = nextOver(e, passkeys)
        assertNull(next.firstScreen().accountDeleted, "nothing is owed, so the next start says nothing of the deletion")
    }
}
