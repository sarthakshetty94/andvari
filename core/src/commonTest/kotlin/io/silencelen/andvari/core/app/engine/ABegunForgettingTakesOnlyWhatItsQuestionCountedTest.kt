package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The forgetting of an earlier account had begun when the phone refused one of its steps. Its question stays on show, and the
 * next yes finishes the forgetting. That yes, too, takes only what its question counted.
 */
class ABegunForgettingTakesOnlyWhatItsQuestionCountedTest {
    private val steps = HeldWipeSteps(createCryptoProvider())

    /** By the next yes a signed change of that account waits, which no question counted: it stays, and the question is put again. */
    @Test fun aChangeThatNoQuestionCountedStays() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps, failing = true)
        val asked = p.hasBegunToForgetAnEarlierAccount(steps)
        val waits = StoredVaultLogs.recordKey(asked.earlierUserId, VAULT, "pending")
        p.state.set(waits, """{"vaultId":"$VAULT","frame":"AAAA"}""")
        assertEquals(ForgetEarlierResult.NOT_CONFIRMED, p.app.entry.forgetEarlierAccount(asked), "the yes took a change that no question had counted")
        assertNotNull(p.state.get(waits), "the change still waits")
        val again = assertNotNull(p.app.snapshot.earlierAccount, "the question is put again")
        assertNotSame(asked, again, "as a new one")
        assertTrue(again.confirming, "at the step that takes the yes")
        assertEquals(1, again.unsentChanges, "it counts the change")
        assertEquals(ForgetEarlierResult.FORGOTTEN, p.app.entry.forgetEarlierAccount(again), "a yes to that question is taken")
        assertNull(p.state.get(waits), "and takes the change")
        assertNull(p.state.get(EngineAppApi.FORGETTING_KEY), "the forgetting is finished")
    }

    private companion object {
        const val VAULT = "BBBBBBBBBBBBBBBBBBBBBB"
    }
}
