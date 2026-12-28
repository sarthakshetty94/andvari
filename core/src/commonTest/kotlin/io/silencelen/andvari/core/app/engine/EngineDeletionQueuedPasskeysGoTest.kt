package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.PlainResult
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
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Delete account and the passkeys the iPhone's AutoFill extension made while andvari was locked, which wait in their own
 * store, the only copy of their private half. The deletion removes the account's own (another account's, another
 * server's and an entry whose outside does not read stay), also where a stop cut it after its mark and the next start
 * finishes it. While the server is asked, the key the extensions seal to is not published: a passkey or a login made then
 * is refused before its site. A yes that deletes nothing publishes the key again; a deletion with no answer keeps it back
 * at the next read of the queue, until the outcome is known. Read only through calls that exist before the deletion
 * removed passkeys.
 */
class EngineDeletionQueuedPasskeysGoTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))
    private val otherUser = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    private val elsewhere = "https://elsewhere.example"

    /** A passkey waiting for [userId] at [origin], as its outside reads; nothing here opens the seal. */
    private fun InMemorySaveQueue.plant(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertNotNull(PasskeyQueue.outside(bytes), "rig: the outside reads")
        assertTrue(add(PasskeyQueue.newId(crypto), bytes), "rig: the passkey waits")
    }

    /** An entry whose outside does not read as one. */
    private fun InMemorySaveQueue.plantBroken() {
        assertTrue(add(PasskeyQueue.newId(crypto), "not an entry".encodeToByteArray()), "rig: the entry waits")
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

    private fun Env.capture(user: String): SaveQueued = ContentCapture.queue(queue, crypto, site, "$user@example.com", "secret-$user", instance.now)

    @Test fun theDeletionRemovesOnlyTheAccountsWaitingPasskeys() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val e = envOver(passkeys).ready()
        val (o, u) = e.account()
        passkeys.plant(o, u)
        passkeys.plant(o, u)
        passkeys.plant(o, otherUser)
        passkeys.plant(elsewhere, u)
        passkeys.plantBroken()
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(e.question(), EMAIL, STRONG, null))
        assertEquals(
            listOf(OriginCanon.canonicalOrigin(o) to otherUser, OriginCanon.canonicalOrigin(elsewhere) to u).inOrder(), passkeys.waiting(),
            "the account's two went with it; another account's and another server's stay",
        )
        assertEquals(3, passkeys.entries().size, "and the entry whose outside does not read stays")
    }

    @Test fun aDeletionAStopCutAfterItsMarkLeavesNoPasskeyOfTheAccountOnceTheNextStartFinishesIt() = runBlocking<Unit> {
        val bad = ArrayList<String>()
        var n = 0
        while (n < 150) {
            val passkeys = InMemorySaveQueue()
            val e = envOver(passkeys).ready()
            val (o, u) = e.account()
            passkeys.plant(o, u)
            passkeys.plant(o, otherUser)
            val screen = e.question()
            var marked = false
            var count = 0
            e.stop.at = { key, value ->
                if (!marked) {
                    marked = key == EngineAccountSettings.DELETION_KEY && value != null
                    false
                } else count++ == n
            }
            val r = runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
            if (!e.stop.stopped) {
                assertEquals(DeletionResult.DONE, r.getOrThrow(), "past its last write the deletion is whole")
                if (passkeys.waiting().any { it.second == u }) bad += "whole: a passkey of the account is left"
                break
            }
            runCatching { e.app.close() }
            nextOver(e, passkeys)
            val left = passkeys.waiting()
            if (left.any { it.second == u }) bad += "#$n: a passkey of the account is left"
            if (left.none { it.second == otherUser }) bad += "#$n: another account's passkey went"
            n++
        }
        assertTrue(n > 5, "the deletion's writes were cut ($n)")
        assertEquals(emptyList(), bad)
    }

    @Test fun aPasskeyOrALoginMadeWhileTheServerIsAskedIsRefusedBeforeItsSite() = runBlocking<Unit> {
        val e = envOver(InMemorySaveQueue()).ready()
        val screen = e.question()
        assertNotNull(e.queue.publication(), "rig: the key the extensions seal to is published")
        var published: ByteArray? = byteArrayOf(1)
        var caught: SaveQueued? = null
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            // What the AutoFill extension reads first for a passkey ([PasskeyQueue.enqueueOrWhy]) and for a login.
            published = e.queue.publication()
            caught = e.capture("late")
        }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null))
        assertNull(published, "no key while the server held the request: a passkey made then is refused before its site")
        assertNotEquals(SaveQueued.QUEUED, caught, "and so is a login")
        assertTrue(e.queue.entries().isEmpty(), "nothing was sealed to the account")
    }

    @Test fun aYesRefusedHereGivesTheKeyBack() = runBlocking<Unit> {
        val e = envOver(InMemorySaveQueue()).ready()
        val before = assertNotNull(e.queue.publication(), "rig: the key the extensions seal to is published")
        // An empty password is refused here, after the key was held back.
        assertEquals(DeletionResult.WRONG_PASSWORD, e.app.settings.deleteAccount(e.question(), EMAIL, "", null))
        assertContentEquals(before, e.queue.publication(), "nothing deleted: the account's key is published again")
        assertEquals(SaveQueued.QUEUED, e.capture("after"), "and a login is caught as before")
    }

    @Test fun aDeletionWithNoAnswerKeepsTheKeyBackUntilItsOutcomeIsKnown() = runBlocking<Unit> {
        val e = envOver(InMemorySaveQueue()).ready()
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, e.app.settings.deleteAccount(e.question(), EMAIL, STRONG, null))
        // The content reads the queue, and publishes the key there as it always does.
        assertNotNull(e.app.content).readSaveQueue()
        assertNull(e.queue.publication(), "the account may be gone: its key is not published again")
        assertNotEquals(SaveQueued.QUEUED, e.capture("unknown"), "a login caught now is refused before its site")
        // The preview answers: the account is there.
        assertEquals(PlainResult.DONE, e.app.accountSettingsPart.checkDeletion(assertNotNull(e.app.accountSettingsPart.deletionScreen())))
        assertNotNull(e.app.content).readSaveQueue()
        assertNotNull(e.queue.publication(), "known again: the next read of the queue publishes the key")
    }
}
