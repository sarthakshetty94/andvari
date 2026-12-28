package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.noteName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.items.ItemCacheNames
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A yes to "Forget this server" covers what its question named, by kind and never by count: where what the notes still
 * have to tell is fewer kinds by the yes, every one of them named (the editor's work, told by the person's own Leave of
 * that editor, is no longer there), the yes still stands; where it holds a kind the question never named, the yes is
 * STALE, however few kinds are left. The bed: the vault open with its copy at rest, an editor in it holding work not
 * saved (the editor line), and the note of an account that signed out of this server before, there but unreadable (a
 * note that can't be told). Nothing reads the question again between the Leave and the yes, as an app's road runs.
 */
class AYesToForgetThisServerCoversLessTest {
    private val crypto = ForgettingRoadsNoteRig.crypto

    /** An account that signed out of the session's server before, whose note its sign-out kept. */
    private val signedOut = "0e0e0e0e-0000-4000-8000-00000000000a"

    private class Bed(val e: Env, val storage: ForgettingRoadsNoteRig.Storage, val at: String) {
        fun instance() = assertNotNull(e.app.snapshot.instance, "the server's card is on show")

        /** Leave, as the editor's own question hears it before the road goes on: the editor holds no work any more. */
        fun leave() = assertNotNull(e.app.content, "the vault is open").editorUnsaved(false)
    }

    private suspend fun bed(): Bed {
        val storage = ForgettingRoadsNoteRig.Storage()
        val e = ForgettingRoadsNoteRig.envOver(storage)
        e.copyAtRest()
        val at = assertNotNull(e.app.snapshot.instance, "the bed: the server's card is on show").label.origin
        // The note of an account that signed out of this server before: named where the forgetting finds it, as its sign-out
        // leaves it, and there but unreadable.
        EngineUnsavedKept(e.state, crypto).note(at, ItemCacheNames.keptPrefix(crypto, at, signedOut)) { true }
        storage.broken = noteName(at, signedOut)
        // An editor in the open vault holds work not saved yet.
        val c = assertNotNull(e.app.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        return Bed(e, storage, at)
    }

    private val asked = setOf(UnsavedAtLock.UntoldKind.NOT_SAVED, UnsavedAtLock.UntoldKind.UNKNOWN)

    @Test fun aYesToTheEditorLineAndANoteStillStandsForTheNoteAloneAfterTheLeave() = runBlocking<Unit> {
        val b = bed()
        val check = assertNotNull(b.e.app.instance.forgetServerCheck(b.instance()), "the bed: the question stands")
        assertEquals(asked, check.untold, "the bed: the question names the editor's work and the note that can't be told")
        b.leave()
        assertEquals(setOf(UnsavedAtLock.UntoldKind.UNKNOWN), b.e.app.untoldAtForget(b.at), "the bed: after the Leave, only the note is left, and the question named it")
        val r = b.e.app.instance.forgetServerConfirmed(check)
        assertNotEquals(PlainResult.STALE, r, "a yes to the editor's work and the note covers the note alone")
        assertNull(b.e.app.keeper.session, "and the server is forgotten: the session ended")
    }

    @Test fun aYesToTheEditorLineAndANoteIsStaleForFewerKindsThatHoldOneItNeverNamed() = runBlocking<Unit> {
        val b = bed()
        val check = assertNotNull(b.e.app.instance.forgetServerCheck(b.instance()), "the bed: the question stands")
        assertEquals(asked, check.untold, "the bed: the question names the editor's work and the note that can't be told")
        b.leave()
        // The note reads now, and what lies there is lines of loss said and not yet seen: a kind the question never named.
        b.storage.broken = null
        val lines = ItemCacheNames.keptPrefix(crypto, b.at, signedOut) + ContentStores.UNSHOWN_LINES
        assertTrue(b.e.records.record(lines).write(byteArrayOf(1)), "the bed: that record lies at rest")
        assertEquals(setOf(UnsavedAtLock.UntoldKind.MESSAGES), b.e.app.untoldAtForget(b.at), "the bed: one kind now, fewer than at the yes, and not one it named")
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerConfirmed(check), "a yes to more kinds never covers a kind it did not name")
        assertNotNull(b.e.app.keeper.session, "nothing is forgotten")
        val again = assertNotNull(b.e.app.instance.forgetServerCheck(b.instance()))
        assertNotSame(check, again, "the question is put again")
        assertEquals(setOf(UnsavedAtLock.UntoldKind.MESSAGES), again.untold, "and it names the new kind")
    }
}
