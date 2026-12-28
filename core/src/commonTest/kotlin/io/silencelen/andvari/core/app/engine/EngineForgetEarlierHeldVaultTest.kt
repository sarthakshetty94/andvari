package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forget the earlier account on this device" deletes the vaults this device keeps for that account under Recently
 * removed (its held store, which the forgetting drops at the account's address). The second step says so, and a yes
 * given before that count changed forgets nothing: the confirmation is shown again with what holds now. The earlier
 * account here was signed out and then made again under the same address on another device, as the screens reach it; a
 * held store is left for it, as one whose delete did not happen at the sign-out stays. Read only through calls that exist
 * before the confirmation counted kept vaults; the line keys are named as text.
 */
class EngineForgetEarlierHeldVaultTest {
    private val crypto = createCryptoProvider()

    /** A vault kept under Recently removed, with no change parked in it, so the count of changes stays as it was. */
    private fun kept(id: String) =
        HeldVaultRecord(WireVault(id, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, emptyList(), Long.MAX_VALUE)

    /** [id] kept in the held store of [userId] at [origin], made where none is kept yet. */
    private fun Env.keepHeld(origin: String, userId: String, id: String) {
        assertNotNull(EngineHeldStore.using(app, origin, userId, make = true) { it.putHeld(kept(id)); true }, "rig: the held store opens")
    }

    /** From the first screen to the password screen of a sign-in at the rig's server. */
    private suspend fun Env.signInScreen(): EntryScreen.SignIn {
        val a = app
        a.entry.openSignIn(a.at())
        a.entry.openPasswordSignIn(a.at())
        assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), instance.origin))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        return a.at()
    }

    /**
     * The account was made here and signed out; then it was deleted and made again under the same address on another
     * device. One vault is kept here for the earlier account under Recently removed. The sign-in is refused with the
     * offer, and its second step is on show. The earlier account as (origin, user id).
     */
    private suspend fun Env.confirmingOverOneKeptVault(): Pair<String, String> {
        signUp()
        val (origin, earlier) = account()
        assertEquals(PlainResult.DONE, app.signOut(), "rig: signed out")
        instance.accounts.remove(RestoredStopRig.EMAIL)
        RestoredStopRig.env(crypto, from = this, otherDevice = true).signUp()
        keepHeld(origin, earlier, "kept-vault-1")
        assertEquals(1 to 0, EngineHeldStore.counts(app, origin, earlier), "rig: one vault kept, no change parked")
        assertEquals(SignInAnswer.IDENTITY_FAULT, app.entry.submitSignIn(signInScreen(), RestoredStopRig.EMAIL, RestoredStopRig.STRONG))
        val offer = assertNotNull(app.snapshot.earlierAccount, "rig: the offer stands")
        assertFalse(offer.keptCopy, "rig: signed out, no copy of the earlier account is kept")
        assertTrue(app.entry.askToForgetEarlierAccount(offer))
        assertTrue(assertNotNull(app.snapshot.earlierAccount).confirming, "rig: the second step is on show")
        return origin to earlier
    }

    @Test fun theSecondStepSaysTheVaultKeptUnderRecentlyRemovedGoes() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val (origin, earlier) = e.confirmingOverOneKeptVault()
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertEquals(
            listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_HELD_ONE", "REMADE_ACCOUNT_CONFIRM_ALWAYS"),
            confirm.confirmLines.map { it.key.name },
            "the vault kept under Recently removed goes with the forgetting: said before the yes",
        )
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm))
        assertEquals(0 to 0, EngineHeldStore.counts(e.app, origin, earlier), "the kept vault went with the forgetting")
        assertNull(e.app.snapshot.earlierAccount)
    }

    @Test fun aYesGivenBeforeAnotherVaultWasKeptForgetsNothingAndAsksAgain() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val (origin, earlier) = e.confirmingOverOneKeptVault()
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        e.keepHeld(origin, earlier, "kept-vault-2")
        assertEquals(2 to 0, EngineHeldStore.counts(e.app, origin, earlier), "rig: a second vault kept after the question")
        assertEquals(
            ForgetEarlierResult.NOT_CONFIRMED, e.app.entry.forgetEarlierAccount(confirm),
            "the yes was for one kept vault, and two go now: nothing is forgotten",
        )
        assertEquals(2 to 0, EngineHeldStore.counts(e.app, origin, earlier), "both kept vaults stay")
        val again = assertNotNull(e.app.snapshot.earlierAccount, "the confirmation is shown again")
        assertNotSame(confirm, again)
        assertTrue(again.confirming)
        assertEquals(
            listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_HELD", "REMADE_ACCOUNT_CONFIRM_ALWAYS"),
            again.confirmLines.map { it.key.name },
        )
        assertEquals(listOf(RestoredStopRig.EMAIL, "2"), again.confirmLines.first { it.key.name == "REMADE_ACCOUNT_CONFIRM_HELD" }.values)
        assertEquals(ForgetEarlierResult.STALE, e.app.entry.forgetEarlierAccount(confirm), "the older yes stays refused")
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(again))
        assertEquals(0 to 0, EngineHeldStore.counts(e.app, origin, earlier), "the kept vaults went with the yes to what held")
    }

    @Test fun twin_nothingKeptForTheEarlierAccountKeepsTheLinesAsBefore() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.signUp()
        val (origin, earlier) = e.account()
        assertEquals(PlainResult.DONE, e.app.signOut())
        e.instance.accounts.remove(RestoredStopRig.EMAIL)
        RestoredStopRig.env(crypto, from = e, otherDevice = true).signUp()
        assertEquals(0 to 0, EngineHeldStore.counts(e.app, origin, earlier), "rig: nothing kept")
        assertEquals(SignInAnswer.IDENTITY_FAULT, e.app.entry.submitSignIn(e.signInScreen(), RestoredStopRig.EMAIL, RestoredStopRig.STRONG))
        assertTrue(e.app.entry.askToForgetEarlierAccount(assertNotNull(e.app.snapshot.earlierAccount)))
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertEquals(listOf("REMADE_ACCOUNT_CONFIRM", "REMADE_ACCOUNT_CONFIRM_ALWAYS"), confirm.confirmLines.map { it.key.name })
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm))
    }
}
