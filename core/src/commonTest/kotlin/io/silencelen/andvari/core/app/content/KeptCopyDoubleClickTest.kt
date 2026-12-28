package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.KeptCopyDamagedFileRig
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A double click on a kept vault's "Copy its items to your personal vault" ([ContentController.saveVaultItemsToPersonal]):
 * both presses pass the content's own check while the first syncs, then the first copies and the engine refuses the
 * second. The press that runs keeps its progress, a lock that cuts it short is said at the next opening, and it says once
 * the file an earlier press left out. The refused press only says to wait; once its screen has left, it says nothing.
 * Only names an older engine has too are read here, so with the files of the two rigs this one compiles on it as well.
 */
class KeptCopyDoubleClickTest {
    private val k = KeptCopyDamagedFileRig
    private val fileLine = CopyKey.FILES_NOT_HANDED_OVER_ONE.fill(emptyList())

    @Test
    fun aSecondPressTheEngineRefuses_leavesThePressThatRunsItsProgress_andNoOtherCopyStarts() = runBlocking<Unit> {
        val r = ItemRig()
        bankCopiedWithoutItsFile(r)
        val c = KeptCopyNoticeRig.content(r)
        var shown: Pair<Int, Int>? = null
        var refused: ActionResult? = null
        var third: ActionResult? = null
        var asked = -1
        val (first, _) = doubleClick(r, c) { pressed ->
            shown = c.state.copying?.let { it.done to it.total }
            refused = pressed.await()
            val calls = r.server.calls
            third = c.saveVaultItemsToPersonal(r.shared)
            asked = r.server.calls - calls
        }
        assertEquals(0 to 1, shown, "as Mail's file comes down, the press that runs still shows its progress, 0 of 1, though a second press was refused: $refused")
        assertTrue(refused is ActionResult.Failed, "bed: the second press had its answer while the first copied Mail: $refused")
        assertEquals(ContentCopy.COPY_RUNNING to 0, (third as? ActionResult.Failed)?.message to asked, "a press meanwhile meets the content's own check, which tells it to wait, and asks the server nothing: $third")
        assertEquals(ActionResult.Ok, first, "bed: the press that runs copies Mail: $first")
    }

    @Test
    fun aSecondPressTheEngineRefuses_onlySaysToWait_withNoFileLeftOutOnItsLine() = runBlocking<Unit> {
        val r = ItemRig()
        bankCopiedWithoutItsFile(r)
        val (_, second) = doubleClick(r, KeptCopyNoticeRig.content(r))
        val refused = second.await()
        assertEquals(ContentCopy.COPY_RUNNING, (refused as? ActionResult.Failed)?.message, "the refused press only says to wait for the copy that runs, with no count of files left out: $refused")
    }

    @Test
    fun aSecondPressTheEngineRefuses_andThePressThatRunsSaysTheFileLeftOut_once() = runBlocking<Unit> {
        val r = ItemRig()
        bankCopiedWithoutItsFile(r)
        val c = KeptCopyNoticeRig.content(r)
        val (first, second) = doubleClick(r, c)
        val notice = c.state.notice.orEmpty()
        assertEquals(1, notice.split(fileLine).size - 1, "the press that runs says Bank's file, which an earlier press left out, once, on its own line: $notice")
        assertEquals(ActionResult.Ok, first, "bed: the press that runs copies Mail: $first")
        assertTrue(second.await() is ActionResult.Failed, "bed: the second press was refused")
    }

    @Test
    fun aLockJustAfterASecondPressWasRefused_isSaidAtTheNextOpening() = runBlocking<Unit> {
        val r = ItemRig()
        bankCopiedWithoutItsFile(r)
        val holder = UnsavedAtLock()
        val c = KeptCopyNoticeRig.content(r, holder)
        // Once the second press was refused, the content closes as a lock closes it, and the server is out of reach.
        val (first, second) = doubleClick(r, c) {
            c.close()
            r.server.offline = true
        }
        r.server.offline = false
        val cuts = KeptCopyNoticeRig.content(r, holder).state.lockCut.map { it.kind }
        assertEquals(listOf(LockCutKind.PERSONAL_COPY), cuts, "a lock that cuts the press that runs, just after a second press was refused, is said at the next opening: $cuts")
        assertTrue(second.await() is ActionResult.Failed, "bed: the second press was refused before the lock")
        assertTrue(first !is ActionResult.Ok, "bed: the lock cut the press that runs: $first")
    }

    @Test
    fun aSecondPressWhoseScreenLeft_leavesNoLineToWait_onceTheCopyHasEnded() = runBlocking<Unit> {
        val r = ItemRig()
        bankCopiedWithoutItsFile(r)
        val c = KeptCopyNoticeRig.content(r)
        val (first, second) = doubleClick(r, c, leave = true)
        val notice = c.state.notice.orEmpty()
        assertTrue(ContentCopy.COPY_RUNNING !in notice, "once the copy has ended, no line says to wait for it, though the second press's screen left before it was refused: $notice")
        assertTrue(second.isCancelled, "bed: the second press's screen left before its answer")
        assertEquals(ActionResult.Ok, first, "bed: the press that runs copies Mail: $first")
    }

    /**
     * A kept vault serving Bank, whose file the server no longer hands over, and Mail. Two presses on the engine itself
     * copied Bank without its file, as Mail's download failed at each, and no notice has said that file yet. Mail is left
     * to copy, and its file now comes down.
     */
    private suspend fun bankCopiedWithoutItsFile(r: ItemRig) {
        val mail = k.storedFile(r, "mail.txt", 2)
        val gone = AttachmentRef(r.id(), "bank.txt", 10, Bytes.toB64(r.crypto.randomBytes(32)))
        k.keep(r, k.bankThenMail(k.FIXED_IDS.take(2), gone, mail))
        r.server.refuseDownload = { id -> if (id == mail.id) 500 to "internal" else null }
        repeat(2) { r.engine.rescueHeldToPersonal(r.shared) }
        r.server.refuseDownload = null
        assertEquals(1, r.engine.heldVaults().single().itemCount, "bed: Bank is copied without its file, and Mail is left to copy")
    }

    /**
     * A double click on "Copy its items to your personal vault": the first press waits in its fresh sync until the second
     * has passed the content's own check and waits for that sync too. Then the first copies Mail, and as Mail's file comes
     * down, once the second press has had its answer, [whileMailComesDown] runs. With [leave], the second press's screen
     * leaves while that press waits. Returns the first press's answer, once it ends, and the second press.
     *
     * Its bed: the second press makes its own fresh sync while the first waits at Mail's file. That sync comes after
     * the content's own check, so that check did not stop the second press.
     */
    private suspend fun doubleClick(
        r: ItemRig,
        c: ContentController,
        leave: Boolean = false,
        whileMailComesDown: suspend (pressed: Deferred<ActionResult>) -> Unit = {},
    ): Pair<ActionResult, Deferred<ActionResult>> = coroutineScope {
        var second: Deferred<ActionResult>? = null
        var pulls = 0
        var downloads = 0
        var pullsWhileMailWaits = 0
        r.server.hold = { route ->
            if (route == "pull" && ++pulls == 1) {
                yield()
                if (leave) second?.cancel()
            }
            if (route == "download" && ++downloads == 1) {
                // The first press waits here, so a pull made meanwhile is the second press's own fresh sync.
                val before = pulls
                var turns = 0
                while (second?.isCompleted != true && turns++ < 8) yield()
                pullsWhileMailWaits = pulls - before
                second?.let { whileMailComesDown(it) }
            }
        }
        val first = async { c.saveVaultItemsToPersonal(r.shared) }
        second = async { c.saveVaultItemsToPersonal(r.shared) }
        val answer = first.await()
        r.server.hold = null
        assertTrue(pullsWhileMailWaits > 0, "bed: the second press made its own fresh sync while the first waited at Mail's file, so the content's own check did not stop it")
        answer to second!!
    }
}
