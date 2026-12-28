package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.content.StrictSaveQueueStore
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Delete account counts the logins autofill caught for its account by one rule wherever it counts them: the question's
 * own count, the count a host makes from the queue itself, and the ids its confirm keeps. Where an entry of the account
 * is kept under an id the deletion cannot keep, all three say this device cannot tell; none of them gives a number.
 */
class EngineDeletionCaughtLoginsOneRuleTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))

    /** The extensions' queue, whose read also finds [odd]: an entry under an id that the queue's own add never makes. */
    private class OddIdQueue(val inner: InMemorySaveQueue = InMemorySaveQueue()) : SaveQueueStore by inner, StrictSaveQueueStore {
        var odd: Pair<String, ByteArray>? = null
        override fun entriesOrThrow(): Map<String, ByteArray> = inner.entries() + listOfNotNull(odd)
    }

    /** As [RestoredStopRig.env] makes a first process, its app reading the extensions' queue through [queue]. */
    private fun envOver(queue: OddIdQueue): Env {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val consent = RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, records, queue), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return Env(instance, server, files, state, secure, records, queue.inner, consent, app, stop)
    }

    /** Signed in with its copy at rest, whose server answers the deletion's preview. */
    private suspend fun Env.ready(): Env {
        copyAtRest()
        val personal = assertNotNull(app.keeper.established?.account?.personalVaultId)
        server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        return this
    }

    private fun Env.capture(): SaveQueued = ContentCapture.queue(queue, crypto, site, "a@example.com", "secret-a", instance.now)

    private suspend fun Env.question(): DeletionScreen {
        assertEquals(PlainResult.DONE, app.settings.openDeletion())
        return assertNotNull(app.snapshot.account?.deletion)
    }

    @Test fun anIdTheDeletionCannotKeepMakesEveryCountSayItCannotTell() = runBlocking<Unit> {
        val q = OddIdQueue()
        val e = envOver(q).ready()
        val (o, u) = e.account()
        assertEquals(SaveQueued.QUEUED, e.capture())
        val oddId = "odd" + Char(0x20) + "id"
        assertFalse(SaveQueue.validId(oddId), "an id with a space is not one the deletion's mark can keep")
        q.odd = oddId to QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(o), userId = u, sealed = "AAAA"))
        val screen = e.question()
        assertEquals(CopyKey.CAUGHT_LOGINS_UNKNOWN, screen.caughtLine?.key, "the question cannot tell")
        assertNull(e.app.stores.caughtIds(o, u), "the ids the confirm keeps: cannot tell")
        assertNull(screen.caughtLoginsWaiting(q), "a host's own count of the queue says what the question says")
        assertEquals(screen.countLinesAndCaught.map { it.key to it.values }, screen.countLinesWith(screen.caughtLoginsWaiting(q)).map { it.key to it.values }, "drawn from either count, the lines are the same")
    }

    @Test fun idsTheDeletionCanKeepAreCountedAlikeEverywhere() = runBlocking<Unit> {
        val q = OddIdQueue()
        val e = envOver(q).ready()
        val (o, u) = e.account()
        assertEquals(SaveQueued.QUEUED, e.capture())
        val screen = e.question()
        assertEquals(CopyKey.CAUGHT_LOGINS_LOST_ONE, screen.caughtLine?.key)
        assertEquals(1, e.app.stores.caughtIds(o, u)?.size)
        assertEquals(1, screen.caughtLoginsWaiting(q))
        assertEquals(screen.countLinesAndCaught.map { it.key to it.values }, screen.countLinesWith(screen.caughtLoginsWaiting(q)).map { it.key to it.values })
    }
}
