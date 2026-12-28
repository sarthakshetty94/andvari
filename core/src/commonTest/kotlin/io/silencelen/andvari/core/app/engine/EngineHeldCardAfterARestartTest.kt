package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The card of an account a phone holds as its server's admin account, after the app started again: a change that only the
 * memory of the earlier process held is never said to wait, while a change kept at rest is still counted as one.
 */
class EngineHeldCardAfterARestartTest {
    private val crypto = createCryptoProvider()

    /** A newer card names the signed-in account as its server's operator, and this phone checks it. */
    private suspend fun RestoredStopRig.Env.cardNamesMe(userId: String, signing: ByteArray) {
        val s = instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                userId, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        app.instancePart.refresh()
    }

    /** The hook a case calls to hold the account now: the card check, with the account's id and signing key read while open. */
    private fun RestoredStopRig.Env.holder(): suspend () -> Unit {
        val u = assertNotNull(app.keeper.session).userId
        val signing = assertNotNull(app.keeper.established).account.signing.publicKey
        return { cardNamesMe(u, signing) }
    }

    private fun RestoredStopRig.Env.held(): HeldOperatorAccount =
        assertNotNull(assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "rig: on ${app.snapshot.entry}").heldAsOperator, "rig: the account is held")

    /** One change waits, its push refused while the server is down; then the newest card makes the account the admin account. */
    private suspend fun RestoredStopRig.Env.heldWithOneChange(): HeldOperatorAccount {
        val hold = holder()
        server.down = true
        runCatching { assertNotNull(app.content).saveLogin(null, login("Shop"), null) }
        server.down = false
        hold()
        return held()
    }

    /**
     * One change waits that only this process's memory holds: Shop is saved and sent, then a save of it with a new file is
     * kept to finish, its file's sending unanswered, in the account's records held in memory. (A vault held in memory keeps
     * in its queue no save that the server did not answer, so there the change cannot be a push refused while the server is
     * down.) Then the newest card makes the account the admin account.
     */
    private suspend fun RestoredStopRig.Env.heldWithOneSaveKept(): HeldOperatorAccount {
        val hold = holder()
        val c = assertNotNull(app.content, "rig: the vault is open")
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Shop"), null), "rig: Shop is saved and sent")
        val id = c.state.items.single { it.name == "Shop" }.itemId
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("a.txt", "bytes of a.txt".encodeToByteArray()), "rig: a file is added")
        assertIs<ActionResult.Failed>(c.saveLogin(id, login("Shop"), null), "rig: the file's sending got no answer")
        assertEquals(1, c.keptSavesWaiting(), "rig: the save is kept to finish")
        hold()
        return held()
    }

    @Test fun aChangeOnlyTheMemoryHeldIsNeverSaidToWaitAfterARestart() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        // The platform keeps nothing at rest, so the vault and the account's records are held in memory, while the
        // server's rules allow a copy. (On a phone the same holds after the rules lift, before the vault is composed again.)
        // The rules allow files too, so a save with a file can be kept to finish.
        e.server.fileMaxBytes = 1_000_000
        e.consent.on = false
        e.signUp()
        e.app.lock()
        e.unlock()
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "rig: the vault is held in memory only")
        val held = e.heldWithOneSaveKept()
        assertEquals(1, held.unsentChanges, "rig: the change was counted at the hold")
        assertFalse(held.keptNoCopy, "rig: the card does not say that this phone kept no copy")
        runCatching { e.app.close() }
        val again = RestoredStopRig.env(crypto, from = e).held()
        assertTrue(
            again.removeLine.key.name.startsWith("OPERATOR_HELD_REMOVE_UNKNOWN"),
            "after a restart, the question never says that a change only the memory held hasn't synced yet: ${again.removeLine.key}",
        )
        assertEquals(CopyKey.OPERATOR_HELD_NOT_STORED_UNKNOWN, again.notStoredLine?.key, "and the card says this phone may not have stored every change that hadn't synced")
    }

    @Test fun aChangeKeptAtRestIsStillCountedAfterARestart() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        assertTrue(assertNotNull(e.app.vault).keptAtRest, "rig: the copy is at rest")
        val held = e.heldWithOneChange()
        assertEquals(1, held.unsentChanges, "rig: the change was counted at the hold")
        runCatching { e.app.close() }
        val again = RestoredStopRig.env(crypto, from = e).held()
        assertEquals(1, again.unsentChanges, "the change kept at rest is still counted after a restart")
        assertTrue(
            again.removeLine.key.name.startsWith("OPERATOR_HELD_REMOVE_LOSES"),
            "and the question still says it as one change that hasn't synced: ${again.removeLine.key}",
        )
        assertNull(again.notStoredLine, "and the card says nothing of changes this phone may not have stored")
    }
}
