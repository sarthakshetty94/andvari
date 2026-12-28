package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A sign-out with the account's vault open, while the account's own note at rest can't be read. Nobody can tell what the
 * note holds, so the sign-out asks before it goes on.
 * [TheSignOutSaysANoteThatCantBeReadTest] has what the question says, and the lock screen's.
 */
class TheOpenSignOutAsksOverANoteThatCantBeReadTest {
    private class Bed(val e: RestoredStopRig.Env, val storage: ForgettingRoadsNoteRig.Storage)

    private suspend fun bed(): Bed {
        val storage = ForgettingRoadsNoteRig.Storage()
        val e = ForgettingRoadsNoteRig.envOver(storage)
        e.copyAtRest()
        assertNotNull(e.app.content, "the bed: the vault is open")
        assertFalse(assertNotNull(e.app.signOutCheck(), "the bed: a sign-out is offered").needsConfirmation, "the bed: nothing asks yet")
        return Bed(e, storage)
    }

    @Test fun withTheVaultOpenASignOutAsksFirstOverANoteThatCantBeRead() = runBlocking<Unit> {
        val b = bed()
        val s = assertNotNull(b.e.app.keeper.session, "the bed: signed in")
        b.storage.broken = ForgettingRoadsNoteRig.noteName(s.origin, s.userId)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, b.e.app.signOut(), "the plain sign-out asks first over a note that can't be read")
        val check = assertNotNull(b.e.app.signOutCheck(), "the question stands")
        assertTrue(check.needsConfirmation, "and asks")
        assertEquals(PlainResult.DONE, b.e.app.signOutConfirmed(check), "the yes to it signs out")
        assertNull(b.e.app.keeper.session, "and the account is signed out here")
    }

    @Test fun theOppositeWithNothingToTellThePlainSignOutGoesOn() = runBlocking<Unit> {
        val b = bed()
        assertEquals(PlainResult.DONE, b.e.app.signOut(), "nothing to tell: the plain sign-out signs out")
    }
}
