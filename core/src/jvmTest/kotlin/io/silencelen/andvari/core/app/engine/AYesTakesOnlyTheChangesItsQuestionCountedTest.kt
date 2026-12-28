package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.ContentKeptSaves
import io.silencelen.andvari.core.app.content.ContentMoves
import io.silencelen.andvari.core.app.content.ContentOfferSends
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.KeptRead
import io.silencelen.andvari.core.app.content.OfferSend
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.Question
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.confirmingTheEarlierAccount
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.crypto
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.heldCard
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.hold
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.kept
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.items.MovePlan
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.ItemUpload
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * A yes that deletes changes which haven't synced holds for the very changes its question counted, not for how many they
 * are. Between the question and the yes, one change can reach the server while another comes to wait: the number reads the
 * same, and the change that waits now is another one. The yes is refused, that change stays, and the question is put again
 * as a new one, whose yes is taken.
 */
class AYesTakesOnlyTheChangesItsQuestionCountedTest {

    /** A process whose server takes files. */
    private fun process(): TheVeryEntriesRig.Process = TheVeryEntriesRig.process().also { it.e.server.fileMaxBytes = 1_000_000 }

    /** The questions over an account whose vault is open. */
    private val overAnOpenVault = linkedMapOf<String, suspend () -> Question>(
        "signing out" to { TheVeryEntriesRig.signingOut(process()) },
        "forgetting the server" to { TheVeryEntriesRig.forgettingTheServer(process()) },
        "forgetting the account after a deletion with no answer" to { TheVeryEntriesRig.forgettingAfterAnUnansweredDeletion(process()) },
        "deleting the account" to { TheVeryEntriesRig.deletingTheAccount(process()) },
    )

    /**
     * What waits on the device. [first] comes to wait before the question is asked. [second] happens after it: what waited is
     * gone, and one other change waits. [now]: what waits, by name.
     */
    private class Waiting(val first: suspend () -> Unit, val second: suspend () -> Unit, val now: () -> Set<String>)

    /** How many changes a question says go. */
    private fun unsent(asked: Any): Int? = when (asked) {
        is SignOutCheck -> asked.unsentChanges
        is ForgetServerCheck -> asked.unsentChanges
        is ForgetUnknownDeletion -> asked.unsentChanges
        is DeletionScreen -> asked.unsentChanges
        is EarlierAccountKnown -> asked.unsentChanges
        is HeldOperatorAccount -> asked.unsentChanges
        else -> error("rig: no question of these: $asked")
    }

    private fun anotherChangeTookItsPlace(questions: Map<String, suspend () -> Question>, waiting: (Question) -> Waiting) = runBlocking<Unit> {
        val said = LinkedHashMap<String, String>()
        for ((end, question) in questions) {
            val q = question()
            val w = waiting(q)
            w.first()
            said[end] = theOlderYes(end, q, w)
        }
        assertEquals(questions.keys.associateWith { REFUSED }, said, "the yes was given for another change")
    }

    /** What the yes to the question of [end] does once another change took the place of the one it counted. */
    private suspend fun theOlderYes(end: String, q: Question, w: Waiting): String {
        q.e.app.publish()
        val asked = q.ask()
        assertEquals(1, unsent(asked), "rig: $end: the question counts the change that waits")
        q.e.app.publish()
        assertSame(asked, q.ask(), "rig: $end: while nothing that it counts changes, the question on show stands")
        val before = w.now()
        w.second()
        val now = w.now()
        assertEquals(1, now.size, "rig: $end: one change waits")
        assertEquals(emptySet(), now intersect before, "rig: $end: it is another one")
        val answer = q.yes(asked)
        val stays = w.now() == now
        if (answer != q.refused || !stays) return "answered $answer; what waits now ${if (stays) "stays" else "went"}"
        val again = q.ask()
        assertNotSame(asked, again, "$end: the question is put again as a new one")
        assertEquals(1, unsent(again), "$end: it counts the change that waits now")
        assertEquals(q.done, q.yes(again), "$end: a yes to that question is taken")
        assertEquals(emptySet(), w.now(), "$end: and takes the change that it counted")
        return REFUSED
    }

    private fun Env.content(): VaultContent = assertNotNull(app.content, "rig: the vault is open")

    /** The part [name] of the open vault's content, which none of the app's calls shows. */
    private fun Env.part(name: String): Any {
        val controller = EngineVaultContent::class.java.getDeclaredField("controller").apply { isAccessible = true }.get(assertNotNull(app.vault).content)
        return ContentController::class.java.getDeclaredField(name).apply { isAccessible = true }.get(controller)
    }

    // ---- a change syncs, and a conflict copy waits in its place ----

    /** A login named [name] with a file, saved while the server answers. Its id. */
    private suspend fun Env.savedWithItsFile(name: String): String {
        server.down = false
        server.filesAnswer = true
        content().openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, content().addAttachment("$name.bin", ByteArray(16) { it.toByte() }), "rig: the file is added")
        assertEquals(ActionResult.Ok, content().saveLogin(null, login(name), null), "rig: the login is saved")
        assertEquals(ActionResult.Ok, content().syncQuietly(), "rig: the server has it")
        return content().state.items.single { it.name == name }.itemId
    }

    private fun changed(name: String, to: String) = LoginInput(name, "me", to, listOf("https://$name.test"), "", "", false)

    /**
     * Another device of the account saves a change of the login [id] that this one hasn't seen. Then the one change that waits
     * here reaches the server, which keeps it over that version and gives that version back, as a server answers a change made
     * on an older version. The version has a file, and the server doesn't answer for files: its conflict copy waits here.
     */
    private suspend fun Env.syncsOverAnotherDevicesVersion(id: String) {
        server.down = false
        val other = RestoredStopRig.env(crypto, from = this, otherDevice = true)
        assertEquals(SignInAnswer.DONE, other.signInAgain(), "rig: the other device signs in")
        assertEquals(ActionResult.Ok, other.content().syncQuietly(), "rig: the other device reads the login")
        assertEquals(ActionResult.Ok, other.content().saveLogin(id, changed("Doc", "from there"), null), "rig: the other device saves its change")
        assertEquals(ActionResult.Ok, other.content().syncQuietly(), "rig: the server has it")
        other.app.close()
        server.filesAnswer = false
        server.during[WireRoute.PUSH] = {
            val request = WireJson.json.decodeFromString(PushRequest.serializer(), assertNotNull(server.sent.last { it.route == WireRoute.PUSH }.body))
            val mine = request.mutations.single()
            val put = assertNotNull(mine.item, "rig: it is a change of the login")
            val theirs = server.items.single { it.itemId == mine.itemId }
            assertEquals(1, theirs.attachmentIds.size, "rig: the other device's version has the file")
            server.rev++
            server.items.remove(theirs)
            server.items += SyncItem(id, mine.vaultId, server.rev, instance.now, instance.now, false, true, put.formatVersion, put.attachmentIds, put.blob)
            val answer = PushResponse(server.rev, listOf(MutationResult(mine.mutationId, MutationStatus.CONFLICT, server.rev, theirs)))
            server.override[WireRoute.PUSH] = WireResult.Ok(WireJson.json.encodeToString(PushResponse.serializer(), answer), 200)
        }
        content().syncQuietly()
        assertNotNull(server.override.remove(WireRoute.PUSH), "rig: the change reached the server")
        assertEquals(emptyList(), assertNotNull(app.vault).queued().pending, "rig: the change has synced")
    }

    private fun aConflictCopyIn(q: Question): Waiting {
        val e = q.e
        var id = ""
        return Waiting(
            first = {
                id = e.savedWithItsFile("Doc")
                e.server.down = true
                assertEquals(ActionResult.Ok, e.content().saveLogin(id, changed("Doc", "from here"), null), "rig: the change is saved, and waits")
            },
            second = { e.syncsOverAnotherDevicesVersion(id) },
            now = { e.app.vault?.let { v -> v.queued().pending.map { it.mutationId }.toSet() + v.items.waitingConflictCopies() }.orEmpty() },
        )
    }

    @Test fun aConflictCopyWaitsInThePlaceOfAChangeThatSynced() = anotherChangeTookItsPlace(overAnOpenVault, ::aConflictCopyIn)

    // ---- the other changes that can wait while the vault is open ----

    /** A login is saved while the server gives no answer. */
    private suspend fun Env.savedOffline(name: String) {
        server.down = true
        assertEquals(ActionResult.Ok, content().saveLogin(null, login(name), null), "rig: the login is saved, and waits")
    }

    @Test fun aLoginSavedWithNoConnection() = anotherChangeTookItsPlace(overAnOpenVault) { q ->
        val e = q.e
        Waiting(
            first = { e.savedOffline("First") },
            second = {
                e.server.down = false
                assertEquals(ActionResult.Ok, e.content().syncQuietly(), "rig: the server takes it")
                e.savedOffline("Second")
            },
            now = { e.app.vault?.queued()?.pending?.map { it.mutationId }?.toSet().orEmpty() },
        )
    }

    /** A new login with a file, saved while the server doesn't answer for files: the save is kept to be finished later. */
    private suspend fun Env.savedWithAFileThatGetsNoAnswer(name: String) {
        server.filesAnswer = false
        content().openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, content().addAttachment("$name.bin", ByteArray(16) { it.toByte() }), "rig: the file is added")
        assertIs<ActionResult.Failed>(content().saveLogin(null, login(name), null), "rig: the file gets no answer")
    }

    /** The saves kept to be finished, each by the id its change goes under. */
    private fun Env.keptSaves(): Set<String> {
        if (app.vault == null) return emptySet()
        val read = (part("kept") as ContentKeptSaves).load() as? KeptRead.Read
        return assertNotNull(read, "rig: the kept saves are read").value.map { "${it.changeId}" }.toSet()
    }

    @Test fun aSaveKeptToBeFinished() = anotherChangeTookItsPlace(overAnOpenVault) { q ->
        val e = q.e
        Waiting(
            first = { e.savedWithAFileThatGetsNoAnswer("First") },
            second = {
                e.server.filesAnswer = true
                assertEquals(ActionResult.Ok, e.content().saveLogin(null, login("First"), null), "rig: the editor's next try is taken")
                e.savedWithAFileThatGetsNoAnswer("Second")
            },
            now = { e.keptSaves() },
        )
    }

    /** The editor that is still open saves other text, and that save gets no answer either: it is kept in the place of the first. */
    @Test fun anotherTextOfTheSameEditor() = anotherChangeTookItsPlace(overAnOpenVault) { q ->
        val e = q.e
        Waiting(
            first = { e.savedWithAFileThatGetsNoAnswer("First") },
            second = { assertIs<ActionResult.Failed>(e.content().saveLogin(null, changed("First", "other"), null), "rig: the file gets no answer") },
            now = { e.keptSaves() },
        )
    }

    /** A move that was cut short between the copy and the removal, planned as the app plans one: it is kept to be finished. */
    private fun Env.moveKept(plan: String) {
        val planned = MovePlan(plan, "item-1", "vault-1", 1L, "vault-2", "copy-of-$plan", true, emptyList())
        assertIs<ContentMoves.Prepared.Run>((part("moves") as ContentMoves).prepare("item-1", 1L, "vault-2", true, false) { planned }, "rig: the move is planned")
    }

    @Test fun aMoveKeptToBeFinished() = anotherChangeTookItsPlace(overAnOpenVault) { q ->
        val e = q.e
        Waiting(
            first = { e.moveKept("plan-1") },
            second = {
                (e.part("moves") as ContentMoves).finished("item-1", "vault-2", true)
                e.moveKept("plan-2")
            },
            now = { setOfNotNull(e.app.vault?.let { (e.part("moves") as ContentMoves).kept("item-1", "vault-2", true)?.gesture?.gestureId }) },
        )
    }

    /** The app offered to change a weak password, and the save of the new one got no answer. */
    private fun Env.offerSent(change: String, from: Long = 1L) {
        val sends = part("offerSends") as ContentOfferSends
        val (origin, userId) = account()
        val send = OfferSend(sends, origin, userId, "item-1", "vault-1", change, from)
        assertEquals(true, sends.open(send) && send.sending(null, null), "rig: the save went, and its record holds it")
    }

    @Test fun aSaveFromAnOfferWithNoAnswer() = anotherChangeTookItsPlace(overAnOpenVault) { q ->
        val e = q.e
        Waiting(
            first = { e.offerSent("change-1") },
            second = {
                assertEquals(true, (e.part("offerSends") as ContentOfferSends).settled("change-1"), "rig: its answer came")
                e.offerSent("change-2")
            },
            now = { e.app.vault?.let { (e.part("offerSends") as ContentOfferSends).held() }.orEmpty() },
        )
    }

    /** The change [id], made in a vault that was then taken away from the account: it waits with the vault's kept copy. */
    private fun Question.keptVaultWith(id: String, sealed: String = "AAAA") {
        atRest().removeHeld("kept-1")
        atRest().putHeld(keptWith(id, sealed))
    }

    private fun Question.atRest(): VaultCache = assertNotNull(e.files.caches[copy], "rig: the copy at rest")

    private fun keptWith(id: String, sealed: String = "AAAA") =
        kept("kept-1").copy(parked = listOf(Mutation(id, "put", "item-1", "kept-1", 0L, ItemUpload(1, emptyList(), sealed))))

    @Test fun aChangeInAVaultThatWasTakenAway() = anotherChangeTookItsPlace(overAnOpenVault) { q ->
        Waiting(
            first = { q.keptVaultWith("change-1") },
            second = { q.keptVaultWith("change-2") },
            now = { q.e.files.caches[q.copy]?.heldVaults()?.flatMap { it.parked }?.map { it.mutationId }?.toSet().orEmpty() },
        )
    }

    /** The record of a "Move everything" that hasn't ended, of [of]'s account. [run]: what the run chose for the new vault. */
    private fun Env.unfinishedRun(of: Pair<String, String>, run: String) = state.set(runKey(of), """{"plannedId":"$run"}""")

    private fun runKey(of: Pair<String, String>): String = "${EngineSharedVaults.MOVE_PREFIX}${of.first}|${of.second}|AAAAAAAAAAAAAAAAAAAAAA"

    /** Under the same old vault: what differs is the run. */
    private fun anUnfinishedRunIn(q: Question): Waiting = Waiting(
        first = { q.e.unfinishedRun(q.of, "BBBBBBBBBBBBBBBBBBBBBB") },
        second = { q.e.unfinishedRun(q.of, "CCCCCCCCCCCCCCCCCCCCCC") },
        now = { setOfNotNull(q.e.state.get(runKey(q.of))) },
    )

    @Test fun aMoveOfEverythingThatHasNotEnded() = anotherChangeTookItsPlace(overAnOpenVault, ::anUnfinishedRunIn)

    // ---- the same id, and something else under it ----

    /** A change that waits is written anew under its own id with other sealed bytes, as where andvari seals one again. */
    @Test fun aChangeWhoseIdStaysTheSame() = anotherChangeTookItsPlace(overAnOpenVault) { q ->
        Waiting(
            first = { q.e.savedOffline("First") },
            second = {
                val waits = q.atRest().pending().single()
                q.atRest().enqueue(waits.copy(item = assertNotNull(waits.item, "rig: it is a change of the login").copy(blob = "BBBB")))
            },
            now = { q.e.files.caches[q.copy]?.pending()?.map { "${it.mutationId} ${it.item?.blob}" }?.toSet().orEmpty() },
        )
    }

    /** The record of a conflict copy that waits is written anew under the copy's own id. */
    @Test fun aConflictCopyWhoseIdStaysTheSame() = anotherChangeTookItsPlace(overAnOpenVault) { q ->
        fun recorded(sealed: String) = ItemStore(q.atRest()).setConflictJobRecord("copy-1", q.of.second, sealed)
        Waiting(
            first = { recorded("AAAA") },
            second = { recorded("BBBB") },
            now = { q.e.files.caches[q.copy]?.let { c -> ItemStore(c).conflictJobRecords().map { "${it.copyId} ${it.text}" } }?.toSet().orEmpty() },
        )
    }

    @Test fun aChangeInAVaultThatWasTakenAwayWhoseIdStaysTheSame() = anotherChangeTookItsPlace(overAnOpenVault) { q ->
        Waiting(
            first = { q.keptVaultWith("change-1") },
            second = { q.keptVaultWith("change-1", "BBBB") },
            now = { q.e.files.caches[q.copy]?.heldVaults()?.flatMap { it.parked }?.map { "${it.mutationId} ${it.item?.blob}" }?.toSet().orEmpty() },
        )
    }

    @Test fun aSaveFromAnOfferWhoseIdStaysTheSame() = anotherChangeTookItsPlace(overAnOpenVault) { q ->
        val e = q.e
        Waiting(
            first = { e.offerSent("change-1") },
            second = {
                assertEquals(true, (e.part("offerSends") as ContentOfferSends).settled("change-1"), "rig: its answer came")
                e.offerSent("change-1", from = 2L)
            },
            now = { e.app.vault?.let { (e.part("offerSends") as ContentOfferSends).records() }?.map { "${it.changeId} ${it.baseRev}" }?.toSet().orEmpty() },
        )
    }

    // ---- a signed change to a shared vault ----

    private fun signedKey(userId: String): String = StoredVaultLogs.recordKey(userId, "DDDDDDDDDDDDDDDDDDDDDD", "pending")

    /** At the same shared vault: one signed change reached the server, and the next one waits under the same name. */
    private fun aSignedChangeIn(q: Question): Waiting = Waiting(
        first = { q.e.state.set(signedKey(q.of.second), "a signed change") },
        second = { q.e.state.set(signedKey(q.of.second), "another signed change") },
        now = { setOfNotNull(q.e.state.get(signedKey(q.of.second))) },
    )

    /** The two questions over an open vault that count it: a sign-out and a deletion that the server took keep it. */
    @Test fun aSignedChangeToASharedVault() = anotherChangeTookItsPlace(
        overAnOpenVault.filterKeys { it == "forgetting the server" || it == "forgetting the account after a deletion with no answer" }, ::aSignedChangeIn,
    )

    // ---- the questions over an account that isn't open ----

    /** A question over the account [of], which no login that autofill caught waits for. */
    private fun over(p: TheVeryEntriesRig.Process, of: Pair<String, String>, ask: suspend () -> Any, yes: suspend (Any) -> Any?, refused: Any, done: Any): Question =
        Question(p, p.e.queue, of, "", { error("rig: no login is filed here") }, ask, { 0 }, yes, refused, done)

    @Test fun aSignedChangeOfAnEarlierAccount() = runBlocking<Unit> {
        val p = process()
        val e = p.e
        val earlier = e.confirmingTheEarlierAccount { _, userId -> e.state.set(signedKey(userId), "a signed change") }
        val q = over(
            p, earlier, { assertNotNull(e.app.snapshot.earlierAccount, "rig: the confirmation is on show") },
            { e.app.entry.forgetEarlierAccount(it as EarlierAccountKnown) }, ForgetEarlierResult.NOT_CONFIRMED, ForgetEarlierResult.FORGOTTEN,
        )
        assertEquals(REFUSED, theOlderYes("forgetting an earlier account", q, aSignedChangeIn(q)), "the yes was given for another change")
    }

    @Test fun removingAnAccountHeldAsItsServersOperator() = runBlocking<Unit> {
        val p = process()
        val e = p.e
        e.copyAtRest()
        val of = e.account()
        e.unfinishedRun(of, "BBBBBBBBBBBBBBBBBBBBBB")
        e.hold()
        val q = over(p, of, { e.heldCard() }, { e.app.entry.removeHeldOperatorAccount(it as HeldOperatorAccount) }, PlainResult.STALE, PlainResult.DONE)
        assertEquals(REFUSED, theOlderYes("removing the held account", q, anUnfinishedRunIn(q)), "the yes was given for another change")
    }

    /** What was kept of a vault taken away from an earlier account, with a change made in it, lies in a store that can't be read now. */
    @Test fun aStoreThatCantBeReadLeavesTheNumberUnknown() = runBlocking<Unit> {
        val e = process().e
        e.confirmingTheEarlierAccount { origin, userId ->
            EngineHeldStore.using(e.app, origin, userId, make = true) { it.putHeld(keptWith("change-1")) }
            e.files.unreadable += e.files.caches.keys.single()
        }
        assertNull(assertNotNull(e.app.snapshot.earlierAccount).unsentChanges, "the question says how many changes go, and it can't tell")
    }

    // ---- a stopped copy ----

    /** "Keep me signed in" is turned off over a copy that a jump of the server's counter stopped. */
    @Test fun turningOffKeepMeSignedInOverAStoppedCopy() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.copyAtRest()
        e.app.lock()
        e.writeMark()
        e.unlock()
        val desktop = assertIs<EngineDesktopAppApi>(e.app)
        val of = e.account()
        e.unfinishedRun(of, "BBBBBBBBBBBBBBBBBBBBBB")
        val asked = assertNotNull(desktop.keepOffCheck(), "rig: the switch asks")
        assertEquals(1, asked.unsentChanges, "rig: the question counts the change that waits")
        assertSame(asked, desktop.keepOffCheck(), "rig: while nothing that it counts changes, the question on show stands")
        e.unfinishedRun(of, "CCCCCCCCCCCCCCCCCCCCCC")
        assertEquals(PlainResult.STALE, desktop.keepOffConfirmed(asked), "the yes was given for another change")
        assertNotNull(e.state.get(runKey(of)), "the change that waits now stays")
        val again = assertNotNull(desktop.keepOffCheck())
        assertNotSame(asked, again, "the question is put again as a new one")
        assertEquals(1, again.unsentChanges, "it counts the change that waits now")
        assertEquals(PlainResult.DONE, desktop.keepOffConfirmed(again), "a yes to that question is taken")
        assertNull(e.state.get(runKey(of)), "and takes the change that it counted")
    }

    // ---- guard ----

    /** One change of nearly every kind waits, and none changes: the question stands however often it is drawn, and its yes is taken. */
    @Test fun aYesToAQuestionWhoseChangesAreTheSameIsTaken() = runBlocking<Unit> {
        for ((end, question) in overAnOpenVault) {
            val q = question()
            val e = q.e
            e.savedOffline("Waits")
            e.savedWithAFileThatGetsNoAnswer("Kept")
            e.moveKept("plan-1")
            e.offerSent("change-1")
            q.keptVaultWith("change-2")
            e.unfinishedRun(q.of, "BBBBBBBBBBBBBBBBBBBBBB")
            e.app.publish()
            val asked = q.ask()
            assertEquals(6, unsent(asked), "$end: the question counts each of them once")
            repeat(3) {
                e.app.publish()
                assertSame(asked, q.ask(), "$end: the question on show stands")
            }
            assertEquals(q.done, q.yes(asked), "$end: the yes is taken")
        }
    }

    private companion object {
        const val REFUSED = "refused; what waits now stays, and the next question's yes takes it"
    }
}
