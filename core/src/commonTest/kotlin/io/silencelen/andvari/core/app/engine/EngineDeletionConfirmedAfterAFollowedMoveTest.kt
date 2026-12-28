package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.keysStarting
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Delete account, and while its request is out the person follows the server's signed move: the account kept here is
 * then the same account at the server's new address, with its copy. The server answers that the account is deleted. Its
 * key is not published again after that: the deletion is finished here (the account is no longer kept), or a mark that
 * outlasts a restart holds the key back. Read only through calls that exist before such a deletion was finished here.
 */
class EngineDeletionConfirmedAfterAFollowedMoveTest {
    private val crypto = createCryptoProvider()
    private val moved = "https://moved.example"

    /** A phone over the restored-stop rig's server, which this device reaches at its address and at [moved] too. */
    private fun env(): Env {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server, moved to server)),
            state, secure, crypto, { instance.now }, baked = null, storeBuild = false, stores = null,
            main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = files, keepsAtRest = { consent.on },
            contentStores = ContentStores(crypto, records, queue), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return Env(instance, server, files, state, secure, records, queue, consent, app)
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

    /** The operator signs the next card of [s]'s chain, at [origin]: the server's signed move. */
    private fun nextCard(s: FakeInstance, origin: String) {
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), origin, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp,
                s.now - 10_000 + s.cards.size * 1_000L),
        )
    }

    @Test fun aDeletionConfirmedAfterAFollowedMovePublishesNoKeyForTheMovedAccount() = runBlocking<Unit> {
        val e = env().ready()
        val userId = e.account().second
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "rig: the deletion's question opens")
        val screen: DeletionScreen = assertNotNull(e.app.snapshot.account?.deletion, "rig: the question is on show")
        assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        var judged: CardStatus? = null
        var followed: MoveResult? = null
        var movedTo: String? = null
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            // While the deletion's request is out: the server's next card names its new address, and the person follows it.
            nextCard(e.instance, moved)
            judged = (e.app.instance as EngineInstance).refresh()
            val card = e.app.snapshot.instance?.card as? InstanceCardState.Moved
            if (card != null) followed = e.app.instance.followMove(card)
            movedTo = e.app.keeper.session?.origin
        }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(screen, EMAIL, STRONG, null), "rig: the server answered that the account is deleted")
        assertIs<CardStatus.Moved>(judged, "rig: while the request was out, the server's card named its new address")
        assertEquals(MoveResult.DONE, followed, "rig: the move was followed while the request was out")
        assertEquals(moved, movedTo, "rig: the account kept here went to the new address with the move")
        // The content open now, where one is, reads the extensions' queue: the read that publishes the key.
        e.app.content?.let { assertEquals(ActionResult.Ok, it.readSaveQueue(), "rig: the content open now read the extensions' queue") }
        assertNull(e.queue.publication(),
            "an account its server said is deleted has no key published, also where a followed move took it to the new address while the request was out")
        val kept = e.app.keeper.session
        val marked = e.keysStarting(EngineAccountSettings.OUTCOME_UNKNOWN_KEY).any { it.endsWith("|$userId") }
        assertTrue(kept?.userId != userId || marked,
            "an account its server said is deleted is no longer kept here, or a mark that outlasts a restart holds its key back")
    }
}
