package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.passkeyFor
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.process
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame

/**
 * Deleting the account deletes the passkeys that the AutoFill extension made and the vault hasn't taken in yet, each with
 * the only copy of its private key. The page's yes holds for the very passkeys the page counted: where one was taken in
 * and another one made since, the number reads the same, and the yes is refused before anything is sent. The passkey that
 * came stays, and the page is put again with it. A sign-out keeps those passkeys on the device, and its question says so:
 * its yes holds for the very passkeys that it named as well.
 */
class AYesCountsTheWaitingPasskeysThemselvesTest {

    @Test fun deletingTheAccountWithAnotherPasskeyInTheCountedOnesPlace() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val p = process(passkeys)
        var counted = ""
        val q = TheVeryEntriesRig.deletingTheAccount(p) { origin, userId -> counted = passkeys.passkeyFor(origin, userId) }
        val asked = q.ask() as DeletionScreen
        assertEquals(1, asked.queuedPasskeys, "rig: the page counts the passkey that waits")
        passkeys.remove(counted)
        val came = passkeys.passkeyFor(q.of.first, q.of.second)
        assertEquals(DeletionResult.STALE, q.yes(asked), "the yes was given for a passkey that is gone: it takes no other")
        assertFalse(p.e.server.sent.any { it.route == WireRoute.ACCOUNT_DELETE }, "nothing was sent: the account stands")
        assertEquals(setOf(came), passkeys.entries().keys, "the passkey that came meanwhile still waits")
        val again = q.ask() as DeletionScreen
        assertNotSame(asked, again, "the page is put again as a new one")
        assertEquals(1, again.queuedPasskeys, "it counts the passkey that waits now")
        assertEquals(DeletionResult.DONE, q.yes(again), "a yes to that page is taken")
        assertEquals(emptySet(), passkeys.entries().keys, "and takes the passkey that it counted")
    }

    @Test fun signingOutWithAnotherPasskeyInTheCountedOnesPlace() = runBlocking<Unit> {
        val passkeys = InMemorySaveQueue()
        val p = process(passkeys)
        val q = TheVeryEntriesRig.signingOut(p)
        val counted = passkeys.passkeyFor(q.of.first, q.of.second)
        val asked = q.ask() as SignOutCheck
        assertEquals(1, asked.queuedPasskeys, "rig: the question counts the passkey that waits")
        passkeys.remove(counted)
        val came = passkeys.passkeyFor(q.of.first, q.of.second)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, q.yes(asked), "the yes was given for a passkey that is gone: the question is put again")
        assertNotNull(p.e.app.keeper.session, "nothing has ended: the account is signed in")
        assertEquals(setOf(q.counted), q.waiting(), "and the login that autofill caught still waits")
        val again = q.ask() as SignOutCheck
        assertNotSame(asked, again, "the question is a new one")
        assertEquals(1, again.queuedPasskeys, "it counts the passkey that waits now")
        assertEquals(PlainResult.DONE, q.yes(again), "a yes to that question is taken")
        assertEquals(setOf(came), passkeys.entries().keys, "the passkey stays on the device, as the question said")
    }
}
