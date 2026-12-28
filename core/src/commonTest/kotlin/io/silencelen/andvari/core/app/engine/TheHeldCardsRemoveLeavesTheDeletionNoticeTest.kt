package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The card of the account a phone holds as its server's admin account stands on the first screen beside the notice of an
 * account deleted earlier, with one login that came in after the yes ([EntryScreen.FirstRun.accountDeleted]). The card's
 * Remove is an act on another line of that screen: the deletion's notice is still said after it, until its own Close.
 * Each step of the bed is one that another test takes:
 * - the deletion with its late login, and a second account at the same server under another address, its copy kept at
 *   rest: EditorLineOverTheDeletionNoticeRig's;
 * - the newest card naming that account as its server's operator: EngineHeldCardAfterARestartTest's;
 * - the next start, which keeps the account held, so its first screen says the notice the record of deletions begun
 *   still owes beside the card: EngineHeldCardAfterARestartTest's restart.
 */
class TheHeldCardsRemoveLeavesTheDeletionNoticeTest {
    private val crypto = createCryptoProvider()

    /** [inner] as a capture that read [key] before the yes sees it: that key published, the entries the queue's own. */
    private class KeyReadBefore(private val inner: SaveQueueStore, private val key: ByteArray) : SaveQueueStore by inner {
        override fun publication(): ByteArray? = key
    }

    /** A first run's account, its copy kept at rest, deleted; autofill catches one login while the server has the request. */
    private suspend fun deletedWithALateLogin(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId, "the bed: the account's own vault")
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "the bed: the deletion's question opens")
        val question = assertNotNull(e.app.snapshot.account?.deletion, "the bed: the deletion's question is on show")
        val keyRead = assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        val site = assertNotNull(ContentCapture.appSite("com.example.shop"), "the bed: the site reads")
        var late: SaveQueued? = null
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            late = ContentCapture.queue(KeyReadBefore(e.queue, keyRead), crypto, site, "late@example.com", "secret-late", e.instance.now)
        }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(question, EMAIL, STRONG, null), "the bed: the account is deleted")
        assertEquals(SaveQueued.QUEUED, late, "the bed: a login was caught while the server held the request")
        assertNotNull(e.state.get(EngineAccountSettings.DELETION_KEY), "rig: the record of deletions begun keeps the notice it owes")
        return e
    }

    /** From the first screen: a second account signed up at the same server under [OTHER], its copy kept at rest. */
    private suspend fun Env.otherAccountKeptAtRest() {
        val a = app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"), "the bed: the server's address")
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it), "the bed: the server is trusted again") }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()), "the bed: a sign-up begins there")
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), OTHER, true), "the bed: the other address")
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"), "the bed: the code")
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Bo", STRONG, true)), "the bed: the other account is made")
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit), "the bed: the kit's document")
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }), "the bed: the kit is confirmed")
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the bed: the other account's vault is open")
        a.lock()
        unlock()
        assertTrue(assertNotNull(a.vault, "the bed: the vault").keptAtRest, "the bed: the other account's copy is kept at rest")
    }

    /** The newest card names the account open now as its server's operator, and this phone checks it: the account is held. */
    private suspend fun Env.heldAsOperatorNow() {
        val u = assertNotNull(app.keeper.session, "the bed: signed in").userId
        val signing = assertNotNull(app.keeper.established, "the bed: the account is open").account.signing.publicKey
        val s = instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                u, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        app.instancePart.refresh()
        val first = assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "the bed: on ${app.snapshot.entry}")
        assertNotNull(first.heldAsOperator, "the bed: the account is held")
    }

    /** The next start's first screen: the held account's card on it and, beside it, the deletion's notice with its late login. */
    private suspend fun bed(): Env {
        val before = deletedWithALateLogin()
        before.otherAccountKeptAtRest()
        before.heldAsOperatorNow()
        runCatching { before.app.close() }
        val e = RestoredStopRig.env(crypto, from = before)
        val first = assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: the next start shows the first screen")
        assertNotNull(first.heldAsOperator, "the bed: with the held account's card")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, first.accountDeleted?.lateLine?.key, "the bed: and beside it the deletion's notice, with its late login")
        return e
    }

    @Test fun theHeldCardsRemoveLeavesTheDeletionNoticeSaid() = runBlocking<Unit> {
        val e = bed()
        val held = assertNotNull(assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: on the first screen").heldAsOperator, "the bed: the card")
        assertEquals(PlainResult.DONE, e.app.entry.removeHeldOperatorAccount(held), "the bed: the held account is removed")
        val after = assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: still on the first screen")
        assertNull(after.heldAsOperator, "the bed: the card is gone")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, after.accountDeleted?.lateLine?.key, "the held card's Remove leaves the deletion's notice, said until its own Close")
    }

    companion object {
        /** The other account's address. */
        const val OTHER = "bo@example.com"
    }
}
