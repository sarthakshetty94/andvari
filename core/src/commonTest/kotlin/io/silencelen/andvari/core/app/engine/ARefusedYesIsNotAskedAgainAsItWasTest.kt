package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The forgetting of an earlier account had begun, and the phone refuses the yes that would finish it. The offer to forget the
 * account stands anew, at its first step, and counts again. The refused yes isn't taken a second time.
 */
class ARefusedYesIsNotAskedAgainAsItWasTest {
    private val steps = HeldWipeSteps(createCryptoProvider())

    @Test fun theOfferStandsAnewAtItsFirstStep() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps, failing = true)
        val asked = p.hasBegunToForgetAnEarlierAccount(steps)
        p.files.failDelete = true
        assertEquals(ForgetEarlierResult.NOT_ALL_REMOVED, p.app.entry.forgetEarlierAccount(asked), "the phone couldn't remove everything")
        val offer = assertNotNull(p.app.snapshot.earlierAccount, "the offer to forget the account stands")
        assertNotSame(asked, offer, "the question whose yes the phone refused is on show again as it was")
        assertFalse(offer.confirming, "the offer is at its first step")
        assertEquals(ForgetEarlierResult.STALE, p.app.entry.forgetEarlierAccount(asked), "the refused yes isn't taken again")
        p.files.failDelete = false
        assertTrue(p.app.entry.askToForgetEarlierAccount(offer), "the person can ask for it again")
        assertEquals(ForgetEarlierResult.FORGOTTEN, p.app.entry.forgetEarlierAccount(assertNotNull(p.app.snapshot.earlierAccount)), "the next yes is taken")
        assertNull(p.state.get(EngineAppApi.FORGETTING_KEY), "the forgetting is finished")
    }
}
