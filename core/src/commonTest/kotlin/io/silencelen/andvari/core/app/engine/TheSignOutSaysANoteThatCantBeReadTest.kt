package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Every question of a sign-out says so if the account's note at rest can't be read, with the vault open or locked. The
 * cases are a read that fails, and a later version's note, which this build can't read. Nobody can tell what such a note
 * holds, and it may not stay through the sign-out.
 */
class TheSignOutSaysANoteThatCantBeReadTest {
    private val unknown = listOf(CopyKey.UNTOLD_UNKNOWN, CopyKey.UNTOLD_GOES)

    private class Bed(val e: RestoredStopRig.Env, val storage: ForgettingRoadsNoteRig.Storage, val note: String)

    private suspend fun bed(): Bed {
        val storage = ForgettingRoadsNoteRig.Storage()
        val e = ForgettingRoadsNoteRig.envOver(storage)
        e.copyAtRest()
        val s = assertNotNull(e.app.keeper.session, "the bed: signed in")
        assertEquals(emptyList(), assertNotNull(e.app.signOutCheck(), "the bed: a sign-out is offered").notedLines, "the bed: nothing is noted")
        return Bed(e, storage, ForgettingRoadsNoteRig.noteName(s.origin, s.userId))
    }

    @Test fun withTheVaultOpenTheQuestionSaysThatANoteCantBeRead() = runBlocking<Unit> {
        val b = bed()
        b.storage.broken = b.note
        assertEquals(unknown, assertNotNull(b.e.app.signOutCheck(), "the question stands").notedLines.map { it.key }, "with the vault open, the question says that a note can't be read, then its closing line")
    }

    @Test fun theLockScreensQuestionSaysThatANoteCantBeRead() = runBlocking<Unit> {
        val b = bed()
        b.e.app.lock()
        b.storage.broken = b.note
        assertEquals(unknown, assertNotNull(b.e.app.signOutCheck(), "the lock screen offers a sign-out").notedLines.map { it.key }, "the lock screen's question says it too")
    }

    @Test fun aLaterVersionsNoteIsSaidAsOneThatCantBeRead() = runBlocking<Unit> {
        val b = bed()
        // A cut of a kind this build does not know, as a later version may write it: Char(0x5B) and Char(0x5D) are the
        // brackets of its lists.
        val list = Char(0x5B)
        val end = Char(0x5D)
        val later = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":$list$list\"A_LATER_KIND\",0,1$end$end}"
        b.storage.inner.record(b.note).write(later.encodeToByteArray())
        assertEquals(unknown, assertNotNull(b.e.app.signOutCheck(), "the question stands").notedLines.map { it.key }, "the question says that the note can't be read")
    }

    @Test fun atAStartWhoseVaultWasNeverOpenedTheLockScreensQuestionSaysThatANoteCantBeRead() = runBlocking<Unit> {
        val b = bed()
        val next = startedAgain(b)
        assertNotNull(next.app.snapshot.locked, "the bed: the start keeps the account at its lock screen, and nothing opens its vault")
        b.storage.broken = b.note
        assertEquals(unknown, assertNotNull(next.app.signOutCheck(), "the start's lock screen offers a sign-out").notedLines.map { it.key }, "at a start whose vault was never opened, the lock screen's question says that a note can't be read")
    }

    /**
     * The next start over [b]'s server and stores, its process closed first, with its content's records read through
     * [b]'s storage, as [ForgettingRoadsNoteRig.envOver] makes a first process. Nothing opens the vault in that process, so
     * it holds no note of the account in memory.
     */
    private fun startedAgain(b: Bed): RestoredStopRig.Env {
        val from = b.e
        runCatching { from.app.close() }
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(io.silencelen.andvari.core.app.AppPlatform.ANDROID, "Device",
            io.silencelen.andvari.core.client.session.BearerTransport(mapOf(from.instance.origin to from.server)),
            RestoredStopRig.Stoppable(from.state, stop), RestoredStopRig.Stoppable(from.secure, stop), ForgettingRoadsNoteRig.crypto,
            { from.instance.now }, baked = null, storeBuild = false, stores = null, main = kotlinx.coroutines.Dispatchers.Unconfined,
            work = kotlinx.coroutines.Dispatchers.Unconfined, cacheFiles = from.files, keepsAtRest = { from.consent.on },
            contentStores = io.silencelen.andvari.core.app.content.ContentStores(ForgettingRoadsNoteRig.crypto, b.storage, from.queue),
            keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return RestoredStopRig.Env(from.instance, from.server, from.files, from.state, from.secure, b.storage.inner, from.queue, from.consent, app, stop)
    }
}
