package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * A phone holds an account as its server's operator, over its copy at rest, and the card for it is on show. Where only
 * the copy's stop mark changes, the engine makes a new card, and a yes given to the card shown before is refused as
 * stale: nothing is deleted. Where nothing changes, the same card comes back, and a yes given to it is taken.
 */
class EngineOperatorHeldCardStopMarkMakesANewCardTest {
    private val crypto = createCryptoProvider()

    /** The hold, while the vault is open: a newer card names the account as its server's operator, and this phone checks it. */
    private suspend fun Env.hold() {
        val me = assertNotNull(app.keeper.session, "rig: signed in").userId
        val signing = assertNotNull(app.keeper.established, "rig: the vault is open").account.signing.publicKey
        val s = instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                me, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        app.instancePart.refresh()
    }

    /** The account held over its copy at rest, the copy not stopped: its address, its id and the copy's name. */
    private suspend fun Env.heldOverACopyNotStopped(): Triple<String, String, String> {
        copyAtRest()
        val (origin, userId) = account()
        val name = cacheName()
        hold()
        assertNotNull(
            assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "rig: on ${app.snapshot.entry}").heldAsOperator,
            "rig: the account is held",
        )
        assertNotNull(files.caches[name], "rig: the hold deletes nothing: the copy stays at rest")
        assertEquals(false, app.copyStopRead(origin, userId), "rig: the copy at rest reads as not stopped")
        return Triple(origin, userId, name)
    }

    @Test fun onlyTheStopMarkChangedMakesANewCardAndAYesToTheOneShownBeforeIsStale() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val (origin, userId, name) = e.heldOverACopyNotStopped()
        val shown = assertNotNull(e.app.heldAsOperator(), "rig: the account is held")
        val copy = assertNotNull(e.files.caches[name], "rig: the copy is at rest")
        val cursor = copy.cursor()
        ItemStore(copy).setRestoredStop(cursor, cursor + RestoredStopRig.JUMP)
        assertEquals(true, e.app.copyStopRead(origin, userId), "rig: the copy at rest reads as stopped")
        val now = assertNotNull(e.app.heldAsOperator(), "rig: the account is still held")
        assertEquals(shown.unsentChanges, now.unsentChanges, "rig: the same count of changes not sent")
        assertEquals(shown.keptNoCopy, now.keptNoCopy, "rig: the same word on the copy")
        assertEquals(shown.heldCopies, now.heldCopies, "rig: the same count of kept vaults")
        assertEquals(shown.caughtLoginsWaiting(e.queue), now.caughtLoginsWaiting(e.queue), "rig: the same caught logins")
        assertNotSame(shown, now, "only the stop mark changed, and the engine makes a new card")
        assertEquals(
            PlainResult.STALE, e.app.entry.removeHeldOperatorAccount(shown),
            "a yes given to the card shown before the stop mark changed is stale",
        )
        assertNotNull(e.files.caches[name], "nothing is deleted: the copy stays at rest")
        assertSame(now, e.app.heldAsOperator(), "the account is still held, under the new card")
    }

    @Test fun nothingChangedTheSameCardComesBackAndAYesToItIsTaken() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.heldOverACopyNotStopped()
        val shown = assertNotNull(e.app.heldAsOperator(), "rig: the account is held")
        assertSame(shown, e.app.heldAsOperator(), "nothing changed: the engine gives back the card on show")
        assertEquals(PlainResult.DONE, e.app.entry.removeHeldOperatorAccount(shown), "a yes given to the card on show is taken")
        assertNull(e.app.heldAsOperator(), "the account is no longer held")
    }
}
