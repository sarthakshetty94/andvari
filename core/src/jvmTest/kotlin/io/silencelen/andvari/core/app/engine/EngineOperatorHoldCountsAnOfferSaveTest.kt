package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.ContentOfferSends
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.OfferSend
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A phone that holds an account as its server's operator counts, at the hold, a save from the weak-password offer whose
 * answer was lost, as a sign-out counts it: the account's removal deletes its record, so the card never says that no
 * change is lost. It reads the private offer record by reflection, as the test of the other ends does.
 */
class EngineOperatorHoldCountsAnOfferSaveTest {
    private val crypto = createCryptoProvider()

    /** A phone, signed up and opened again: the vault is open. */
    private fun env(): Env = runBlocking {
        val e = RestoredStopRig.env(crypto, desktop = false)
        e.signUp()
        e.app.lock()
        e.unlock()
        e
    }

    private fun Env.controller(): ContentController {
        val content = assertNotNull(app.vault).content
        return EngineVaultContent::class.java.getDeclaredField("controller").apply { isAccessible = true }.get(content) as ContentController
    }

    private fun ContentController.field(name: String): Any? =
        ContentController::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)

    /** A save from the weak-password offer whose put went and whose answer was lost. */
    private fun Env.offerSentAnswerLost() {
        val sends = controller().field("offerSends") as ContentOfferSends
        val (o, u) = account()
        val send = OfferSend(sends, o, u, "item-1", "vault-1", "change-1", 1L)
        assertTrue(sends.open(send), "bed: the record is written before the put goes")
        assertTrue(send.sending(null, null), "bed: the record holds the put as it went")
        assertEquals(setOf("change-1"), sends.held(), "bed: no answer came, so the record stays until a settle ends it")
    }

    /** The newest card names the open account as the operator, and this phone checks it now: the hold, its vault open. */
    private suspend fun Env.holdNow() {
        val me = assertNotNull(app.keeper.session).userId
        val signing = assertNotNull(app.keeper.established).account.signing.publicKey
        val s = server.instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                me, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        app.instancePart.refresh()
    }

    @Test fun anOfferSaveWhoseAnswerWasLostIsCountedAtTheHold() = runBlocking<Unit> {
        val e = env()
        e.offerSentAnswerLost()
        assertEquals(1, assertNotNull(e.app.signOutCheck(), "bed: signed in").unsentChanges, "bed: the sign-out counts the offer save")
        e.holdNow()
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase, "rig: the account is held")
        val held = assertNotNull(assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "on ${e.app.snapshot.entry}").heldAsOperator, "rig: the account is held")
        assertEquals(1, held.unsentChanges, "the offer save whose answer was lost is a change the removal deletes")
        assertFalse(
            held.removeLine.key.name == "OPERATOR_HELD_REMOVE_LOSES" && held.removeLine.values.lastOrNull() == "0",
            "never \"0 changes\" over it: ${held.removeLine.key} ${held.removeLine.values}",
        )
    }
}
