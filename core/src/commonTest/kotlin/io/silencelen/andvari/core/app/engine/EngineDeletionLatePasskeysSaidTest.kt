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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Delete account and a passkey the iPhone's AutoFill extension writes for the account after the person's yes was
 * counted: the extension read the key before the deletion held it back, so its entry still lands while the server is
 * asked. The passkey goes with the account, and the first screen's notice says so in a line of its own, after the line
 * that the account is deleted. Where a stop cut the deletion after the passkey went, the next start finishes the
 * deletion and says it there. The site keeps a passkey that no device holds any more, so the person has to be told.
 * That an entry written while the server holds the request lands after the yes was counted is checked on its own:
 * [EngineDeletionLatePasskeyLandsAfterTheCountTest].
 */
class EngineDeletionLatePasskeysSaidTest {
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

    @Test fun aPasskeyMadeAfterTheYesWasCountedIsSaidWhenItGoes() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys).ready()
        val (o, u) = e.account()
        passkeys.plant(o, u)
        val screen = e.question()
        assertEquals(1, screen.queuedPasskeys, "rig: the yes counts one passkey")
        // The extension read the key before the hold, and writes its entry while the server is asked: after the count.
        e.server.during[WireRoute.ACCOUNT_DELETE] = { passkeys.plant(o, u) }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "rig: the deletion is done")
        assertTrue(passkeys.waiting().none { it.second == u }, "rig: both of the account's passkeys went")
        val said = assertNotNull(kotlin.test.assertIs<io.silencelen.andvari.core.app.EntryScreen.FirstRun>(e.app.snapshot.entry, "rig: the first screen").accountDeleted, "rig: the deletion is said")
        assertEquals(io.silencelen.andvari.core.app.CopyKey.ACCOUNT_DELETED_LATE_PASSKEYS_ONE, said.latePasskeysLine?.key, "the passkey made after the yes went with the account, and the notice says so")
        assertEquals(
            listOf(io.silencelen.andvari.core.app.CopyKey.ACCOUNT_DELETED_SERVER_FORGOTTEN, io.silencelen.andvari.core.app.CopyKey.ACCOUNT_DELETED_LATE_PASSKEYS_ONE),
            said.lines.map { it.key }, "said after the line that the account is deleted, and nothing more",
        )
    }

    @Test fun aPasskeyThatWentLateIsSaidByTheNextStartWhereAStopCutTheDeletionAfterward() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys).ready()
        val (o, u) = e.account()
        val screen = e.question()
        assertEquals(0, screen.queuedPasskeys, "rig: the yes counts no passkey")
        var landed = false
        e.server.during[WireRoute.ACCOUNT_DELETE] = { passkeys.plant(o, u); landed = true }
        // The process stops at its first write once the late passkey has landed and the account's passkeys are gone.
        var gone = false
        e.stop.at = { _, _ ->
            gone = landed && passkeys.waiting().none { it.second == u }
            gone
        }
        runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        assertTrue(gone && e.stop.stopped, "rig: the late passkey landed and went, and the process stopped at its next write")
        assertTrue(passkeys.waiting().none { it.second == u }, "rig: the late passkey went before the stop")
        runCatching { e.app.close() }
        val next = nextOver(e, passkeys)
        val said = kotlin.test.assertIs<io.silencelen.andvari.core.app.EntryScreen.FirstRun>(next.app.snapshot.entry, "rig: the next start shows the first screen").accountDeleted
        assertEquals(io.silencelen.andvari.core.app.CopyKey.ACCOUNT_DELETED_LATE_PASSKEYS_ONE, said?.latePasskeysLine?.key, "the next start says the passkey that went")
    }

    @Test fun aPasskeyTheYesCountedIsNeverSaidAsLate() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys).ready()
        val (o, u) = e.account()
        passkeys.plant(o, u)
        val screen = e.question()
        assertEquals(1, screen.queuedPasskeys, "rig: the yes counts one passkey")
        // The other way round: nothing is written while the server is asked, so no passkey comes in after the count.
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "rig: the deletion is done")
        assertTrue(passkeys.waiting().none { it.second == u }, "rig: the counted passkey went")
        val said = assertNotNull(kotlin.test.assertIs<io.silencelen.andvari.core.app.EntryScreen.FirstRun>(e.app.snapshot.entry, "rig: the first screen").accountDeleted, "rig: the deletion is said")
        assertNull(said.latePasskeysLine, "the yes counted the passkey that went: none came in after it")
        assertEquals(
            listOf(said.line.key to said.line.values), said.lines.map { it.key to it.values },
            "the notice says the account's line alone",
        )
    }

    /** The passkey store over [inner], whose strict listing throws while [failing]: no count can read it then. */
    private class Unreadable(val inner: InMemorySaveQueue = InMemorySaveQueue()) :
        io.silencelen.andvari.core.app.SaveQueueStore by inner, io.silencelen.andvari.core.app.content.StrictSaveQueueStore {
        var failing = false
        override fun entriesOrThrow(): Map<String, ByteArray> {
            if (failing) throw IllegalStateException("the store cannot be read now")
            return inner.entries()
        }
    }

    /** As [envOver], its content handed [passkeys], a store of any kind, as the extension's passkey store. */
    private fun envOverStore(passkeys: io.silencelen.andvari.core.app.SaveQueueStore): Env {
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

    @Test fun whereTheYesCouldNotCountNoPasskeyGoesAndTheNoticeSaysTheyMayBeLeft() = runBlocking<Unit> {
        val passkeys = Unreadable()
        val e = envOverStore(passkeys).ready()
        val (o, u) = e.account()
        passkeys.inner.plant(o, u)
        // The store cannot be read at the question or at the yes's count: the yes cannot count the passkeys.
        passkeys.failing = true
        val screen = e.question()
        assertNull(screen.queuedPasskeys, "rig: the question cannot tell whether passkeys wait")
        // Readable again while the server is asked, when the extension writes a passkey it made after the count.
        e.server.during[WireRoute.ACCOUNT_DELETE] = { passkeys.failing = false; passkeys.inner.plant(o, u) }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "rig: the deletion is done")
        assertEquals(
            2, passkeys.inner.waiting().count { it.second == u },
            "where the yes could not count, no passkey goes: the one that waited and the one that came after the yes both still wait",
        )
        val said = assertNotNull(kotlin.test.assertIs<io.silencelen.andvari.core.app.EntryScreen.FirstRun>(e.app.snapshot.entry, "rig: the first screen").accountDeleted, "rig: the deletion is said")
        assertNull(said.latePasskeysLine, "where the yes could not count, no passkey is said as late")
        assertEquals(
            listOf(said.line.key to said.line.values, io.silencelen.andvari.core.app.CopyKey.ACCOUNT_DELETED_PASSKEYS_MAYBE_LEFT to emptyList<String>()),
            said.lines.map { it.key to it.values },
            "the notice says the account's line, then that passkeys may still be on this device, and nothing more",
        )
    }

    /**
     * A deletion that an earlier build began and a stop cut before its finish: its mark is in that build's form, the six
     * fields and then [more] (none: six in all), with no field for the passkeys, and one passkey of the account waits.
     * The next start, of this build, finishes the deletion: no passkey goes, and its notice says that passkeys may still
     * be on this device, with no line for passkeys that came late.
     */
    private suspend fun anEarlierBuildsMarkRemovesNoPasskey(more: List<String>) {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys).ready()
        val (o, u) = e.account()
        passkeys.plant(o, u)
        val kept = assertNotNull(e.app.keeper.session, "rig: the account's session is kept")
        val fields = listOf(kept.origin, kept.userId, kept.emailNorm, "tie:no", "others:no", e.app.keptMark()) + more
        runCatching { e.app.close() }
        // Written as the earlier build writes its mark, before anything of the deletion is removed.
        val text = kotlinx.serialization.json.JsonArray(listOf(
            kotlinx.serialization.json.JsonArray(fields.map { kotlinx.serialization.json.JsonPrimitive(it) }),
        )).toString()
        val mark = assertNotNull(EngineAccountSettings.deletionEntries(text)?.singleOrNull(), "rig: this build reads the mark")
        assertNull(mark.countedPasskeys, "rig: the mark cannot tell which passkeys its yes counted")
        e.state.set(EngineAccountSettings.DELETION_KEY, text)
        val next = nextOver(e, passkeys)
        assertEquals(
            1, passkeys.waiting().count { it.second == u },
            "a mark that cannot tell which passkeys its yes counted removes none: the passkey still waits",
        )
        val said = assertNotNull(
            kotlin.test.assertIs<io.silencelen.andvari.core.app.EntryScreen.FirstRun>(next.app.snapshot.entry, "rig: the next start finished the deletion").accountDeleted,
            "the next start says the deletion it finished",
        )
        assertNull(said.latePasskeysLine, "no passkey is said as late")
        assertEquals(
            listOf(said.line.key to said.line.values, io.silencelen.andvari.core.app.CopyKey.ACCOUNT_DELETED_PASSKEYS_MAYBE_LEFT to emptyList<String>()),
            said.lines.map { it.key to it.values },
            "the notice says the account's line, then that passkeys may still be on this device, and nothing more",
        )
    }

    @Test fun aMarkOfTheSixFieldsAnEarlierBuildWritesRemovesNoPasskeyAndTheNextStartSaysTheyMayBeLeft() = runBlocking<Unit> {
        anEarlierBuildsMarkRemovesNoPasskey(emptyList())
    }

    @Test fun aMarkOfTheEightFieldsAnEarlierBuildWroteRemovesNoPasskeyAndTheNextStartSaysTheyMayBeLeft() = runBlocking<Unit> {
        anEarlierBuildsMarkRemovesNoPasskey(listOf("counted:", "late:"))
    }

    /**
     * A ten-field mark read back after a stop. The yes counts one passkey, and a second one lands while the server is
     * asked. The process stops at its first write after the deletion's mark, before the finish removes either passkey.
     * The next start finishes the deletion from that mark: the passkey the yes counted is not late, the one that landed
     * after it is, and both go.
     */
    @Test fun aMarkReadBackAfterAStopTellsTheCountedPasskeyFromTheLateOne() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys).ready()
        val (o, u) = e.account()
        passkeys.plant(o, u)
        val counted = passkeys.entries().keys.single()
        val screen = e.question()
        assertEquals(1, screen.queuedPasskeys, "rig: the yes counts one passkey")
        var landed = false
        e.server.during[WireRoute.ACCOUNT_DELETE] = { passkeys.plant(o, u); landed = true }
        // The process stops at its first write once the deletion's mark, with the counted passkey in it, is written.
        var stoppedAt: String? = null
        e.stop.at = { key, _ ->
            val marked = e.state.get(EngineAccountSettings.DELETION_KEY)?.let { EngineAccountSettings.deletionEntries(it) }.orEmpty()
                .any { it != null && it.userId == u && it.countedPasskeys == setOf(counted) }
            if (marked) stoppedAt = key
            marked
        }
        runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        assertTrue(landed && stoppedAt != null && e.stop.stopped, "rig: the second passkey landed, and the process stopped at its first write after the mark (at $stoppedAt)")
        val text = assertNotNull(e.state.get(EngineAccountSettings.DELETION_KEY), "rig: the mark stands after the stop")
        assertTrue(
            ((kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonArray).single() as kotlinx.serialization.json.JsonArray).size >= 10,
            "rig: the mark holds the passkeys' fields, its ninth and tenth",
        )
        val mark = assertNotNull(EngineAccountSettings.deletionEntries(text)?.singleOrNull(), "rig: the mark reads")
        assertEquals(setOf(counted), mark.countedPasskeys, "rig: the mark holds the passkey the yes counted")
        assertTrue(mark.latePasskeys.isEmpty(), "rig: no passkey is in the mark as late before the stop")
        assertEquals(2, passkeys.waiting().count { it.second == u }, "rig: both passkeys still wait after the stop")
        runCatching { e.app.close() }
        val next = nextOver(e, passkeys)
        val said = assertNotNull(
            kotlin.test.assertIs<io.silencelen.andvari.core.app.EntryScreen.FirstRun>(next.app.snapshot.entry, "rig: the next start finished the deletion").accountDeleted,
            "rig: the next start says the deletion it finished",
        )
        assertEquals(
            io.silencelen.andvari.core.app.CopyKey.ACCOUNT_DELETED_LATE_PASSKEYS_ONE, said.latePasskeysLine?.key,
            "the passkey the yes counted is not late, and the one that landed after the yes is",
        )
        assertTrue(passkeys.waiting().none { it.second == u }, "both passkeys went at the next start")
        assertEquals(
            listOf(said.line.key to said.line.values, io.silencelen.andvari.core.app.CopyKey.ACCOUNT_DELETED_LATE_PASSKEYS_ONE to emptyList<String>()),
            said.lines.map { it.key to it.values },
            "the notice says the account's line, then the passkey that came late, and nothing more",
        )
    }
}
