package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.FillSnapshotStore
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int

/** What [ContentState.notice] is about, so an app can tell its notices apart without reading the sentence. */
enum class ContentNoticeKind {
    /** Something the person asked for went well ("Synced.", moved, copied, restored, deleted for good). */
    DONE,

    /** The change waits on this device and is sent when the server can be reached. */
    QUEUED,

    /** A refusal or failure of an intent whose screen had already gone. */
    REFUSED,

    /** A save with files that was cut short: finished now, finished in part, or not yet. */
    KEPT_SAVE,

    /** What this device keeps for later (kept saves, unfinished moves, the automatic saves) could not be read or carried over. */
    RECORDS,

    /**
     * What a lock cut short before it finished, said at the next unlock, and the end of a weak-password offer's save that
     * no screen that stood was told ([LockCutKind.OFFER_SAVED], [LockCutKind.OFFER_NOT_SAVED]), said at the next
     * opening or where the person is: [ContentState.lockCut] lists each.
     */
    LOCK,

    /**
     * A restore from the trash or a delete for good that the server answered as done and did not perform: the next read
     * of the trash still lists the item. Said once; a warning, not a success.
     */
    NOT_DONE_ON_SERVER,

    /**
     * An item restored or deleted for good on this device is in the trash again, after a later deletion by another
     * device or member: said as what is so, once, accusing nobody.
     */
    IN_TRASH_AGAIN,
}

/** What a lock cut short ([LockCut.kind]). */
enum class LockCutKind {
    /** A save not kept on this device ([io.silencelen.andvari.core.client.items.LockedBeforeKept]). [LockCut.name]: the item. */
    SAVE,

    /** An import the lock stopped: [LockCut.done] items saved of [LockCut.total]. */
    CSV_IMPORT,

    /** A copy of a held vault's items into a vault ([VaultContent.bringHeldItemsInto]): at least [LockCut.done] of [LockCut.total] copied, from [LockCut.name] into [LockCut.target]. */
    VAULT_COPY,

    /** A move of the item [LockCut.name] into [LockCut.target] that may not have finished. */
    MOVE,

    /** A copy of the one item [LockCut.name] into [LockCut.target] that may not have finished. */
    ITEM_COPY,

    /** A delete of the item [LockCut.name] that may not have finished. */
    ITEM_DELETE,

    /** The file [LockCut.name] was being added to an editor's item and was not. */
    FILE,

    /** A restore of [LockCut.name] from the trash that may not have finished. */
    RESTORE,

    /** Putting back an earlier version of [LockCut.name], not done. */
    VERSION,

    /**
     * A copy of a vault's items into the personal vault ([VaultContent.saveVaultItemsToPersonal]): at least [LockCut.done]
     * of [LockCut.total] copied, from [LockCut.name] into [LockCut.target]. Copying again copies every item again, the
     * ones already copied too, so its line never says that a second run makes no duplicates.
     */
    PERSONAL_COPY,

    /**
     * An editor of the existing item [LockCut.name] that held work not saved yet ([VaultContent.editorUnsaved]) when a
     * lock closed it: the work was not kept. Told from the record at rest ([LockCut.named] false) it names no item and
     * stands for [LockCut.total] such editors.
     */
    EDIT,

    /**
     * An editor of a new item, never saved, that held something ([VaultContent.editorUnsaved]) when a lock closed it: the
     * item was not saved. It has no name; [LockCut.total] is how many such editors, named or told from the record at rest.
     */
    ADDING,

    /**
     * The weak-password offer's save of the login [LockCut.name] (its stored name) ended with the server taking the made
     * password (applied, or the conflict answer that keeps it), and no screen that stood was told.
     */
    OFFER_SAVED,

    /**
     * The weak-password offer's save of the login [LockCut.name] (its stored name) ended with nothing stored: stopped
     * before its put went, a put whose request never left this device, or a change the server refused; no screen that
     * stood was told.
     */
    OFFER_NOT_SAVED,

    /** The weak-password offer's save of the login [LockCut.name] (its stored name) whose end the server's word cannot settle. */
    OFFER_UNKNOWN,

    /**
     * Not an end. The offer's save of the login [LockCut.name] (its stored name) was sent and its answer was lost.
     * Said once, by the content, while the vault stays open. Never at rest, never told from the record at rest.
     */
    OFFER_WAITING,
}

/**
 * The road a vault's close is taken on ([io.silencelen.andvari.core.app.engine.EngineVault.close]): what a note of an
 * editor that held work not saved yet ([VaultContent.editorUnsaved]) says ended it. More roads may follow; a record at
 * rest that names one this build does not know is read without it ([UnsavedAtLock.decode]).
 */
enum class CloseRoad {
    /** A lock. Its note is a [LockCut] of [LockCutKind.EDIT] or [LockCutKind.ADDING], said as it always was. */
    LOCK,

    /**
     * The server ended this device's sign-in (signed out elsewhere, this device removed, a refused refresh, a session
     * this device could not confirm). Its note is an [EditorEnd], never a [LockCut]: no line of a lock is said for it.
     */
    SERVER_END,

    /**
     * The server's policy forbids a copy of the vault on devices, and the copy was removed: the vault closed and the
     * account's next content opened at once. Its note is a [PendingEditor], since the app may keep the editor. The same
     * road, with no notice marked, closes the vault for a removal the policy then lifted, before it is composed again.
     * There, where no removal notice stands, an editor the app let go holding typing or added files is an [EditorEnd] of
     * this road, kept at rest by its count as the other roads' are, in the same write that clears the editor's mark.
     */
    WIPE,

    /**
     * The session followed the server to its new address: the vault closed and opened again there. Its note is a
     * [PendingEditor], as [WIPE]'s.
     */
    MOVE,

    /**
     * The server's word that this build must be updated began or ended: the open vault closed and was composed again at
     * once over the account's copy, read-only while that word stands, at rest or in memory alike. Its note is a
     * [PendingEditor], as [WIPE]'s, since the app may keep the editor; the editor's draft on that content is noted again at
     * the next such close, so what was not kept is still said on the content that follows. An editor the app let go
     * holding typing or added files is an [EditorEnd] of this road with no name, said in [WIPE]'s words, and kept at rest
     * by its count as the other roads' are.
     */
    UPDATE_REQUIRED,

    /**
     * "Keep me signed in" turned off while the vault was open over its copy at rest: the open vault closed and was
     * composed again at once in memory, whether the platform's consent was withdrawn or a stopped copy's question was
     * answered before the switch went off. A computer asks about that switch over every screen, an open editor's too.
     * Its note is a [PendingEditor], as [WIPE]'s, since the app may keep the editor. An editor the app let go holding
     * typing or added files is an [EditorEnd] of this road with no name, said in [WIPE]'s words, and kept at rest by its
     * count as the other roads' are.
     */
    KEEP_OFF,

    /**
     * Not a close: the vault stays open. The item an open editor showed is no longer available here (deleted or moved
     * elsewhere, or its vault's copy no longer readable), and the app lets that editor go ([VaultContent.editorItemGone]).
     * Its note is an [EditorEnd] with no name, said at once in the same content's notice.
     */
    ITEM_GONE,

    /**
     * Not a close: the vault stays open. A link from another app opened over an open editor, and the app left the editor
     * for the link's page ([VaultContent.editorLinkOpened]). Its note is an [EditorEnd], named as a lock's is, said at once
     * in the same content's notice.
     */
    LINK,
}

/**
 * An editor open at a close on [road] ([CloseRoad.WIPE], [CloseRoad.MOVE], [CloseRoad.UPDATE_REQUIRED], [CloseRoad.KEEP_OFF]) after which the
 * account's next content opens at once: the app may keep that editor on screen with what was typed in it, while the files
 * added in it went with the closed content. Noted with the editor's item ([itemId]; null for a new item), whether it held
 * typing not saved ([typed]), how many files had been added to it and not set aside for a kept save ([filesAdded]; files
 * an earlier such close did not keep count too while the Save they hold has not said so), and which stored files had
 * been removed in it ([removed]). In this process's memory only, never in the record at rest, since it holds ids. The
 * next content takes it when the app opens the draft of the same item again ([UnsavedAtLock.takePending]). It also
 * carries the records of the kept forms' opens of that item ([kept]), which the next content takes at its build.
 */
internal class PendingEditor(
    val road: CloseRoad,
    val itemId: String?,
    val typed: Boolean,
    val filesAdded: Int,
    val removed: List<String>,
    kept: ContentController.KeptOpensCarried? = null,
    /**
     * The item's name as the closed content held it, cut to nothing else (never a name typed into the editor; "" for an
     * item with none; null for a new item): a move's line names it when the app lets the editor go. Memory only.
     */
    val name: String? = null,
) {
    private val keptLock = SynchronizedObject()

    /** The records of the kept forms' opens of [itemId] the closed content held, with the key of their digests. */
    private var kept: ContentController.KeptOpensCarried? = kept

    /** The carried records, handed over once: to the content that takes the offer, at its build. Null after, or none. */
    internal fun takeKept(): ContentController.KeptOpensCarried? = synchronized(keptLock) { kept.also { kept = null } }

    /** The carried records no content took are wiped: the note is dropped, replaced or cleared. */
    internal fun wipeKept() = synchronized(keptLock) {
        kept?.wipe()
        kept = null
    }

    /** Whether this note still carries records of kept opens no content took. */
    internal val carriesKept: Boolean get() = synchronized(keptLock) { kept != null }

    /**
     * Offered already to the content that opened after the close ([UnsavedAtLock.offerPending]): no later content may
     * take it. It stays in its holder, untaken, for the road that knows the editor went.
     */
    internal var offered = false
}

/**
 * An editor that held work not saved yet ([VaultContent.editorUnsaved]) when a close other than a lock ([road]) ended
 * it: the work was not kept. Said by the next content of the account ([ContentState.editorEnds], with the notice of kind
 * [ContentNoticeKind.LOCK] and its token) unless the screen that followed the end said it first. Only the road, a count
 * and the item's name are noted; never a value, a password or a file, and never the name at rest.
 */
class EditorEnd internal constructor(
    val road: CloseRoad,
    /**
     * The item's name as this device's content held it at the close, cut to a line (never a name typed into the editor;
     * "" for an item with none). Null for a new item's editor, never saved, and for one told from the record at rest.
     */
    val name: String?,
    /** How many editors this stands for: 1 when noted in this process; from the record at rest, the count kept there. */
    val count: Int = 1,
    /**
     * True for one told from the record at rest alone: an earlier run of the app noted it and kept its road and count,
     * never its name, nor whether the editor was of an item or a new one; [name] is null.
     */
    val atRest: Boolean = false,
) {
    /** The sentence for this one ([ContentState.notice] joins them, after the lock's lines): "" on a road with none. */
    val line: String get() = ContentCopy.editorEnd(this)
}

/**
 * One thing a lock cut short, as the next unlock's content says it ([ContentState.lockCut], with
 * [ContentNoticeKind.LOCK]). Names are labels (an item's name cut to a line, a file's safe name, a vault's name as this
 * device knows it), never a secret.
 */
class LockCut internal constructor(
    val kind: LockCutKind,
    val name: String,
    /** The vault written into, for COPY, MOVE and COPY_ITEM; "" otherwise. */
    val target: String,
    /** COPY and IMPORT: how many were done (at least), of [total]; 0 otherwise. EDIT and ADDING: [total] editors. */
    val done: Int,
    val total: Int,
    /**
     * False for one told from the record at rest alone ([UnsavedAtLock]): an earlier run of the app noted it and kept
     * its kind and counts, never its name, so [name] and [target] are "" and the line says it without one. A SAVE of
     * this kind stands for [total] saves.
     */
    internal val named: Boolean = true,
) {
    /** The sentence for this one ([ContentState.notice] joins them). */
    val line: String get() = ContentCopy.lockCut(this)
}

/** What is known of how a backup ended. [atRest] is the number the note's record keeps for it. */
internal enum class BackupEnd(val atRest: Int) {
    /** It wasn't saved. */
    NOT_SAVED(1),

    /** The file was made and handed over, and no answer came whether it was saved. */
    UNKNOWN(2),
}

/**
 * One backup, from its start ([UnsavedAtLock.backupBegins]) until its end is known or told, so that an answer counts for its
 * own backup and no other. [notes] is the note that holds it: another one once a followed move joined two.
 */
internal class BackupRun(notes: UnsavedAtLock) {
    @kotlin.concurrent.Volatile
    var notes: UnsavedAtLock = notes
    var end = BackupEnd.NOT_SAVED

    /**
     * It is known that it wasn't saved: the app's answer said so, or making it failed. Before that, "not saved" is only what
     * will be true if the app ends now.
     */
    var failed = false
}

/**
 * What an account's note tells until the person closes it ([UnsavedAtLock.untold]): how the last backup ended, where nobody
 * was told, and how many changes and deletions only an earlier run of the app held. Kinds and numbers, and no name. The open
 * vault says it in these lines; a question that ends the account says it by kind ([UnsavedAtLock.UntoldKind]).
 */
internal class Untold(val backup: BackupEnd? = null, val changes: Int = 0, val deletions: Int = 0) {
    /** The line of the last backup. */
    val backupLine: CopyLine? get() = when (backup) {
        null -> null
        BackupEnd.NOT_SAVED -> CopyLine.of(CopyKey.BACKUP_CUT_SHORT)
        BackupEnd.UNKNOWN -> CopyLine.of(CopyKey.BACKUP_CUT_SHORT_UNKNOWN)
    }

    /** The lines of the two numbers, changes first. */
    val inMemoryLines: List<CopyLine> get() = listOfNotNull(
        counted(changes, CopyKey.WAITED_IN_MEMORY_ONE, CopyKey.WAITED_IN_MEMORY),
        counted(deletions, CopyKey.DELETIONS_WAITED_IN_MEMORY_ONE, CopyKey.DELETIONS_WAITED_IN_MEMORY),
    )

    private fun counted(n: Int, one: CopyKey, many: CopyKey): CopyLine? = if (n == 0) null else CopyLine.of(if (n == 1) one else many, n.toString())

    /** What a line's Close names, so that it closes that line and not one with other words that took its place meanwhile. */
    val backupId: String get() = "noted-backup-${backup?.atRest ?: 0}"
    val inMemoryId: String get() = "noted-in-memory-$changes-$deletions"
}

/**
 * Changes the person made that a lock overtook before this device kept them
 * ([io.silencelen.andvari.core.client.items.LockedBeforeKept]): a plain save (no files) not yet sealed, and the batches
 * of an import a lock stopped; and work a lock cut short before it finished (a copy into a vault with its counts, a move,
 * a delete, a file being added, a restore, an editor's work not saved yet). Keeping them would need a seal the lock has taken away, and the screen that
 * would have been told has gone, so the next unlock's content says it instead ([ContentState.notice], of kind
 * [ContentNoticeKind.LOCK], each in [ContentState.lockCut]).
 *
 * Held in this process's memory with its names: an item's name (never a secret of it), a file's or a vault's name, and
 * counts. One per account at one server ([ContentStores]), so another account never sees it; said until the app
 * reports its notice shown, and dropped with the account's other kept records when the person forgets the server or
 * the account, or the account is deleted ([ContentStores.drop]); a sign-out or a policy's removal of the copy keeps it.
 *
 * Beside it, [rest] keeps kinds and numbers only, so that an app the system ends while it is locked still tells it at
 * the next opening: how many saves were not kept, an import's kept and lost, for each piece of other work cut short
 * its kind, done and total, and the mark of unshown lines ([markUnshown]): how many lines of loss and copy notices an
 * opening whose record of them is not at rest, or could not be read, still had to show. No name of an item, a file or
 * a vault, no item's id,
 * and no text of a line; and the mark of an open editor holding work not saved ([editorOpen]), 1 or 0. It is written
 * before the
 * call that notes something returns, and holds everything this holder still has to tell and everything [taken] gave
 * out that is neither reported shown ([shown]) nor given back ([giveBack]). A holder made in a new process starts
 * from it: what it holds is told from the counts alone, and since this process never held their names, nothing is
 * counted twice. A record that cannot be read counts as holding nothing; nothing throws.
 *
 * Two more things are kept here and in [rest]. No report ever clears them: they are told until the person closes them
 * ([untold]), and the person's own sign-out takes them, because its question says them ([dropUntold]). A backup is noted
 * from its start ([backupBegins]), so that a lock, a page that goes and an app that ends in the middle of it are all told.
 * Once a later one is saved, it is told no longer. The numbers of the changes and deletions that only this process's memory
 * holds ([onlyInMemory]) are told by the next process, if this one ends first.
 */
class UnsavedAtLock internal constructor(
    /** The record at rest of this holder ([ContentStores.UNSAVED]); null: none, this holder alone. */
    private var rest: FillSnapshotStore? = null,
) {
    private val lock = SynchronizedObject()
    /** The items whose save was not kept, by item ([save]'s key), each with its label: items are counted, not names. */
    private val names = LinkedHashMap<String, String>()
    private var unkeyed = 0
    private var importKept = 0
    private var importLost = 0
    private val cuts = ArrayList<LockCut>()

    /** Saves an earlier run of the app noted, read from [rest]: a number, with no name and no item. */
    private var restSaves = 0

    /** What [taken] gave out that is neither reported shown ([shown]) nor given back ([giveBack]): kept in [rest] until then. */
    private val out = ArrayList<Taken>()

    /**
     * The mark of unshown lines, kept in [rest]: a count, and nothing else (no name, no id, no text). It counts the lines
     * of loss and the copy notices an opening still had to show when its own record of them ([ContentKeeping.unshown])
     * was not at rest, or lay at rest and could not be read, so that the next opening, in this process or a later one,
     * says one plain line that earlier
     * messages could not be shown. It goes when that opening keeps them at rest or they are shown ([markUnshown] 0), when
     * the next opening takes it ([takeUnshownMark]), and with [dropNotices] and [clear]. Declared before [load] runs.
     */
    private var unshown = 0

    /**
     * Notices said once of conflict copies that an opening held, not put away and not shown, when it closed: the next
     * opening of the account says them again ([takeNotices]). In this process's memory only, never in [rest]: a process
     * that ends drops them. They go with [clear] and [dropNotices].
     */
    private val notices = ArrayList<io.silencelen.andvari.core.client.items.ItemNotice>()

    /**
     * The mark of an open editor that holds work not saved yet, set by this process ([editorOpen]): 1 or 0, and nothing
     * else (no name, no id, no text). Kept in [rest] as the key `"editorOpen":1`, so that when the process ends with no
     * lock first (the app's own close, or the system ending it), the next process's opening still says, once and with no
     * name, that the work was not kept. It goes with [editorOpen] false, with a lock's note of that editor ([editor]),
     * and with [dropEditors], [dropNotices] and [clear]. Declared before [load] runs.
     */
    private var editorMark = 0

    /**
     * The same mark as an earlier process left it in [rest], read by [load] and kept apart from [editorMark]: an opening
     * says only a mark an earlier process left, never one this process set. Given out once ([takeEditorFromRest]); every
     * write of [rest] keeps it until then. Declared before [load] runs.
     */
    private var restEditor = 0

    /**
     * Editors a close other than a lock ended with work not saved yet ([editorEnd]), each with its road and name; ones read
     * from [rest] stand one per road with their count and no name. Kept in [rest] as the key `ends`, roads and counts only.
     * They go when told ([taken], then [shown]), when the screen that followed the end said them ([endsShown]), and with
     * [dropEditors] and [clear]. Declared before [load] runs.
     */
    private val ends = ArrayList<EditorEnd>()

    /**
     * The editor a wipe or a move closed ([editorPending]), until the next content takes it as the app opens that
     * editor's draft again ([takePending]). Memory only: never in [rest]. It goes with [dropEditors] and [clear]. One no
     * content takes (the app let the editor go) stays here for [pendingEditor] to read.
     */
    private var pending: PendingEditor? = null

    /**
     * The backup this process is making, or has made and handed over, until its end is known. It lies in [rest] from the
     * start. While it stands here, the vault's list says nothing of it ([untold]); a question whose yes ends the account does
     * ([untilClosed]). Declared before [load] runs, as the three below it.
     */
    private var running: BackupRun? = null

    /** The last backup that went with nobody told how it ended, or the one an earlier run of the app left in [rest]: [untold]. */
    private var left: BackupRun? = null

    /** The changes, then the deletions, that only this process's memory holds ([onlyInMemory]). Not told by this process. */
    private var inMemory: Pair<Int, Int> = NONE

    /** The same two numbers as an earlier run of the app left them in [rest]: [untold]. */
    private var wasInMemory: Pair<Int, Int> = NONE

    /** Called, outside this holder's lock, once a late answer for a backup changed what [untold] says: the open content draws it. */
    internal var untoldChanged: (() -> Unit)? = null

    init {
        synchronized(lock) { load() }
    }

    /**
     * A save of the item named [name] was not kept. [item] tells items apart (its id, or a new item's minted id): two
     * items with the same name, or two with no name, are two changes; a second save of the same item is one. Null: an
     * item this content cannot name by id, counted on its own.
     */
    internal fun save(name: String, item: String? = null) = synchronized(lock) {
        names[item ?: "unkeyed|${unkeyed++}"] = ItemText.label(name)
        persist()
    }

    /** An import kept [kept] of its items and not [lost] more. */
    internal fun import(kept: Int, lost: Int) = synchronized(lock) {
        importKept += kept
        importLost += lost
        persist()
    }

    /** Work of [kind] a lock cut short ([LockCut]). The offer's waiting line ([LockCutKind.OFFER_WAITING]) is ignored. */
    internal fun cut(kind: LockCutKind, name: String, target: String = "", done: Int = 0, total: Int = 0) = synchronized(lock) {
        // The waiting line lives in the content's memory alone: noted here it would reach rest and be said at an unlock.
        // It is ignored, never thrown at (this holder never throws).
        if (kind == LockCutKind.OFFER_WAITING) return@synchronized
        val label = if (kind == LockCutKind.FILE) name else ItemText.label(name)
        cuts += LockCut(kind, label, target, done, total)
        persist()
    }

    /**
     * What to tell the person, once, and each thing in it: null when nothing was lost or cut short. It stays in [rest]
     * until it is reported shown ([shown]) or given back ([giveBack]).
     */
    internal fun taken(): Taken? = synchronized(lock) {
        if (names.isEmpty() && restSaves == 0 && importLost == 0 && cuts.isEmpty() && ends.isEmpty()) return@synchronized null
        val all = ArrayList<LockCut>()
        names.values.forEach { all += LockCut(LockCutKind.SAVE, it, "", 0, 0) }
        if (restSaves > 0) all += LockCut(LockCutKind.SAVE, "", "", 0, restSaves, named = false)
        if (importLost > 0) all += LockCut(LockCutKind.CSV_IMPORT, "", "", importKept, importKept + importLost)
        val told = counted(cuts)
        all += told
        val saves = listOf(
            ContentCopy.unsavedAtLock(names.values.toList(), 0, 0),
            if (restSaves > 0) ContentCopy.unsavedAtRest(restSaves) else "",
            ContentCopy.unsavedAtLock(emptyList(), importKept, importLost),
        )
        // The ends of editors are said after the lock's lines, one line each: neither list keeps when it was noted
        // beside the other, so the lock's come first.
        val toldEnds = countedEnds(ends)
        val said = saves.filter { it.isNotEmpty() } + told.map { it.line } + toldEnds.map { it.line }.filter { it.isNotEmpty() }
        val t = Taken(said.joinToString(" "), all, LinkedHashMap(names), importKept, importLost, cuts.toList(), restSaves, ends.toList(), toldEnds)
        names.clear()
        importKept = 0
        importLost = 0
        cuts.clear()
        restSaves = 0
        ends.clear()
        out += t
        t
    }

    /**
     * An editor that a close on [road] (never [CloseRoad.LOCK], whose note is [editor]) ended with work not saved yet:
     * an existing item's with its [name] as the content holds it, a new item's with none (null). The entry itself is
     * handed back, so that a Save pressed as the end came can take it back ([forgetEnd]). As [editor]: this process's mark
     * of an open editor goes in the same write, so the record at rest never tells that editor twice.
     */
    internal fun editorEnd(road: CloseRoad, name: String?): EditorEnd = synchronized(lock) {
        EditorEnd(road, name?.let { ItemText.label(it) }).also {
            ends += it
            editorMark = 0
            persist()
        }
    }

    /** The entry [end] ([editorEnd]) goes, here and at rest, unless it was taken to be said already. */
    internal fun forgetEnd(end: EditorEnd) = synchronized(lock) {
        if (ends.removeAll { it === end }) persist()
    }

    /**
     * The screen that followed the end said the ends of [road] this holder holds: they go, here and at rest, and no
     * content says them again. What a content took and holds unreported stays with it. True when any went.
     */
    internal fun endsShown(road: CloseRoad): Boolean = synchronized(lock) {
        ends.removeAll { it.road == road }.also { if (it) persist() }
    }

    /** True when this holder holds an end of [road] not yet taken to be said. */
    internal fun holdsEnd(road: CloseRoad): Boolean = synchronized(lock) { ends.any { it.road == road } }

    /**
     * The editor a wipe or a move closed, noted in memory only ([PendingEditor]), in place of any earlier note: the records
     * of kept opens that one still carries are wiped.
     */
    internal fun editorPending(note: PendingEditor) = synchronized(lock) {
        pending?.takeIf { it !== note }?.wipeKept()
        pending = note
    }

    /**
     * The note of the editor a wipe or a move closed, offered once: to the content that opens first after that close,
     * whose first attachment draft alone may take it ([takePending]). Null where none is held or it was offered already.
     */
    internal fun offerPending(): PendingEditor? = synchronized(lock) {
        // A note offered already to an earlier content, which neither took it nor let it go, is stale: the editor it was
        // of is gone from the screen or became another. It goes now, so no later let-go ever says it late; any records of
        // kept opens it still carries are wiped with it.
        if (pending?.offered == true) {
            pending?.wipeKept()
            pending = null
        }
        pending?.also { it.offered = true }
    }

    /**
     * [note], offered to the content that opens the draft of the same item again as its first draft, is taken: true
     * where it is still the note held here.
     */
    internal fun takePending(note: PendingEditor): Boolean = synchronized(lock) {
        (pending === note).also { if (it) pending = null }
    }

    /**
     * The note of an editor a wipe or a move closed that no content took ([takePending]): the app let that editor go
     * rather than open it again. Read only here: saying it is left to the road that knows the editor went.
     */
    internal fun pendingEditor(): PendingEditor? = synchronized(lock) { pending }

    /**
     * The note of the editor a wipe or a move closed that no content took ([takePending]), taken here: the app let that
     * editor go ([io.silencelen.andvari.core.app.AppApi.editorLetGoAfterClose]). Null where none is held. Any records of
     * kept opens no content took are wiped here: the editor that could use them is gone.
     */
    internal fun letGoPending(): PendingEditor? = synchronized(lock) { pending.also { it?.wipeKept(); pending = null } }

    /** The note [from] holds of an editor a wipe or a move closed comes here, at a move that keeps this holder. */
    internal fun joinPending(from: UnsavedAtLock) {
        val note = synchronized(from.lock) { from.pending.also { from.pending = null } } ?: return
        synchronized(lock) {
            pending?.takeIf { it !== note }?.wipeKept()
            pending = note
        }
    }

    /**
     * An editor a lock closed with work not saved yet ([LockCutKind.EDIT] of the item named [name], [LockCutKind.ADDING]
     * with no name), noted as [cut] notes work: the entry itself, so that a Save pressed as the lock came can take it
     * back ([forget]) and be told alone.
     */
    internal fun editor(kind: LockCutKind, name: String): LockCut = synchronized(lock) {
        LockCut(kind, ItemText.label(name), "", 0, 1).also {
            // As at [cut]: the waiting line is never noted, so never at rest; the entry is handed back unkept, no throw.
            if (kind == LockCutKind.OFFER_WAITING) return@also
            cuts += it
            // The lock tells this editor itself: this process's mark of an open editor goes in the same write.
            editorMark = 0
            persist()
        }
    }

    /** The entry [cut] ([editor]) goes, here and at rest, unless it was taken to be said already. */
    internal fun forget(cut: LockCut) = synchronized(lock) {
        if (cuts.removeAll { it === cut }) persist()
    }

    /**
     * The account signed out: the editors a lock closed ([LockCutKind.EDIT], [LockCutKind.ADDING]) and the ends of the
     * offer's saves ([LockCutKind.OFFER_SAVED], [LockCutKind.OFFER_NOT_SAVED], [LockCutKind.OFFER_UNKNOWN]) go, here
     * and at rest, since the person ended that session themselves. Everything else this holder holds stays, as before.
     * What a notice took and no report marked was given back by the vault's close before the sign-out, so it is among them.
     * The marks of an open editor ([editorMark], [restEditor]) go too, and so do the editors any other close ended
     * ([ends]).
     */
    internal fun dropEditors() = synchronized(lock) {
        val editors = cuts.removeAll { it.kind == LockCutKind.EDIT || it.kind == LockCutKind.ADDING || it.kind in OFFER_ENDS }
        val ended = ends.isNotEmpty()
        ends.clear()
        pending?.wipeKept()
        pending = null
        if (dropEditorMarks() || editors || ended) persist()
    }

    /** Both marks of an open editor cleared in memory; true when either was set. The caller writes [rest]. */
    private fun dropEditorMarks(): Boolean {
        val had = editorMark != 0 || restEditor != 0
        editorMark = 0
        restEditor = 0
        return had
    }

    /**
     * [cuts] as they are said: the editors of new items ([LockCutKind.ADDING]) are one entry with their count, and so
     * are the editors told from the record at rest ([LockCutKind.EDIT], named false), each where its first stood. An edit
     * with its item's name stays one entry of its own. What is kept and given back is [cuts] as noted.
     */
    private fun counted(cuts: List<LockCut>): List<LockCut> {
        val out = ArrayList<LockCut>()
        for (c in cuts) {
            val together = c.kind == LockCutKind.ADDING || (c.kind == LockCutKind.EDIT && !c.named)
            val i = if (together) out.indexOfFirst { it.kind == c.kind && (c.kind == LockCutKind.ADDING || it.named == c.named) } else -1
            if (i < 0) out += c else out[i] = LockCut(c.kind, "", "", 0, out[i].total + c.total, out[i].named && c.named)
        }
        return out
    }

    /**
     * [ends] as they are said, as [counted] says the lock's editors: the editors of new items of one road are one entry
     * with their count, and so are the ones told from the record at rest of one road, each where its first stood. An
     * edit with its item's name stays one entry of its own. What is kept and given back is [ends] as noted.
     */
    private fun countedEnds(ends: List<EditorEnd>): List<EditorEnd> {
        val out = ArrayList<EditorEnd>()
        for (e in ends) {
            val i = if (e.name == null) out.indexOfFirst { it.road == e.road && it.name == null && it.atRest == e.atRest } else -1
            if (i < 0) out += e else out[i] = EditorEnd(e.road, null, out[i].count + e.count, e.atRest)
        }
        return out
    }

    /**
     * [t], taken by an opening that closed before the person was shown it, waits again for the next opening, with
     * nothing counted twice: a save of an item noted again since is one change, under its newer label.
     */
    internal fun giveBack(t: Taken) = synchronized(lock) {
        out.removeAll { it === t }
        t.names.forEach { (item, label) -> if (item !in names) names[item] = label }
        importKept += t.importKept
        importLost += t.importLost
        restSaves += t.restSaves
        cuts.addAll(0, t.rawCuts)
        ends.addAll(0, t.ends)
        persist()
    }

    /**
     * The notice that said [t] was reported shown: exactly what [t] held leaves [rest]; anything noted after [t] was
     * built stays, to be told by the next notice.
     */
    internal fun shown(t: Taken) = synchronized(lock) {
        if (out.removeAll { it === t }) persist()
    }

    /** [taken]'s sentence alone. */
    internal fun take(): String? = taken()?.text

    // ---- told until the person closes it ----

    /** What stands to be told until it is closed: how the last backup ended, and an earlier run's two numbers. */
    internal fun untold(): Untold = synchronized(lock) { Untold(left?.end, wasInMemory.first, wasInMemory.second) }

    /**
     * What a question says of it, by kind: the yes that ends the account here deletes it. It also ends a backup that is still
     * being made, and nobody is told anymore how one ends that waits for its answer. One that was handed over, or that failed,
     * is the last backup by now; while one is still being made, that is the one before it.
     */
    internal fun untilClosed(): Set<UntoldKind> = synchronized(lock) { kindsUntilClosed() }

    private fun kindsUntilClosed(): Set<UntoldKind> {
        val now = running
        val made = now != null && (now.failed || now.end == BackupEnd.UNKNOWN)
        val kinds = HashSet<UntoldKind>()
        (if (made) now else left)?.let { kinds += if (it.end == BackupEnd.UNKNOWN) UntoldKind.BACKUP_UNKNOWN else UntoldKind.BACKUP_NOT_SAVED }
        if (now != null && !made) kinds += UntoldKind.BACKUP_BEING_MADE
        if (wasInMemory != NONE) kinds += UntoldKind.HELD_IN_MEMORY
        return kinds
    }

    /**
     * A backup starts. "Not saved" lies in [rest] before anything of it is made. One that still stands here, with no answer
     * of how it ended, is told from now on.
     */
    internal fun backupBegins(): BackupRun = synchronized(lock) {
        running?.let { left = it }
        BackupRun(this).also {
            running = it
            persist()
        }
    }

    /** The file of [run] is made and handed over: until an answer comes, nobody can tell whether it was saved. */
    internal fun backupHandedOver(run: BackupRun) = ended(run, BackupEnd.UNKNOWN, failed = false)

    /** The answer for [run]: it wasn't saved. */
    internal fun backupNotSaved(run: BackupRun) = ended(run, BackupEnd.NOT_SAVED, failed = true)

    private fun ended(run: BackupRun, end: BackupEnd, failed: Boolean) {
        val told = synchronized(lock) {
            run.failed = failed
            val here = run === running || run === left
            val other = here && run.end != end
            if (here) {
                run.end = end
                // Also where that end lies in [rest] already: the write as the backup started can have been refused.
                persist()
            }
            other && run === left
        }
        if (told) changed()
    }

    /** The answer for [run]: it was saved. Nothing is left to tell of it, nor of an earlier one. A later one's note stays. */
    internal fun backupSaved(run: BackupRun) {
        val late = synchronized(lock) {
            val late = run === left
            if (late || run === running) {
                if (!late) running = null
                left = null
                persist()
            }
            late
        }
        if (late) changed()
    }

    /** The person knows how [run] ended, or stopped it: its note goes. An earlier one's stays. */
    internal fun backupKnown(run: BackupRun) = synchronized(lock) {
        if (run === running) {
            running = null
            persist()
        }
    }

    /** [run] went with nobody told how it ended (a lock, a page that went): it is told, in the place of an earlier one. */
    internal fun backupGivenUp(run: BackupRun) = synchronized(lock) {
        if (run === running) {
            running = null
            left = run
            persist()
        }
    }

    /** The vault opens over this note. A backup that still stands here as being made is an earlier opening's, so it is told. */
    internal fun vaultOpens() = synchronized(lock) {
        running?.let { left = it }
        running = null
    }

    /** The person closed the line of the last backup. */
    internal fun backupClosed() = synchronized(lock) {
        if (left != null) {
            left = null
            persist()
        }
    }

    /**
     * How many [changes] and [deletions] only this process's memory holds now; 0 and 0: none. In [rest] before this returns,
     * and written only when a number changes. Never told by this process, which still holds them; if it ends first, the next
     * one tells them ([untold]). Nothing throws.
     */
    internal fun onlyInMemory(changes: Int, deletions: Int) = synchronized(lock) {
        val now = changes.coerceAtLeast(0) to deletions.coerceAtLeast(0)
        if (now != inMemory) {
            inMemory = now
            persist()
        }
    }

    /** The person closed the line of an earlier run's two numbers. This run's own stay. */
    internal fun onlyInMemoryClosed() = synchronized(lock) {
        if (wasInMemory != NONE) {
            wasInMemory = NONE
            persist()
        }
    }

    /** Whether this holder holds a backup with no known end, or either of the two pairs of numbers, told or not. */
    internal fun holdsUntold(): Boolean = synchronized(lock) { running != null || left != null || inMemory != NONE || wasInMemory != NONE }

    /** The account signed out, after its question said what [untilClosed] says: all of it goes, here and at rest. */
    internal fun dropUntold() = synchronized(lock) {
        val had = running != null || left != null || inMemory != NONE || wasInMemory != NONE
        forgetUntold()
        if (had) persist()
    }

    /** Cleared in memory; the caller writes [rest]. */
    private fun forgetUntold() {
        running = null
        left = null
        inMemory = NONE
        wasInMemory = NONE
    }

    /**
     * What [from] holds of a backup and of the two numbers comes here, at a move that keeps this holder. [from]'s backup takes
     * the place of this one's where it is the [later] one, and otherwise only an empty place; the numbers are added, each to
     * its own kind. A followed move closes the content first ([CloseRoad.MOVE], before [ContentStores.carry]). So a backup that
     * [from] still counts as being made was cut short by that close. Without [write], the caller writes [rest] next.
     */
    internal fun joinUntold(from: UnsavedAtLock, later: Boolean, write: Boolean = true) {
        val (backup, now, before) = synchronized(from.lock) { Triple(from.running ?: from.left, from.inMemory, from.wasInMemory).also { from.forgetUntold() } }
        if (backup == null && now == NONE && before == NONE) return
        synchronized(lock) {
            if (backup != null && (later || (running == null && left == null))) {
                backup.notes = this
                left = backup
            }
            inMemory = added(inMemory, now)
            wasInMemory = added(wasInMemory, before)
            if (write) persist()
        }
    }

    private fun changed() {
        runCatching { untoldChanged?.invoke() }
    }

    internal fun clear() = synchronized(lock) {
        names.clear()
        importKept = 0
        importLost = 0
        cuts.clear()
        restSaves = 0
        ends.clear()
        pending?.wipeKept()
        pending = null
        out.clear()
        notices.clear()
        lines.clear()
        linesKind = null
        unshown = 0
        dropEditorMarks()
        forgetUntold()
        persist()
    }

    /** [said] waits for the next opening; a notice held already (by its id) is not held twice. */
    internal fun carryNotices(said: List<io.silencelen.andvari.core.client.items.ItemNotice>) = synchronized(lock) {
        for (n in said) if (notices.none { it.id == n.id }) notices += n
    }

    /** What [carryNotices] holds, given out once, for the opening that says it. */
    internal fun takeNotices(): List<io.silencelen.andvari.core.client.items.ItemNotice> = synchronized(lock) {
        notices.toList().also { notices.clear() }
    }

    /**
     * Lines of loss an opening said and no report or dismiss covered when it closed ([ContentController.giveBackUnseen]),
     * in the order said, with the kind of the last of them: the next opening of the account tells them once
     * ([takeLines]). Like [notices], in this process's memory only, never in [rest]: a process that ends drops them. They
     * go with [clear] and [dropNotices].
     */
    private val lines = ArrayList<String>()
    private var linesKind: ContentNoticeKind? = null

    /** [said] waits for the next opening, under [kind]; a line held already is not held twice. */
    internal fun carryLines(said: List<String>, kind: ContentNoticeKind) = synchronized(lock) {
        if (said.isEmpty()) return@synchronized
        for (l in said) if (l !in lines) lines += l
        linesKind = kind
    }

    /** What [carryLines] holds and its kind, given out once, for the opening that tells it; null when it holds none. */
    internal fun takeLines(): Pair<List<String>, ContentNoticeKind>? = synchronized(lock) {
        val kind = linesKind
        val out = if (lines.isEmpty() || kind == null) null else lines.toList() to kind
        lines.clear()
        linesKind = null
        out
    }

    /**
     * The account signed out, or a policy removed its copy: what [carryNotices] and [carryLines] hold goes, and so do
     * the mark of unshown lines and the marks of an open editor, here and at rest.
     */
    internal fun dropNotices() = synchronized(lock) {
        notices.clear()
        lines.clear()
        linesKind = null
        val editor = dropEditorMarks()
        if (unshown != 0 || editor) {
            unshown = 0
            persist()
        }
    }

    /**
     * The mark of unshown lines is [n] (none below 1: 0 clears it), here and at rest: set by an opening whose record of
     * them is not at rest, or could not be read, to how many it still has to show, and to 0 by one that keeps them at
     * rest.
     */
    internal fun markUnshown(n: Int) = synchronized(lock) {
        val v = if (n > 0) n else 0
        if (v != unshown) {
            unshown = v
            persist()
        }
    }

    /** The mark of unshown lines, given out once to the opening that reads it, and cleared here and at rest; 0: none. */
    internal fun takeUnshownMark(): Int = synchronized(lock) {
        val n = unshown
        if (n != 0) {
            unshown = 0
            persist()
        }
        n
    }

    /** The mark of unshown lines as it stands, only read: nothing is cleared or written; 0: none. */
    internal fun unshownMark(): Int = synchronized(lock) { unshown }

    /**
     * A yes deleted the lines the mark of unshown lines counts: the mark is 0, here and at rest ([markAtRestDropped]).
     * Nothing else this holder holds changes, and its record at rest is never removed.
     */
    internal fun dropUnshownMark() = synchronized(lock) {
        unshown = 0
        markAtRestDropped(rest)
    }

    /**
     * [n] more unshown lines on the mark, here and at rest, in one write: the mark of a record that the account's records
     * moved onto ([ContentStores.carry]) and wrote over. Nothing below 1 changes it.
     */
    internal fun addUnshown(n: Int) = synchronized(lock) {
        if (n > 0) {
            unshown = if (unshown > Int.MAX_VALUE - n) Int.MAX_VALUE else unshown + n
            persist()
        }
    }

    /**
     * An open editor holds work not saved yet ([open] true), or no longer does: this process's mark of it
     * ([editorMark]), here and at rest, written only when it changes. The mark an earlier process left ([restEditor])
     * is not touched.
     */
    internal fun editorOpen(open: Boolean) = synchronized(lock) {
        val v = if (open) 1 else 0
        if (v != editorMark) {
            editorMark = v
            persist()
        }
    }

    /**
     * The mark of an open editor that an earlier process left at rest ([restEditor]), given out once to the opening that
     * says it, and cleared here and at rest; this process's own mark ([editorMark]) stays. False: none.
     */
    internal fun takeEditorFromRest(): Boolean = synchronized(lock) {
        val had = restEditor != 0
        if (had) {
            restEditor = 0
            persist()
        }
        had
    }

    /** This process's mark of an open editor and the one read from rest, as they stand: nothing cleared or written. */
    internal fun editorMarks(): Pair<Int, Int> = synchronized(lock) { editorMark to restEditor }

    /**
     * The marks of an open editor ([editorMarks]) of a holder or record that the account's records moved onto or from
     * ([ContentStores.carry]), joined to this holder's, each with its own kind: this process's with this process's, and
     * one read from rest with the one read from rest. One write, only when either changes.
     */
    internal fun joinEditor(marks: Pair<Int, Int>) = synchronized(lock) {
        val own = if (marks.first > 0) 1 else editorMark
        val fromRest = if (marks.second > 0) 1 else restEditor
        if (own != editorMark || fromRest != restEditor) {
            editorMark = own
            restEditor = fromRest
            persist()
        }
    }

    /** True when this holder has anything to tell or anything told and not yet reported. No mark counts, nor what [holdsUntold] says. */
    internal fun holdsAny(): Boolean = synchronized(lock) {
        names.isNotEmpty() || restSaves > 0 || importKept > 0 || importLost > 0 || cuts.isNotEmpty() || ends.isNotEmpty() || out.isNotEmpty()
    }

    /**
     * What this holder still has to tell, or told and not yet reported shown, by kind only ([UntoldKind]): no name and no
     * number. The mark of unshown lines and both marks of an open editor count here, and so does what stands until the person
     * closes it ([untilClosed]). Read for a question whose yes deletes this holder, whether the account's vault is open here or
     * not.
     */
    internal fun untoldKinds(): Set<UntoldKind> = synchronized(lock) {
        val kinds = HashSet<UntoldKind>()
        for (c in cuts + out.flatMap { it.rawCuts }) kinds += UntoldKind.of(c.kind)
        if (names.isNotEmpty() || restSaves > 0 || importLost > 0 || ends.isNotEmpty() || editorMark > 0 || restEditor > 0 ||
            out.any { it.names.isNotEmpty() || it.restSaves > 0 || it.importLost > 0 || it.ends.isNotEmpty() }
        ) kinds += UntoldKind.NOT_SAVED
        if (unshown > 0) kinds += UntoldKind.MESSAGES
        kinds + kindsUntilClosed()
    }

    /**
     * What this note still has to tell and a sign-out deletes, by kind only ([UntoldKind]): no name and no number. It is
     * what [dropEditors], [dropNotices] and [dropUntold] take:
     * - the editors that a lock closed ([LockCutKind.EDIT], [LockCutKind.ADDING]) and the ends of the offer's saves
     *   ([OFFER_ENDS]), with those that a notice has said and no report covers yet: the vault's close puts these back before
     *   the sign-out
     * - the editors that any other close ended ([ends]), and one that a wipe or a move closed and no content took again
     *   ([pending])
     * - both marks of an open editor
     * - the mark of lines not reported shown, and the lines and notices kept in memory for the next opening
     * - what stands until the person closes it ([untilClosed]), with a backup that is still being made
     *
     * Everything else stays, and the account's next opening here tells it, so it doesn't count. Every question of a sign-out
     * reads this, whether the account's vault is open or not.
     */
    internal fun untoldAtSignOut(): Set<UntoldKind> = synchronized(lock) {
        val kinds = HashSet<UntoldKind>()
        for (c in cuts + out.flatMap { it.rawCuts }) {
            if (c.kind == LockCutKind.EDIT || c.kind == LockCutKind.ADDING || c.kind in OFFER_ENDS) kinds += UntoldKind.of(c.kind)
        }
        if (ends.isNotEmpty() || out.any { it.ends.isNotEmpty() } || pending != null || editorMark > 0 || restEditor > 0) {
            kinds += UntoldKind.NOT_SAVED
        }
        if (unshown > 0 || lines.isNotEmpty() || notices.isNotEmpty()) kinds += UntoldKind.MESSAGES
        kinds + kindsUntilClosed()
    }

    /**
     * The kinds of what a note still has to tell, in the order in which a question says them ([lines]): no name and no
     * number, because anyone may be reading. No entry's name begins with a word that starts an Objective-C method
     * family (new, alloc, copy, mutableCopy, init): the Swift export would rename it.
     */
    internal enum class UntoldKind(val key: io.silencelen.andvari.core.app.CopyKey) {
        /** The last backup wasn't saved. */
        BACKUP_NOT_SAVED(CopyKey.BACKUP_CUT_SHORT_IN_QUESTION),
        /** The last backup was handed over, and nobody knows whether it was saved. */
        BACKUP_UNKNOWN(CopyKey.BACKUP_CUT_SHORT_UNKNOWN_IN_QUESTION),
        /** A backup is being made and hasn't been handed over yet: the yes ends it. */
        BACKUP_BEING_MADE(CopyKey.BACKUP_STILL_BEING_MADE),
        DELETION(io.silencelen.andvari.core.app.CopyKey.UNTOLD_DELETION),
        NOT_SAVED(io.silencelen.andvari.core.app.CopyKey.UNTOLD_NOT_SAVED),
        UNFINISHED(io.silencelen.andvari.core.app.CopyKey.UNTOLD_UNFINISHED),
        /** A password the weak-password offer made for a login: its save ended, or it was sent and its answer was lost. */
        PASSWORD_MADE(io.silencelen.andvari.core.app.CopyKey.UNTOLD_NEW_PASSWORD),
        MESSAGES(io.silencelen.andvari.core.app.CopyKey.UNTOLD_MESSAGES),
        /**
         * The note's own record is there, but it cannot be read, or its bytes do not read as a note
         * ([ContentStores.untoldNamed]): what it holds cannot be told, so it is never said as nothing.
         */
        UNKNOWN(io.silencelen.andvari.core.app.CopyKey.UNTOLD_UNKNOWN),
        /** Changes or deletions that only the app's memory held when an earlier run of it ended. */
        HELD_IN_MEMORY(CopyKey.WAITED_IN_MEMORY_IN_QUESTION),
        ;

        companion object {
            /** What is said of a backup. */
            val OF_A_BACKUP: Set<UntoldKind> = setOf(BACKUP_NOT_SAVED, BACKUP_UNKNOWN, BACKUP_BEING_MADE)

            /**
             * The kind that a piece of work a lock cut short ([kind]) is said by. Every kind is named, with no `else`: a kind
             * added later does not compile here until it is given its line, so it is never said by another kind's line.
             */
            fun of(kind: LockCutKind): UntoldKind = when (kind) {
                LockCutKind.ITEM_DELETE -> DELETION
                LockCutKind.MOVE, LockCutKind.ITEM_COPY, LockCutKind.VAULT_COPY, LockCutKind.PERSONAL_COPY, LockCutKind.RESTORE -> UNFINISHED
                // A save the offer sent whose answer was lost may have been stored, so it is never said as a change that wasn't
                // saved: like the offer's ends, it goes by the line that says to check which password the login has now.
                LockCutKind.OFFER_SAVED, LockCutKind.OFFER_NOT_SAVED, LockCutKind.OFFER_UNKNOWN, LockCutKind.OFFER_WAITING -> PASSWORD_MADE
                LockCutKind.SAVE, LockCutKind.CSV_IMPORT, LockCutKind.FILE, LockCutKind.VERSION, LockCutKind.EDIT, LockCutKind.ADDING -> NOT_SAVED
            }

            /**
             * One line per kind in [kinds], in this order and each once, then the closing line; empty where [kinds] is. The line
             * of a backup that is still being made says by itself what to do, so where it stands alone, none closes it.
             */
            fun lines(kinds: Set<UntoldKind>): List<io.silencelen.andvari.core.app.CopyLine> {
                val said = UntoldKind.entries.filter { it in kinds }.map { io.silencelen.andvari.core.app.CopyLine.of(it.key) }
                return if (kinds.all { it == BACKUP_BEING_MADE }) said else said + io.silencelen.andvari.core.app.CopyLine.of(io.silencelen.andvari.core.app.CopyKey.UNTOLD_GOES)
            }
        }
    }

    /**
     * The account's records moved to another name ([ContentStores.carry]): the record at rest is written at [to] and
     * then removed from where it was.
     */
    internal fun refile(to: FillSnapshotStore) = synchronized(lock) {
        val from = rest
        rest = to
        persist()
        if (from != null && from !== to) runCatching { from.delete() }
    }

    /** [rest] read into this holder; a record that is not there, or cannot be read, holds nothing. */
    private fun load() {
        val held = runCatching { rest?.read()?.let { decode(it) } }.getOrNull() ?: return
        restSaves = held.saves
        importKept = held.importKept
        importLost = held.importLost
        // A waiting line never lies at rest; one found there (a stray or damaged record) is skipped, so an unlock never says it.
        held.cuts.forEach { (kind, done, total) -> if (kind != LockCutKind.OFFER_WAITING) cuts += LockCut(kind, "", "", done, total, named = false) }
        unshown = held.unshown
        restEditor = if (held.editorOpen > 0) 1 else 0
        held.ends.forEach { (road, n) -> if (n > 0) ends += EditorEnd(road, null, n, atRest = true) }
        BackupEnd.entries.firstOrNull { it.atRest == held.backup }?.let { end -> left = BackupRun(this).also { it.end = end } }
        wasInMemory = held.onlyInMemory
    }

    /**
     * [rest] made to say what this holder holds, in kinds and numbers: every item noted once (one noted again since its
     * notice was taken is one change, as [giveBack] counts it), the saves of an earlier run, the import's counts and
     * each cut, the mark of unshown lines, the mark of an open editor (this process's, or else the one read from rest
     * and not yet taken: every write keeps it), the last backup with no known end, and the changes and deletions that only
     * memory held (this run's and an earlier one's together). Nothing to say removes it. A write that fails is not thrown:
     * the holder in memory still tells it.
     */
    private fun persist() {
        val store = rest ?: return
        val items = LinkedHashSet<String>()
        out.forEach { items += it.names.keys }
        items += names.keys
        val saves = items.size + restSaves + out.sumOf { it.restSaves }
        val kept = importKept + out.sumOf { it.importKept }
        val lost = importLost + out.sumOf { it.importLost }
        val all = out.flatMap { it.rawCuts } + cuts
        val editor = if (editorMark > 0 || restEditor > 0) 1 else 0
        val ended = (out.flatMap { it.ends } + ends).groupBy { it.road }.map { (road, e) -> road to e.sumOf { it.count } }.filter { it.second > 0 }
        val backup = (running ?: left)?.end?.atRest ?: 0
        val memory = added(inMemory, wasInMemory)
        if (saves == 0 && kept == 0 && lost == 0 && all.isEmpty() && unshown == 0 && editor == 0 && ended.isEmpty() && backup == 0 && memory == NONE) {
            runCatching { store.delete() }
            return
        }
        runCatching { store.write(encode(AtRest(saves, kept, lost, all.map { Triple(it.kind, it.done, it.total) }, unshown, editor, ended, backup, memory))) }
    }

    /** [text] and [cuts] are what is said; the rest is what [giveBack] puts back as it was. */
    internal class Taken(
        val text: String,
        val cuts: List<LockCut>,
        val names: Map<String, String>,
        val importKept: Int,
        val importLost: Int,
        val rawCuts: List<LockCut>,
        /** Saves of an earlier run, told by their number alone. */
        val restSaves: Int = 0,
        /** The editors a close other than a lock ended ([editorEnd]), as noted: given back as they are. */
        val ends: List<EditorEnd> = emptyList(),
        /** [ends] as they are said ([countedEnds]), each with its line in [text]. */
        val endsSaid: List<EditorEnd> = ends,
    )

    /**
     * The record at rest: kinds and numbers only. [unshown]: the mark of unshown lines, a count with nothing else.
     * [editorOpen]: the mark of an open editor holding work not saved, 1 or 0, with nothing else. [ends]: for each road
     * other than a lock, how many editors it ended with work not saved yet, with nothing else. [backup]: how the last backup
     * ended ([BackupEnd.atRest]), 0 for none. [onlyInMemory]: how many changes, then deletions, only the app's memory held.
     */
    internal class AtRest(
        val saves: Int,
        val importKept: Int,
        val importLost: Int,
        val cuts: List<Triple<LockCutKind, Int, Int>>,
        val unshown: Int = 0,
        val editorOpen: Int = 0,
        val ends: List<Pair<CloseRoad, Int>> = emptyList(),
        val backup: Int = 0,
        val onlyInMemory: Pair<Int, Int> = NONE,
    )

    internal companion object {
        /** No change and no deletion. */
        private val NONE: Pair<Int, Int> = 0 to 0

        /** [a] and [b], number by number, never past the largest one. */
        private fun added(a: Pair<Int, Int>, b: Pair<Int, Int>): Pair<Int, Int> = capped(a.first, b.first) to capped(a.second, b.second)

        private fun capped(a: Int, b: Int): Int = if (a > Int.MAX_VALUE - b) Int.MAX_VALUE else a + b

        /** The ends of the weak-password offer's saves, noted for whoever is shown next. */
        val OFFER_ENDS = setOf(LockCutKind.OFFER_SAVED, LockCutKind.OFFER_NOT_SAVED, LockCutKind.OFFER_UNKNOWN)

        /**
         * `{"saves":n,"importKept":n,"importLost":n,"cuts":[["KIND",done,total],…]}`, with `,"unshown":n` only when the
         * mark of unshown lines is above 0, after it `,"editorOpen":n` only when the mark of an open editor is above 0, and
         * then `,"ends":[["ROAD",n],…]` only when a close other than a lock ended an editor holding work (each road once,
         * its count above 0), then `,"backup":n` only while a backup's end isn't known or told, and last
         * `,"onlyInMemory":[changes,deletions]` only when one of the two is above 0: a record with none of them is written
         * byte for byte as before them. A build that reads no `ends` reads the rest as before and never says these editors
         * as a lock's; one that reads neither of the last two skips them and tells the rest as before.
         */
        fun encode(r: AtRest): ByteArray = JsonObject(
            buildMap<String, JsonElement> {
                put("saves", JsonPrimitive(r.saves))
                put("importKept", JsonPrimitive(r.importKept))
                put("importLost", JsonPrimitive(r.importLost))
                put("cuts", JsonArray(r.cuts.map { (k, d, t) -> JsonArray(listOf(JsonPrimitive(k.name), JsonPrimitive(d), JsonPrimitive(t))) }))
                if (r.unshown > 0) put("unshown", JsonPrimitive(r.unshown))
                if (r.editorOpen > 0) put("editorOpen", JsonPrimitive(r.editorOpen))
                val ends = r.ends.filter { it.second > 0 && it.first != CloseRoad.LOCK }
                if (ends.isNotEmpty()) put("ends", JsonArray(ends.map { (road, n) -> JsonArray(listOf(JsonPrimitive(road.name), JsonPrimitive(n))) }))
                if (r.backup > 0) put("backup", JsonPrimitive(r.backup))
                if (r.onlyInMemory != NONE) put("onlyInMemory", JsonArray(listOf(JsonPrimitive(r.onlyInMemory.first), JsonPrimitive(r.onlyInMemory.second))))
            },
        ).toString().encodeToByteArray()

        /**
         * [bytes] as a record, or null where anything in it is not as [encode] writes it. Each mark is optional: absent is
         * 0; present, it is a number of at least 0, never a string. `ends` is optional too and never makes the record
         * unreadable: an entry that is not a road this build knows with a count of at least 1 is skipped (a later build's
         * road among them), and an `ends` that is not a list is read as none. `backup` and `onlyInMemory` never make it
         * unreadable either ([backupOf], [inMemoryOf]).
         */
        fun decode(bytes: ByteArray): AtRest? = runCatching {
            val o = Json.parseToJsonElement(bytes.decodeToString()) as JsonObject
            fun count(e: JsonElement?): Int = (e as JsonPrimitive).also { require(!it.isString) }.int.also { require(it >= 0) }
            val cuts = (o["cuts"] as JsonArray).map { e ->
                val a = e as JsonArray
                require(a.size == 3)
                val kind = (a[0] as JsonPrimitive).also { require(it.isString) }.content
                Triple(LockCutKind.entries.first { it.name == kind }, count(a[1]), count(a[2]))
            }
            val unshown = if (o.containsKey("unshown")) count(o["unshown"]) else 0
            val editorOpen = if (o.containsKey("editorOpen")) count(o["editorOpen"]) else 0
            AtRest(count(o["saves"]), count(o["importKept"]), count(o["importLost"]), cuts, unshown, editorOpen, endsOf(o["ends"]), backupOf(o["backup"]), inMemoryOf(o["onlyInMemory"]))
        }.getOrNull()

        /**
         * The record at rest [store] written again with its mark of unshown lines at 0 and every other count as it
         * lies. Never removed, even where the mark was all it held; nothing is written where the mark is 0 already or
         * the record is not there or cannot be read. Nothing throws.
         */
        fun markAtRestDropped(store: FillSnapshotStore?) {
            val held = runCatching { store?.read()?.let { decode(it) } }.getOrNull() ?: return
            if (held.unshown == 0) return
            runCatching { store?.write(encode(AtRest(held.saves, held.importKept, held.importLost, held.cuts, 0, held.editorOpen, held.ends, held.backup, held.onlyInMemory))) }
        }

        /** The `backup` of a record ([decode]): 0 where there is none. Anything this build doesn't know is read as "nobody can tell". */
        private fun backupOf(e: JsonElement?): Int = when {
            e == null -> 0
            (e as? JsonPrimitive)?.takeIf { !it.isString }?.content == BackupEnd.NOT_SAVED.atRest.toString() -> BackupEnd.NOT_SAVED.atRest
            else -> BackupEnd.UNKNOWN.atRest
        }

        /** The `onlyInMemory` of a record ([decode]): a number that isn't one of at least 0 is read as 0; nothing throws. */
        private fun inMemoryOf(e: JsonElement?): Pair<Int, Int> {
            val a = e as? JsonArray ?: return NONE
            fun at(i: Int): Int = (a.getOrNull(i) as? JsonPrimitive)?.takeIf { !it.isString }?.let { runCatching { it.int }.getOrNull() }?.coerceAtLeast(0) ?: 0
            return at(0) to at(1)
        }

        /** The `ends` of a record ([decode]): only the entries this build knows, each road once; nothing throws. */
        private fun endsOf(e: JsonElement?): List<Pair<CloseRoad, Int>> {
            val list = e as? JsonArray ?: return emptyList()
            val known = LinkedHashMap<CloseRoad, Int>()
            for (entry in list) {
                val a = entry as? JsonArray ?: continue
                if (a.size != 2) continue
                val name = (a[0] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                val road = CloseRoad.entries.firstOrNull { it.name == name }?.takeIf { it != CloseRoad.LOCK } ?: continue
                val n = (a[1] as? JsonPrimitive)?.takeIf { !it.isString }?.let { runCatching { it.int }.getOrNull() } ?: continue
                if (n < 1) continue
                known[road] = (known[road] ?: 0).let { if (it > Int.MAX_VALUE - n) Int.MAX_VALUE else it + n }
            }
            return known.map { it.key to it.value }
        }
    }
}
