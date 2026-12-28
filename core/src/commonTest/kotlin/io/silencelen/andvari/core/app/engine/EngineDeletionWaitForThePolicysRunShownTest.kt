package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Delete account confirmed while the policy's run holds its lock: the yes waits for the run, and while it waits the page
 * shows the deletion under way, and a second press of the same yes sends nothing. Read only through calls that exist
 * before the wait counted as work.
 */
class EngineDeletionWaitForThePolicysRunShownTest {
    private val crypto = createCryptoProvider()

    @Test fun aYesWaitingForThePolicysRunIsShownUnderWayAndASecondPressSendsNothing() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId)
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "rig: the deletion's question is open")
        val screen = assertNotNull(e.app.snapshot.account?.deletion, "rig: the question")
        assertFalse(e.app.snapshot.busy, "rig: nothing is under way before the yes")
        val gate = CompletableDeferred<Unit>()
        val holder = launch { e.app.policyWipe.lock.hold { gate.await() } }
        yield()
        assertTrue(e.app.policyWipe.lock.held, "rig: the policy's run holds its lock")
        val first = async { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        yield()
        assertFalse(first.isCompleted, "rig: the yes waits for the run")
        assertTrue(e.app.snapshot.busy, "while the yes waits for the policy's run, the page shows the deletion under way")
        val second = withTimeoutOrNull(2_000) { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        assertEquals("UNDER_WAY", second?.name, "a second press while the first waits sends nothing")
        gate.complete(Unit)
        holder.join()
        assertEquals(DeletionResult.DONE, first.await(), "the first yes deletes the account once the run is over")
    }
}
