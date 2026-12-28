package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.client.items.HeldPick
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.KeptCopyDamagedFileRig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * "Copy its items to your personal vault" on a kept vault, and, as that copy starts, a bring of one of its logins into
 * the personal vault: both pass the content's own check while the copy makes its fresh sync, so both run at once. A lock
 * that cuts one of them says how far that one got, with its own numbers: after the other has ended, and while both run.
 * Only names an older engine has too are read here, so with the files of the two rigs this one compiles on it as well.
 */
class KeptCopyBesideABringTest {
    private val k = KeptCopyDamagedFileRig
    private val bank = k.FIXED_IDS.first()
    private val mail = k.FIXED_IDS.elementAt(1)
    private val rescueRun = CoroutineName("rescue")
    private val bringRun = CoroutineName("bring")

    @Test
    fun aLockAfterTheCopyBesideItEnded_saysHowFarTheBringGot() = runBlocking<Unit> {
        val r = ItemRig()
        keepBankAndMail(r)
        val holder = UnsavedAtLock()
        val c = KeptCopyNoticeRig.content(r, holder)
        bothRun(r, c) { rescue, bring ->
            // The copy goes on and ends while the bring waits. Then the content closes as a lock closes it, the server is
            // out of reach, and the bring goes on.
            val first = rescue.go()
            assertEquals(ActionResult.Ok, first, "bed: the copy beside the bring ended before the lock: $first")
            lock(r, c)
            bring.go()
        }
        val told = toldAtTheNextOpening(r, holder)
        assertEquals(listOf("VAULT_COPY 0 of 1"), told, "a lock that cuts the bring after the copy beside it ended says how far the bring got, 0 of 1: $told")
    }

    @Test
    fun aLockWhileBothRun_saysHowFarEachGot_withItsOwnNumbers() = runBlocking<Unit> {
        val r = ItemRig()
        keepBankAndMail(r)
        val holder = UnsavedAtLock()
        val c = KeptCopyNoticeRig.content(r, holder)
        bothRun(r, c) { rescue, bring ->
            // Both wait as they send their first login. The content closes as a lock closes it and the server is out of
            // reach; then the copy goes on, and after it the bring.
            lock(r, c)
            rescue.go()
            bring.go()
        }
        val told = toldAtTheNextOpening(r, holder).sorted()
        assertEquals(listOf("PERSONAL_COPY 0 of 2", "VAULT_COPY 0 of 1"), told, "a lock while both run says how far each got, each with its own numbers: the copy 0 of 2, the bring 0 of 1: $told")
    }

    /** A kept vault holding Bank and Mail, neither with a file, both still to copy. */
    private fun keepBankAndMail(r: ItemRig) =
        k.keep(r, listOf(KeptCopyDamagedFileRig.Login(bank, "Bank", emptyList()), KeptCopyDamagedFileRig.Login(mail, "Mail", emptyList())))

    /** The content closes as a lock closes it, and the server is out of reach. */
    private suspend fun lock(r: ItemRig, c: ContentController) {
        c.close()
        r.server.offline = true
    }

    /** What the next opening says a lock cut short, each as its kind and how far it got, as "VAULT_COPY 0 of 1". */
    private suspend fun toldAtTheNextOpening(r: ItemRig, holder: UnsavedAtLock): List<String> {
        r.server.offline = false
        return KeptCopyNoticeRig.content(r, holder).state.lockCut.map { "${it.kind} ${it.done} of ${it.total}" }
    }

    /** One of the two runs, waiting as it sends its first login. */
    private class Waiting<T>(private val run: Deferred<T>, private val gate: CompletableDeferred<Unit>) {
        /** Lets it go on; its answer once it ends. */
        suspend fun go(): T {
            gate.complete(Unit)
            return run.await()
        }
    }

    /**
     * The copy of the kept vault, and the bring of Mail out of it into the personal vault, pressed just after. The copy's
     * fresh sync waits once, so the bring passes the content's own check too and waits for that sync. Then each waits as
     * it sends its first login, until the case lets it go on; the case's steps run once both wait. Each run is told apart
     * by the name of its coroutine.
     *
     * Its bed: as each run first waits, the screen counts to that run's own total, the copy's 2 and the bring's 1.
     * So each run waits after it has shown its own progress, and the copy waits before the bring shows its own. A run
     * that does not reach its wait within a minute fails the bed, so the case never hangs.
     */
    private suspend fun bothRun(r: ItemRig, c: ContentController, steps: suspend (rescue: Waiting<ActionResult>, bring: Waiting<HeldBrought>) -> Unit) = coroutineScope {
        val rescueGoes = CompletableDeferred<Unit>()
        val bringGoes = CompletableDeferred<Unit>()
        // What the screen counts to as each run first waits, or null where the run ends without waiting.
        val rescueWaits = CompletableDeferred<Int?>()
        val bringWaits = CompletableDeferred<Int?>()
        var pulls = 0
        r.server.hold = { route ->
            val who = currentCoroutineContext().get(CoroutineName)
            if (route == "pull" && ++pulls == 1) yield()
            if (route == "push" && who == rescueRun) {
                rescueWaits.complete(c.state.copying?.total)
                rescueGoes.await()
            }
            if (route == "push" && who == bringRun) {
                bringWaits.complete(c.state.copying?.total)
                bringGoes.await()
            }
        }
        val rescue = async(rescueRun) {
            try {
                c.saveVaultItemsToPersonal(r.shared)
            } finally {
                rescueWaits.complete(null)
            }
        }
        val bring = async(bringRun) {
            try {
                c.bringHeldItemsInto(r.shared, r.personal, listOf(HeldPick(mail, null)))
            } finally {
                bringWaits.complete(null)
            }
        }
        try {
            val shown = withTimeoutOrNull(longestWait) { rescueWaits.await() } to withTimeoutOrNull(longestWait) { bringWaits.await() }
            assertEquals(2 to 1, shown, "bed: as each run first waits at a push of its own, the screen counts to that run's own total, the copy's 2 and the bring's 1 (null where it did not wait within a minute, or nothing showed): $shown")
            steps(Waiting(rescue, rescueGoes), Waiting(bring, bringGoes))
        } finally {
            rescueGoes.complete(Unit)
            bringGoes.complete(Unit)
        }
        r.server.hold = null
    }

    /**
     * How long the case waits for each run to reach its wait, in real time (runBlocking keeps the real clock): meant to be
     * far longer than a slow machine takes.
     */
    private val longestWait = 60_000L
}
