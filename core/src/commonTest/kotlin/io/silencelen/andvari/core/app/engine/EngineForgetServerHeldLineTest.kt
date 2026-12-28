package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's count of the vaults kept under Recently removed that "Forget this server" deletes, and the line it draws:
 * the true number where every copy held there can be counted, "cannot tell" where one cannot (locked, another account's
 * copy, a stopped copy at rest beside a vault held in memory), never "cannot tell" for every vault held in memory, and
 * nothing at 0. The new keys are named as text.
 */
class EngineForgetServerHeldLineTest {
    private val crypto = createCryptoProvider()

    private fun kept(id: String) =
        HeldVaultRecord(WireVault(id, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, emptyList(), Long.MAX_VALUE)

    @Test fun theCountAndItsLineAreTheVaultsKeptThere() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val cache = assertNotNull(e.files.caches[e.cacheName()], "rig: the copy at rest")
        cache.putHeld(kept("kept-1"))
        val one = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(1, one.heldCopies)
        assertNull(one.countLine, "no change waits")
        assertEquals("FORGET_HELD_LOST_ONE", one.heldLine?.key?.name)
        assertEquals(listOf("1"), one.heldLine?.values)
        assertSame(one, e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)), "the same check while the count holds")
        cache.putHeld(kept("kept-2"))
        cache.putHeld(kept("kept-3"))
        val three = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(3, three.heldCopies)
        assertEquals("FORGET_HELD_LOST", three.heldLine?.key?.name)
        assertEquals(listOf("3"), three.heldLine?.values)
    }

    /** Locked, the copy at rest is not opened to count its kept vaults: "cannot tell", and the check asks. */
    @Test fun lockedTheCountCannotBeTold() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        assertNotNull(e.files.caches[e.cacheName()]).putHeld(kept("kept-1"))
        e.app.lock()
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertNull(check.heldCopies, "cannot tell, never none")
        assertEquals("FORGET_HELD_UNKNOWN", check.heldLine?.key?.name)
        assertTrue(check.needsConfirmation)
    }

    /** Another account's copy held at that server cannot be opened here, so what it keeps cannot be counted. */
    @Test fun anotherAccountsCopyThereMakesTheCountUnknown() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, _) = e.account()
        e.app.noteHeld(origin, "11111111-2222-4333-8444-555555555555")
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertNull(check.heldCopies)
        assertEquals("FORGET_HELD_UNKNOWN", check.heldLine?.key?.name)
    }

    /** A change waits and two vaults are kept: both lines, the count of changes first. */
    @Test fun keptVaultsWithAChangeWaitingGiveBothLines() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        e.server.down = false
        val cache = assertNotNull(e.files.caches[e.cacheName()])
        cache.putHeld(kept("kept-1"))
        cache.putHeld(kept("kept-2"))
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(1, check.unsentChanges, "rig: the save waits")
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, check.countLine?.key)
        assertEquals(2, check.heldCopies)
        assertEquals("FORGET_HELD_LOST", check.heldLine?.key?.name)
        assertEquals(listOf("2"), check.heldLine?.values)
    }

    /** Nothing kept: no count, no line, and whether it asks is the rest's alone. */
    @Test fun noKeptVaultCountsNoneAndDrawsNoLine() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(0, check.heldCopies)
        assertNull(check.heldLine)
        assertEquals(check.restoredStop || check.unsentChanges != 0, check.needsConfirmation, "only the rest decides")
    }

    /**
     * The account signed in again, and its vault is held in memory beside its own copy at rest, which is stopped by its mark
     * and keeps a vault under Recently removed: the forgetting deletes that copy too, and its holding area is not read, so
     * "cannot tell".
     */
    @Test fun aStoppedCopyAtRestBesideAVaultHeldInMemoryMakesTheCountUnknown() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        val name = first.cacheName()
        assertTrue(assertNotNull(first.app.vault).keptAtRest, "rig: open over the stopped copy at rest")
        assertNotNull(first.files.caches[name]).putHeld(kept("kept-at-rest"))
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        first.consent.on = false
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase, "rig: a new process at its first screen")
        e.files.memoryOnly = true
        assertEquals(SignInAnswer.DONE, e.signInAgain(), "rig: signed in again")
        assertFalse(assertNotNull(e.app.vault, "rig: a vault is open").keptAtRest, "rig: its vault is held in memory")
        assertFalse(name in e.files.deleted, "rig: the stopped copy stays at rest beside it")
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertTrue(check.restoredStop, "rig: the copy at rest beside it is a stop the forgetting ends")
        assertNull(check.heldCopies, "what that copy keeps is not read: cannot tell, never a smaller number")
        assertEquals("FORGET_HELD_UNKNOWN_STOPPED", check.heldLine?.key?.name, "over a stop: the line without its pointer")
    }

    /**
     * A vault held in memory whose copy at rest went ("Keep me signed in" off deleted the copy that was not stopped), over
     * files that give no check of whether a copy is at rest: they cannot tell that none is, so "cannot tell". The twin that
     * counts, over files whose check says none is there, is EngineHeldCopyAtRestCheckTest's.
     */
    @Test fun aVaultHeldInMemoryOverFilesThatCannotTellIsUnknown() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.copyAtRest()
        val name = e.cacheName()
        e.consent.on = false
        assertIs<EngineDesktopAppApi>(e.app).atRestConsentChanged()
        assertFalse(assertNotNull(e.app.vault, "rig: a vault is open").keptAtRest, "rig: held in memory only")
        assertTrue(name in e.files.deleted, "rig: the copy at rest went")
        e.files.noAtRestCheck = true
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertNull(check.heldCopies, "the files cannot tell whether a copy is at rest: cannot tell, never 0")
        assertEquals("FORGET_HELD_UNKNOWN", check.heldLine?.key?.name)
    }
}
