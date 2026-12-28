package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CaughtLoginsCount
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EntryScreen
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
 * A login autofill caught after the yes to Delete account, told apart by its id from those the yes counted, is said after
 * the deletion in a line of its own under the deletion's line: at once, and at the start that finishes a deletion a stop
 * cut at any write after its mark. Where the last count cannot be read, the line says so; where the question could not
 * count, nothing more is said. The deletion's mark keeps the ids in two more fields, and reads an earlier build's six.
 */
class EngineDeletionLateCaughtLoginsSaidTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))
    private val id = "0d0d0d0d-0000-4000-8000-000000000004"
    private val otherUser = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"

    /** A login caught for the account signed in, by the extensions' own road (sealed to its published key). */
    private fun Env.capture(user: String): SaveQueued = ContentCapture.queue(queue, crypto, site, "$user@example.com", "secret-$user", instance.now)

    /** The account's key as the extensions' road reads it before the yes. */
    private fun Env.keyBeforeTheYes(): ByteArray = assertNotNull(queue.publication(), "the account's key is published before the yes")

    /**
     * A login whose capture began before the yes, sealed to [key], the key it read then: its entry lands in the queue now,
     * after the yes's count, while the yes holds the key back and a capture begun now is refused before its site. The
     * race the deletion still catches.
     */
    private fun Env.captureBegunBefore(key: ByteArray, user: String): SaveQueued =
        ContentCapture.queue(KeyReadBefore(queue, key), crypto, site, "$user@example.com", "secret-$user", instance.now)

    /** [inner] as a capture that read [key] before the yes sees it: that key published, the entries the queue's own. */
    private class KeyReadBefore(private val inner: SaveQueueStore, private val key: ByteArray) : SaveQueueStore by inner {
        override fun publication(): ByteArray? = key
    }

    private fun Env.entryOf(origin: String, userId: String) {
        val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA"))
        assertTrue(queue.add(SaveQueue.newId(crypto), bytes))
    }

    private fun Env.queuedFor(): List<Pair<String, String>> =
        queue.entries().values.map { assertNotNull(QueueEntries.decode(it)) }.map { it.origin to it.userId }

    /**
     * The extensions' queue, whose strict read throws while [failing], and once where [failOnceWithoutKey] at the first
     * strict read made while no key is published.
     */
    private class FailingQueue(val inner: InMemorySaveQueue = InMemorySaveQueue()) : SaveQueueStore by inner, StrictSaveQueueStore {
        var failing = false
        var failOnceWithoutKey = false
        override fun entriesOrThrow(): Map<String, ByteArray> {
            if (failing) throw IllegalStateException("the queue cannot be read now")
            if (failOnceWithoutKey && inner.publication() == null) {
                failOnceWithoutKey = false
                throw IllegalStateException("the queue cannot be read now")
            }
            return inner.entries()
        }
    }

    /** As [RestoredStopRig.env] makes the next process over [from]'s server, files and stores, its app reading [from]'s queue through [queue]. */
    private fun nextOver(from: Env, queue: FailingQueue): Env {
        from.server.sent.clear()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(from.instance.origin to from.server)),
            RestoredStopRig.Stoppable(from.state, stop), RestoredStopRig.Stoppable(from.secure, stop), crypto,
            { from.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = from.files, keepsAtRest = { from.consent.on }, contentStores = ContentStores(crypto, from.records, queue), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return Env(from.instance, from.server, from.files, from.state, from.secure, from.records, queue.inner, from.consent, app, stop)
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

    /** The first screen's notice of the deletion. */
    private fun Env.said() = assertNotNull(assertIs<EntryScreen.FirstRun>(app.snapshot.entry).accountDeleted, "the deletion is said")

    // ---- said at once ----

    @Test fun aLoginCaughtDuringTheServerCallIsSaidUnderTheDeletionsLine() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val (o, _) = e.account()
        assertEquals(SaveQueued.QUEUED, e.capture("counted"))
        val screen = e.question()
        val keyRead = e.keyBeforeTheYes()
        var late: SaveQueued? = null
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            late = e.captureBegunBefore(keyRead, "late")
            e.entryOf(o, otherUser)
        }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null))
        assertEquals(SaveQueued.QUEUED, late, "caught while the server held the request")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, e.said().lateLine?.key, "one login came after the yes; the one it counted is not said")
        assertEquals(listOf(OriginCanon.canonicalOrigin(o) to otherUser), e.queuedFor(), "the account's logins went; another account's stays")
    }

    @Test fun twoLoginsCaughtDuringTheServerCallAreSaidWithTheirNumber() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val screen = e.question()
        val keyRead = e.keyBeforeTheYes()
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            e.captureBegunBefore(keyRead, "late-1")
            e.captureBegunBefore(keyRead, "late-2")
        }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null))
        val line = assertNotNull(e.said().lateLine)
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_MANY, line.key)
        assertEquals(listOf("2"), line.values)
        assertTrue(e.queue.entries().isEmpty(), "both went with the account")
    }

    @Test fun noLoginCaughtAfterTheYesSaysNoLateLine() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        assertEquals(SaveQueued.QUEUED, e.capture("counted"))
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(e.question(), EMAIL, STRONG, null))
        assertNull(e.said().lateLine, "the yes counted every login that went")
        assertTrue(e.queue.entries().isEmpty())
    }

    // ---- said at the start after a stop ----

    @Test fun aLoginCaughtAfterTheYesIsSaidAtTheStartAfterAStopAtEachWriteAfterTheMark() = runBlocking<Unit> {
        val bad = ArrayList<String>()
        var said = 0
        var lostWithTheProcess = 0
        var n = 0
        while (n < 150) {
            val e = RestoredStopRig.env(crypto).ready()
            val (_, u) = e.account()
            val screen = e.question()
            val keyRead = e.keyBeforeTheYes()
            var late: SaveQueued? = null
            e.server.during[WireRoute.ACCOUNT_DELETE] = { late = e.captureBegunBefore(keyRead, "late") }
            var marked = false
            var count = 0
            e.stop.at = { key, value ->
                if (!marked) {
                    marked = key == EngineAccountSettings.DELETION_KEY && value != null
                    false
                } else count++ == n
            }
            val r = runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
            assertEquals(SaveQueued.QUEUED, late)
            if (!e.stop.stopped) {
                assertEquals(DeletionResult.DONE, r.getOrThrow(), "past its last write the deletion is whole")
                break
            }
            // A login caught while the app is stopped: queued where the account's key is published then (the yes gives it
            // back as it ends while the account is still kept here).
            val whileStopped = e.capture("while-stopped") == SaveQueued.QUEUED
            val markLeft = e.state.get(EngineAccountSettings.DELETION_KEY) != null
            runCatching { e.app.close() }
            val next = RestoredStopRig.env(crypto, from = e)
            val line = (next.app.snapshot.entry as? EntryScreen.FirstRun)?.accountDeleted?.lateLine
            val expected = if (whileStopped) 2 else 1
            val key = if (expected == 1) CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE else CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_MANY
            when {
                // A stop after the mark's removal: the notice in memory went with the process.
                !markLeft -> lostWithTheProcess++
                line?.key != key -> bad += "#$n: ${line?.key} for $expected"
                expected > 1 && line?.values != listOf("$expected") -> bad += "#$n: ${line?.values} for $expected"
                else -> said++
            }
            if (next.queuedFor().any { it.second == u }) bad += "#$n: a login of the account is left"
            n++
        }
        println("DELETION late logins: $n stops after the mark; said at $said; lost with the process at $lostWithTheProcess")
        assertTrue(n > 5, "the deletion's writes were cut ($n)")
        assertTrue(said > 0, "said after a stop")
        assertEquals(emptyList(), bad)
    }

    // ---- a queue that cannot be read ----

    @Test fun aQueueThatCannotBeReadAtTheEndSaysItCouldNotCheck() = runBlocking<Unit> {
        val q = FailingQueue()
        val e = envOver(q).ready()
        assertEquals(SaveQueued.QUEUED, e.capture("counted"))
        val screen = e.question()
        val keyRead = e.keyBeforeTheYes()
        var late: SaveQueued? = null
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            late = e.captureBegunBefore(keyRead, "late")
            q.failing = true
        }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null))
        assertEquals(SaveQueued.QUEUED, late, "caught while the server held the request")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_UNKNOWN, e.said().lateLine?.key, "the question gave a number; the end could not count")
        assertEquals(2, q.inner.entries().size, "nothing is removed where the queue cannot be read: the login counted and the one caught after the yes stay")
    }

    // ---- a start whose first read of the queue fails ----

    @Test fun aLoginCaughtAfterTheYesIsSaidWhereTheStartCouldNotReadTheQueueBeforeTheAccountsEnd() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        val (_, u) = e.account()
        assertEquals(SaveQueued.QUEUED, e.capture("counted"))
        val screen = e.question()
        val keyRead = e.keyBeforeTheYes()
        var late: SaveQueued? = null
        e.server.during[WireRoute.ACCOUNT_DELETE] = { late = e.captureBegunBefore(keyRead, "late") }
        // Stopped right after the account's record went from the secure store: the account's end is written, and the login
        // caught after the yes is not in the mark yet.
        var marked = false
        e.stop.after = { key, value ->
            if (key == EngineAccountSettings.DELETION_KEY && value != null) marked = true
            marked && key == io.silencelen.andvari.core.client.session.SessionKeeper.KEY && value == null
        }
        runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        assertEquals(SaveQueued.QUEUED, late, "caught while the server held the request")
        assertTrue(e.stop.stopped, "stopped after the account's record went")
        assertNotNull(e.state.get(EngineAccountSettings.DELETION_KEY), "the mark waits")
        // A login caught while the app is stopped: queued where the account's key is published then (the yes gives it back as
        // it ends while the account is still kept here).
        val whileStopped = e.capture("while-stopped") == SaveQueued.QUEUED
        runCatching { e.app.close() }
        // The next start's first read of the queue, made once the account's key has gone, fails; the reads after it work.
        val q = FailingQueue(e.queue).also { it.failOnceWithoutKey = true }
        val next = nextOver(e, q)
        assertEquals(false, q.failOnceWithoutKey, "the start's first read of the queue failed")
        val expected = if (whileStopped) 2 else 1
        val line = (next.app.snapshot.entry as? EntryScreen.FirstRun)?.accountDeleted?.lateLine
        assertEquals(
            if (expected == 1) CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE else CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_MANY, line?.key,
            "the logins caught after the yes are said at the start that removes them",
        )
        if (expected > 1) assertEquals(listOf("$expected"), line?.values)
        assertTrue(next.queuedFor().none { it.second == u }, "no login of the account is left")
    }

    // ---- a question that could not count ----

    @Test fun aQuestionThatCouldNotCountSaysNoLateLine() = runBlocking<Unit> {
        val q = FailingQueue()
        val e = envOver(q).ready()
        assertEquals(SaveQueued.QUEUED, e.capture("counted"))
        q.failing = true
        val screen = e.question()
        assertEquals(CopyKey.CAUGHT_LOGINS_UNKNOWN, screen.caughtLine?.key, "the question says it cannot tell")
        assertEquals(CopyKey.CAUGHT_LOGINS_UNKNOWN, screen.countLinesAndCaught.last().key, "as its last line")
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null))
        assertNull(e.said().lateLine, "after a question that could not count, nothing more is said")
    }

    // ---- the question put again ----

    @Test fun theQuestionPutAgainSaysTheNewCountAsItsLastLine() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        assertEquals(SaveQueued.QUEUED, e.capture("first"))
        val screen = e.question()
        assertEquals(1, screen.caughtLoginsWaiting(e.queue), "the question counts one")
        assertEquals(CopyKey.CAUGHT_LOGINS_LOST_ONE, screen.caughtLine?.key)
        assertEquals(SaveQueued.QUEUED, e.capture("second"))
        assertEquals(DeletionResult.STALE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null))
        val again = assertNotNull(e.app.snapshot.account?.deletion)
        assertEquals(2, again.caughtLoginsWaiting(e.queue), "with the new count")
        val line = assertNotNull(again.caughtLine, "the question put again says the logins waiting")
        assertEquals(CopyKey.CAUGHT_LOGINS_LOST_MANY, line.key)
        assertEquals(listOf("2"), line.values)
        assertEquals(CopyKey.CAUGHT_LOGINS_LOST_MANY, again.countLinesAndCaught.last().key, "as its last line")
    }

    // ---- the mark's form ----

    private fun mark(vararg more: String): String =
        (listOf("https://h.example", id, "ann@example.com", "tie:no", "others:no", "take") + more).joinToString(",", "[[", "]]") { "\"$it\"" }

    @Test fun theMarkReadsEightFieldsAndAnEarlierBuildsSix() {
        val read = assertNotNull(EngineAccountSettings.deletionEntries(mark("counted:s-1,s-2", "late:s-3"))?.single())
        assertEquals(setOf("s-1", "s-2"), read.counted)
        assertEquals(setOf("s-3"), read.late)
        assertEquals(emptySet<String>(), assertNotNull(EngineAccountSettings.deletionEntries(mark("counted:", "late:"))?.single()).counted, "none waited")
        assertNull(assertNotNull(EngineAccountSettings.deletionEntries(mark("counted:?", "late:"))?.single()).counted, "cannot tell")
        val earlier = assertNotNull(EngineAccountSettings.deletionEntries(mark())?.single(), "an earlier build's six fields")
        assertNull(earlier.counted, "cannot tell")
        assertEquals(emptySet<String>(), earlier.late, "none late")
        for (bad in listOf(
            mark("counted:s-1"), mark("counted:s-1", "late:not an id"), mark("counted:s-1,,s-2", "late:"),
            mark("late:", "counted:s-1"), mark("counted:s-1", "late:", "more"),
        )) assertEquals(listOf(null), EngineAccountSettings.deletionEntries(bad), bad)
    }

    @Test fun theYesWritesTheIdsItCountedIntoTheMark() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto).ready()
        assertEquals(SaveQueued.QUEUED, e.capture("counted"))
        val counted = e.queue.entries().keys.single()
        val screen = e.question()
        e.stop.after = { key, value -> key == EngineAccountSettings.DELETION_KEY && value != null }
        runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        assertTrue(e.stop.stopped, "stopped right after the mark")
        val text = assertNotNull(e.state.get(EngineAccountSettings.DELETION_KEY))
        val m = assertNotNull(EngineAccountSettings.deletionEntries(text)?.single(), text)
        assertEquals(setOf(counted), m.counted, "the ids of the last count before the server call")
        assertEquals(emptySet<String>(), m.late)
    }

    // ---- the ids are exactly what the count counts ----

    @Test fun idsWaitingIsExactlyWhatWaitingCounts() {
        val o = "https://h.example"
        val former = "https://former.example"
        fun entry(q: SaveQueueStore, origin: String, userId: String) =
            q.add(SaveQueue.newId(crypto), QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA")))
        val throwing = FailingQueue().also { entry(it, o, id) }
        throwing.failing = true
        val queues = mapOf<String, SaveQueueStore>(
            "empty" to InMemorySaveQueue(),
            "unnamed" to InMemorySaveQueue().also { it.add(SaveQueue.newId(crypto), byteArrayOf(1, 2, 3)) },
            "another account's" to InMemorySaveQueue().also { entry(it, o, otherUser) },
            "a former address's" to InMemorySaveQueue().also { entry(it, former, id); entry(it, o, id); entry(it, o, otherUser) },
            "throwing" to throwing,
        )
        val cases = listOf<Pair<String, (SaveQueueStore) -> Pair<Int?, Int?>>>(
            "the account" to { q: SaveQueueStore -> CaughtLoginsCount.waiting(q, o, id) to CaughtLoginsCount.idsWaiting(q, o, id)?.size },
            "with its former address" to { q: SaveQueueStore ->
                CaughtLoginsCount.waiting(q, o, id, formerOrigins = listOf(former)) to CaughtLoginsCount.idsWaiting(q, o, id, formerOrigins = listOf(former))?.size
            },
            "every account" to { q: SaveQueueStore -> CaughtLoginsCount.waiting(q, o, null, everyAccount = true) to CaughtLoginsCount.idsWaiting(q, o, null, everyAccount = true)?.size },
            "no account named" to { q: SaveQueueStore -> CaughtLoginsCount.waiting(q, o, null) to CaughtLoginsCount.idsWaiting(q, o, null)?.size },
            "no server named" to { q: SaveQueueStore -> CaughtLoginsCount.waiting(q, null, id) to CaughtLoginsCount.idsWaiting(q, null, id)?.size },
        )
        for ((qn, q) in queues) for ((cn, c) in cases) {
            val (count, ids) = c(q)
            assertEquals(count, ids, "$qn, $cn")
        }
        assertEquals(2, CaughtLoginsCount.idsWaiting(queues.getValue("a former address's"), o, id, formerOrigins = listOf(former))?.size)
        assertNull(CaughtLoginsCount.idsWaiting(throwing, o, id))
    }
}
