package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Delete account gets a yes that was given to an older page. Nothing is deleted, and the answer has a line of its own, which
 * says that nothing was deleted and that the page has changed.
 */
class AYesToADeletionPageThatChangedSaysSoTest {
    @Test fun thePageNamesAnotherVaultByNow() = runBlocking<Unit> {
        val b = ADeletionsPlanRig.make(createCryptoProvider())
        b.serverSays(goes = listOf(b.own))
        val older = b.open()
        b.serverSays(goes = listOf(b.own, ADeletionsPlanRig.TRAVEL))
        b.open()
        val answer = b.yes(older)
        assertEquals(DeletionResult.STALE, answer, "rig: the yes was given to the page before")
        assertEquals(0, b.requests(), "rig: nothing was sent")
        assertEquals("DELETION_PAGE_CHANGED", answer.sentence?.name, "the line doesn't say that nothing was deleted, nor that the page has changed")
    }
}
