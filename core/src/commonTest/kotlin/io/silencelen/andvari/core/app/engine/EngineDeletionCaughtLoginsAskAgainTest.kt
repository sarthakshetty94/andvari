package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.StrictSaveQueueStore
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.MemoryDeviceState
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
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * The question of Delete account counts the logins autofill caught for the account, and its yes counts them again right
 * before anything is sent: a count that changed since the question was drawn (a rise or a fall), or a queue that cannot be
 * read now, answers STALE, sends nothing and deletes nothing, and the question is put again with the new count. So does
 * the same count of other logins: the yes holds for the logins the question counted.
 */
class EngineDeletionCaughtLoginsAskAgainTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))

    /** A login caught for the account signed in, by the extensions' own road (sealed to its published key). */
    private fun Env.capture(user: String): SaveQueued = ContentCapture.queue(queue, crypto, site, "$user@example.com", "secret-$user", instance.now)

    /** The extensions' queue, whose strict read throws while [failing]. */
    private class FailingQueue(val inner: InMemorySaveQueue = InMemorySaveQueue()) : SaveQueueStore by inner, StrictSaveQueueStore {
        var failing = false
        override fun entriesOrThrow(): Map<String, ByteArray> = if (failing) throw IllegalStateException("the queue cannot be read now") else inner.entries()
    }

    /** As [RestoredStopRig.env] makes a first process, its app reading the extensions' queue through [queue]. */
    private fun envOver(queue: FailingQueue): Env {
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

    private fun Env.deleteSent(): Boolean = server.sent.any { it.route == WireRoute.ACCOUNT_DELETE }

    @Test fun aLoginCaughtBetweenTheQuestionAndTheYesAsksAgain() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        assertEquals(SaveQueued.QUEUED, e.capture("first"))
        val screen = e.question()
        assertEquals(1, e.queue.entries().size, "one login of the account waits at the question")
        // Caught after the question was drawn, before the yes reached the engine.
        assertEquals(SaveQueued.QUEUED, e.capture("second"))
        assertEquals(DeletionResult.STALE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "the yes did not hear of the second login")
        assertFalse(e.deleteSent(), "nothing was sent")
        assertNotNull(e.app.keeper.session, "the account is kept")
        assertEquals(2, e.queue.entries().size, "nothing was deleted")
        val again = assertNotNull(e.app.snapshot.account?.deletion)
        assertNotSame(screen, again, "the question is put again")
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(again, EMAIL, STRONG, null), "the yes to that question deletes")
        assertTrue(e.queue.entries().isEmpty(), "and the logins it counted go")
    }

    @Test fun aLoginGoneBetweenTheQuestionAndTheYesAsksAgainToo() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        assertEquals(SaveQueued.QUEUED, e.capture("first"))
        assertEquals(SaveQueued.QUEUED, e.capture("second"))
        val screen = e.question()
        assertEquals(2, e.queue.entries().size, "two logins of the account wait at the question")
        e.queue.remove(e.queue.entries().keys.first())
        assertEquals(DeletionResult.STALE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "a count that fell is asked again too")
        assertFalse(e.deleteSent(), "nothing was sent")
        assertNotNull(e.app.keeper.session, "the account is kept")
        assertNotSame(screen, assertNotNull(e.app.snapshot.account?.deletion), "the question is put again")
    }

    @Test fun theSameCountOfOtherLoginsAsksAgain() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        assertEquals(SaveQueued.QUEUED, e.capture("first"))
        val screen = e.question()
        e.queue.remove(e.queue.entries().keys.single())
        assertEquals(SaveQueued.QUEUED, e.capture("second"))
        val second = e.queue.entries().keys.single()
        assertEquals(DeletionResult.STALE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "the count is the same, but the yes did not hear of the second login")
        assertFalse(e.deleteSent(), "nothing was sent")
        assertNotNull(e.app.keeper.session, "the account is kept")
        assertEquals(setOf(second), e.queue.entries().keys, "nothing was deleted: the second login still waits")
        val again = assertNotNull(e.app.snapshot.account?.deletion)
        assertNotSame(screen, again, "the question is put again")
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(again, EMAIL, STRONG, null), "the yes to that question deletes")
        assertTrue(e.queue.entries().isEmpty(), "and the login it counted goes")
    }

    @Test fun aQueueThatCannotBeReadAtTheYesAsksAgain() = runBlocking<Unit> {
        val q = FailingQueue()
        val e = envOver(q).ready()
        assertEquals(SaveQueued.QUEUED, e.capture("first"))
        val screen = e.question()
        assertEquals(1, q.inner.entries().size, "one login of the account waits at the question")
        q.failing = true
        assertEquals(DeletionResult.STALE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "a count that cannot be read now is a change")
        assertFalse(e.deleteSent(), "nothing was sent")
        assertNotNull(e.app.keeper.session, "the account is kept")
    }
}
