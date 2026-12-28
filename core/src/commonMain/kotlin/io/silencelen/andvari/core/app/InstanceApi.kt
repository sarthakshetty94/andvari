package io.silencelen.andvari.core.app

/**
 * A server this device holds a pin for, as a screen shows it: the pinned card of its namespace (§4.4) and what the
 * last check of its chain found. [AppSnapshot.instance] is the one on show: the session's server, or, signed out, the
 * server of the screen on show. [EntryScreen.ServerChanged] carries the one a flow could not open.
 */
class InstanceSnapshot internal constructor(
    val label: InstanceLabel,
    val card: InstanceCardState,
    val details: InstanceDetails,
    /**
     * Non-null while a move to this server's address was followed but this device's data has not moved with it yet
     * (see [UnfinishedMove]). Check it before [card], which shows [InstanceCardState.NotVerified] meanwhile.
     */
    val unfinishedMove: UnfinishedMove? = null,
    /**
     * The server this session is at answered its latest request "update required" (this build is too old for it):
     * show the notice that asks to update Andvari. Only ever true for the session's own server. It is a notice and no
     * more: the vault and its copy stay as they are, and it clears by itself once a later answer from that server is not
     * "update required".
     */
    val updateRequired: Boolean = false,
)

/**
 * A followed move (§4.4) whose data on this device has not reached the new address yet: moving the platform's data
 * failed, or the app stopped between the two. The server is at [InstanceSnapshot.label]'s origin already, and the
 * move is not undone. Until [InstanceApi.finishMove] succeeds, nothing is sent to the new address, nothing is read from
 * this device's copy, and no vault opens there: the lock screen's unlock answers
 * [VaultUnlockResult.SERVER_BLOCKED]. The app tries once by itself at every start.
 *
 * GAP (§4.4): the design gives no wording for it; offer "Try again" ([InstanceApi.finishMove]) and
 * [InstanceApi.forgetServer].
 */
class UnfinishedMove internal constructor(
    /** The address the server moved from. */
    val fromOrigin: String,
)

/** What "Instance details" shows. */
class InstanceDetails internal constructor(
    /** The operator key's short form, 32 hex: what `andvari setup` prints for comparison (§9.5 step 8). */
    val operatorKeyShort: String,
    /** The pinned card's `seq`. */
    val cardSeq: Long,
    /**
     * The hash of card 0, **only on the device that signed it** (a setup pin); empty anywhere else. The value baked
     * into store builds is taken from the signing device, never from a fetch (§14.1, T-R10).
     */
    val card0Hash: String,
    /**
     * The hash of card 0 as this device pinned it, for every kind of pin (the baked root, a link offer, a kit, the Trust
     * Gate or the setup): what the person can compare with the hash the operator gives, labelled [pinnedCard0Label]. Empty
     * only while no pin is held. Unlike [card0Hash] it is never the value a store build bakes. Additive.
     */
    val pinnedCard0Hash: String = "",
) {
    /** The label beside [pinnedCard0Hash]. */
    val pinnedCard0Label: CopyKey get() = CopyKey.INSTANCE_CARD0_PINNED
}

/**
 * What the last check of the card chain found (§4.4; it runs on every policy probe and sync). One to one with the
 * engine's `CardStatus`, except `Unreachable`, which changes nothing here: the state before it stays. [Stopped] is
 * also its `PinState.Forked`, and [Damaged] its `PinState.Damaged`: both are kept with the pin and outlast a restart.
 */
sealed class InstanceCardState {
    /** The chain continues the pin (`CardStatus.Ok`). */
    class Ok internal constructor() : InstanceCardState()

    /**
     * Fork (`CardStatus.Fork`): the chain no longer contains the pinned card. **The app has stopped using the
     * instance: no sign-in, no sync, no writes.** Show [CopyKey.CARD_FORK]; the only way on is
     * [InstanceApi.forgetServer]. A server whose operator reset its identity shows as [Withheld] until the new
     * card 0 appears, and then as this (§4.6, FC-4). **A fork is durable**: it is stored with the pin, and a server
     * that serves the old chain again later stays stopped until it is forgotten.
     */
    class Stopped internal constructor() : InstanceCardState()

    /**
     * This device's stored pin for the server does not decode (`PinState.Damaged`). It is never read as "no pin":
     * the server is blocked for everything, as in [Stopped], until [InstanceApi.forgetServer].
     * [InstanceSnapshot.label] then carries the origin with an empty name, because there is no readable card to take
     * a name from.
     *
     * GAP (§4.4 "Rules for the pin store"): the design gives no wording for it.
     */
    class Damaged internal constructor() : InstanceCardState()

    /**
     * Withheld (`CardStatus.Withheld`): the chain ends below the pin. Show [line]. A chain served below the pin stops
     * nothing ([CopyKey.CARD_WITHHELD]); where no card is served at all ([noCard]), nothing that carries a credential is
     * sent until a card verifies, while the copy stays open and changes wait on the device (§4.6 step 2). Signed out
     * ([atEntry]) no copy is open: only the card is read, and nothing goes on with that server until a card verifies.
     */
    class Withheld internal constructor(
        /** The server serves no card at all (an empty chain). Additive. */
        val noCard: Boolean = false,
        /** Shown while the app is signed out ([AppPhase.ENTRY]), where no copy is open. Additive. */
        val atEntry: Boolean = false,
    ) : InstanceCardState() {
        /**
         * [CopyKey.CARD_NOT_SERVED_ENTRY] where [noCard] and [atEntry], [CopyKey.CARD_NOT_SERVED] where [noCard] alone,
         * else [CopyKey.CARD_WITHHELD]. Additive.
         */
        val line: CopyKey get() = when {
            noCard && atEntry -> CopyKey.CARD_NOT_SERVED_ENTRY
            noCard -> CopyKey.CARD_NOT_SERVED
            else -> CopyKey.CARD_WITHHELD
        }
    }

    /**
     * A newer card failed verification (`CardStatus.Refused`). The pin stays and nothing is followed.
     *
     * GAP (§4.4): the design names the fork and the withheld chain; it gives no wording for a chain whose newer
     * card does not verify.
     */
    class NotVerified internal constructor() : InstanceCardState()

    /**
     * The newest verified card moves the instance to [toOrigin] (`CardStatus.Moved`). One tap on
     * [InstanceApi.followMove] moves the namespace, with no Trust Gate: the move is signed by the pinned operator key.
     * A card that changes both the address and the kind shows as [KindChanged] first; the move follows it.
     */
    class Moved internal constructor(
        /** The instance as pinned: its name and the old origin. */
        val from: InstanceLabel,
        val toOrigin: String,
        /**
         * This device already holds a pin for [toOrigin] (`CardStatus.PinConflict`, §4.4 `pin_conflict`): a move
         * never replaces a pin that exists, so [InstanceApi.followMove] answers [MoveResult.ALREADY_PINNED_THERE]
         * and nothing moves. The way on is to forget one of the two servers: this one
         * ([InstanceApi.forgetServer]), or the one this device knows at the new address
         * ([InstanceApi.forgetServerAtNewAddress]), after which the move can be followed. It is set once a follow
         * was refused for it, or a check of the chain found it.
         *
         * GAP (§4.4): the design gives no wording for it.
         */
        val alreadyPinnedThere: Boolean,
    ) : InstanceCardState() {
        val line: CopyLine get() = CopyLine.of(CopyKey.CARD_MOVED, from.name, from.origin, toOrigin)
    }

    /**
     * The newest verified card changes the instance's `kind` (`CardStatus.KindChanged`). It decides which recovery
     * rules apply, so it is never followed silently: [gate] is the Trust Gate in its `KIND_CHANGE` wording, and
     * until [InstanceApi.acceptKindChange] the app keeps using the old kind (T2-Rec).
     */
    class KindChanged internal constructor(
        val gate: TrustGatePrompt,
        /**
         * The person answered "not now" ([InstanceApi.kindChangeNotNow]): do not raise the gate again by itself
         * until the next unlock. The old kind stays in force, and "Instance details" still says the server claims a
         * change, where [InstanceApi.acceptKindChange] is offered.
         */
        val putOff: Boolean,
    ) : InstanceCardState()

    /**
     * The baked public instance says it moved or changed its kind. A store build follows neither (T-R7): show
     * [sentence]. There is no intent; only an app update helps.
     */
    class UpdateAndvari internal constructor(
        /** [CopyKey.CARD_MOVED_UPDATE] or [CopyKey.CARD_CHANGED_UPDATE]. */
        val sentence: CopyKey,
    ) : InstanceCardState()
}

interface InstanceApi {
    /**
     * Follow a signed move: the namespace moves to the new origin, unless this device already pins that origin.
     * [card] is one on show: [AppSnapshot.instance]'s (which is also [EntryScreen.ServerChanged]'s while that screen
     * is up), or the one on [OpenedInvite.ServerChanged]. Either way the move acts on the server the card names.
     * When that is the server this app is signed in to, the session moves with its namespace: the app goes on at
     * the new address.
     */
    suspend fun followMove(card: InstanceCardState.Moved): MoveResult

    /**
     * "Try again" on an [UnfinishedMove]: move this device's data to the new address once more. [move] is the one on
     * [AppSnapshot.instance]. [MoveResult.DONE]: the server opens at the new address, as after a followed move (a new
     * kit is asked for at the next unlock). [MoveResult.NOT_FINISHED]: it failed again, and nothing changed.
     */
    suspend fun finishMove(move: UnfinishedMove): MoveResult

    /**
     * The way on from [MoveResult.ALREADY_PINNED_THERE] that keeps this server: forget the server this device
     * already knows at [InstanceCardState.Moved.toOrigin], its pin and its data on this device, so the move can be
     * followed. Only for a card whose [InstanceCardState.Moved.alreadyPinnedThere] is set
     * ([PlainResult.STALE] otherwise). The server is told nothing, and the move itself is still [followMove].
     *
     * Every copy this device holds at the new address goes with it, stopped or not, with the changes made on this device
     * that never reached that server. So where [forgetServerAtNewAddressCheck] needs the person's confirmation, this
     * answers [PlainResult.UNSENT_NOT_CONFIRMED] and nothing is deleted, as [forgetServer] does; the screen shows that
     * check's lines and the person confirms with [forgetServerAtNewAddressConfirmed].
     */
    suspend fun forgetServerAtNewAddress(card: InstanceCardState.Moved): PlainResult

    /**
     * Before forgetting the server at [card]'s new address ([forgetServerAtNewAddress]): the same check as
     * [forgetServerCheck], for the server at [InstanceCardState.Moved.toOrigin] (the copies held there, stopped or not; a
     * count that cannot be told is null). It is the same object for as long as what it says holds. Null where
     * [forgetServerAtNewAddress] would answer STALE. Additive.
     */
    fun forgetServerAtNewAddressCheck(card: InstanceCardState.Moved): ForgetServerCheck?

    /**
     * Forget the server at the new address after the person's confirmation of [check], which the screen showed with its
     * lines: as [forgetServerAtNewAddress], and over a stopped copy or changes not sent too. [PlainResult.STALE] where
     * [check] is no longer what [forgetServerAtNewAddressCheck] says for the card on show: nothing is deleted. Additive.
     */
    suspend fun forgetServerAtNewAddressConfirmed(check: ForgetServerCheck): PlainResult

    /** Confirm the Trust Gate of a `kind` change: the new kind's rules apply from here. [card] as for [followMove]. */
    suspend fun acceptKindChange(card: InstanceCardState.KindChanged): PlainResult

    /**
     * "Not now" on the gate of a `kind` change: the gate closes until the next unlock
     * ([InstanceCardState.KindChanged.putOff]) and the old kind stays in force. Nothing is sent or stored.
     */
    fun kindChangeNotNow(card: InstanceCardState.KindChanged)

    /**
     * "Forget this server": remove [instance]'s card pin and its namespace's data from this device, and return to
     * the first screen. It is the way out of [InstanceCardState.Stopped] and [InstanceCardState.Damaged] (§12.3). A
     * session on that server is dropped with it. The server is told nothing.
     *
     * [instance] is one on show: [AppSnapshot.instance] (which is also the one on [EntryScreen.ServerChanged] while
     * that screen is up), or the one on [OpenedInvite.ServerChanged] ([PlainResult.STALE] for any other). So what is
     * forgotten is what the screen named: forgetting the server an opened invite named leaves this app signed in
     * where it is and only closes the invite.
     *
     * Where a copy this device holds there is stopped at a jump of the server's change counter, or changes made on this device that never reached the server would go, or vaults kept there under Recently removed would ([ForgetServerCheck.heldCopies]), or this device
     * cannot tell whether some would, the forgetting asks as the sign-out does: this answers
     * [PlainResult.UNSENT_NOT_CONFIRMED] and nothing is deleted; the screen shows [forgetServerCheck]'s lines and the
     * person confirms with [forgetServerConfirmed].
     *
     * What the question counted as lost goes first, and only then the pin, the session and the rest.
     * [PlainResult.NOT_ALL_REMOVED] where this device could not remove all of it: the forgetting stopped there, the server
     * and the session stay, and a vault open there is locked.
     */
    suspend fun forgetServer(instance: InstanceSnapshot): PlainResult

    /**
     * Before "Forget this server" for [instance] (one on show, as for [forgetServer]): whether the forgetting ends the stop
     * of a copy held there, and how many changes made on this device the forgetting takes. Read it
     * when the confirmation opens; it is the same object for as long as what it says holds. Null where [forgetServer] would answer STALE. Additive.
     */
    fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck?

    /**
     * "Forget this server" after the person's confirmation of [check], which the screen showed with its lines: as
     * [forgetServer], and over a stopped copy or changes not sent too. [PlainResult.STALE] where [check] is no longer what
     * [forgetServerCheck] says for that server (a lock, more changes, the server no longer on show): nothing is deleted; show
     * the new check. One change leaves the yes standing: the notes have less to tell than [check] said
     * ([ForgetServerCheck.notedLines]), and no newer check was handed out. Additive.
     */
    suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult
}

/**
 * What "Forget this server" would delete that the server may not have ([InstanceApi.forgetServerCheck]): the changes made
 * on this device that have not synced, in every copy held there, stopped or not, and the signed changes to shared vaults
 * of an account that signed out here; the vaults kept there under Recently
 * removed ([ForgetServerCheck.heldCopies]); and where a copy this device
 * holds there is stopped at a jump of the server's change counter, the forgetting is that stop's own end and asks as the
 * sign-out does ([SignOutCheck]). It carries the person's confirmation, so it is made only by the app interface.
 */
class ForgetServerCheck internal constructor(
    internal val origin: String,
    /**
     * A copy this device holds at that server is stopped at a jump of the server's change counter: the forgetting needs the
     * person's confirmation of this check ([InstanceApi.forgetServerConfirmed]).
     */
    val restoredStop: Boolean,
    /**
     * The changes made on this device that have not synced (the server may not have them) and that go with the forgetting:
     * those in the copies held there, stopped or not, counted as the sign-out counts them ([SignOutCheck.unsentChanges]), and
     * the signed changes to shared vaults that it takes, those of an account that signed out here among them. Null where this
     * device cannot tell (a copy held there whose vault is not open: locked, or another account's; or a part that cannot be
     * read now). Anything but 0 needs the person's confirmation.
     */
    val unsentChanges: Int?,
    /** The vault of the stopped copy is open, so a backup file can be made now. */
    internal val open: Boolean,
    /**
     * The lock is the only thing that hides the count: the kept account's own copy at that server is the stopped one, its
     * vault is not open, and no other copy is held or stopped there, so unlocking tells the count.
     */
    internal val onlyLockHidesCount: Boolean = false,
    /** The kept account's vault at that server is open here, stopped or not, so a backup file can be made now. */
    internal val keptOpen: Boolean = false,
    /**
     * [restoredStop] comes only from another account's copy held there: the kept account's own copy (open, or at rest
     * beside its vault in memory) is not stopped. That copy cannot be opened here, so no backup file can be made of it.
     */
    internal val onlyOthersStopped: Boolean = false,
    /**
     * The held copies the forgetting removes from this device with the copies there: the vaults kept here under Recently
     * removed (vaults an account no longer has on the server, with any changes parked in them), of every account held at
     * that server, counted now as the sign-out counts one account's ([SignOutCheck.heldCopies]). Null where this device
     * cannot tell: a copy held there whose vault is not open (locked, or another account's), a copy at rest beside a vault
     * held in memory that is stopped or whose mark cannot be read, a vault held in memory beside which a copy may lie at
     * rest (the platform's check does not rule one out, or the removal that a server's rule asks for is still owed), or a
     * part that cannot be read now. Anything but 0 needs the person's confirmation. Additive.
     */
    val heldCopies: Int? = 0,
    /**
     * How many logins the phone caught the forgetting takes, as the engine counted them for this check (every account's at
     * this server's address, and at [formerOrigins]): the count its question says. Null where it cannot tell. A count that
     * changes makes a new check, so a yes given to this one is refused once another count waits.
     */
    internal val caughtLogins: Int? = 0,
    /**
     * The former addresses of the account kept at this server, whose caught logins (every account's filed there) the
     * forgetting takes with that account's end: [caughtLoginsWaiting] counts them there as well. Filled by the engine.
     */
    internal val formerOrigins: List<String> = emptyList(),
    /**
     * How many passkeys the iPhone's AutoFill extension made wait here for any account of this server, as the engine
     * counted them for this check by their outsides only: every account's at this server's address, and at
     * [formerOrigins]. The forgetting keeps them, and its question says so ([passkeysLine]). Null where this device cannot
     * tell. A count that changes makes a new check, so a yes given to this one is STALE.
     */
    internal val queuedPasskeys: Int? = 0,
    /**
     * What the notes of the accounts the forgetting deletes still have to tell, by kind only, for every account there,
     * whether its vault is open here or not: the lines of [notedLines]. A change makes a new check, so a yes given to this
     * one is STALE. One exception: [InstanceApi.forgetServerConfirmed] still takes a yes to the check handed out last if that
     * check named every kind that is left.
     */
    internal val untold: Set<io.silencelen.andvari.core.app.content.UnsavedAtLock.UntoldKind> = emptySet(),
    /**
     * The very entries behind [caughtLogins], [queuedPasskeys] and [heldCopies], from the same reading. Another entry in the
     * place of one of them makes a new check, also at the same number, so a yes given to this one is STALE.
     */
    internal val counted: CountedEntries = CountedEntries.NOT_READ,
    /** An account that signed out on this device made some of [unsentChanges]: no copy here holds those ([countLine]). */
    internal val signedOutChanges: Boolean = false,
    /**
     * Some of [unsentChanges] are the kept account's own and not signed changes to shared vaults, so a backup file of its
     * open vault can keep them ([backupOffered]). True too where this device cannot tell.
     */
    internal val backupKeepsSome: Boolean = true,
) {
    /** The kept account's own copy there is the stopped one, so the forgetting is that stop's own end. */
    private val ownStop: Boolean get() = restoredStop && !onlyOthersStopped

    /**
     * The forgetting needs the person's confirmation of this check: a copy there is stopped, or changes not sent would go
     * ([unsentChanges]), or held copies would ([heldCopies]), or this device cannot tell whether some would; or caught
     * logins go ([caughtLoginsWouldGo]), or passkeys the AutoFill extension made wait here ([queuedPasskeysWait]); or a
     * note the forgetting deletes still has something to tell ([notedLines]).
     */
    val needsConfirmation: Boolean get() = restoredStop || unsentChanges != 0 || heldCopies != 0 ||
        caughtLoginsWouldGo() || queuedPasskeysWait() || untold.isNotEmpty()

    /**
     * Passkeys the AutoFill extension made wait here for an account of this server ([queuedPasskeys]), or this device
     * cannot tell. The forgetting keeps them, but neither forgetting runs without a yes to a check that said so (the plain
     * calls answer [PlainResult.UNSENT_NOT_CONFIRMED]), and that yes holds only while the very passkeys this check counted
     * wait at the yes ([counted]): one made after the question was put makes another check, and the yes is STALE.
     */
    private fun queuedPasskeysWait(): Boolean = queuedPasskeys != 0

    /**
     * The line of the passkeys that wait ([queuedPasskeys]): one, how many ({0}), or that this device cannot tell, each
     * saying that they stay on this device and when andvari could add them; null at 0. Drawn right after [caughtLine].
     * Additive.
     */
    val passkeysLine: CopyLine?
        get() = QueuedPasskeysCount.line(queuedPasskeys, CopyKey.FORGET_PASSKEYS_KEPT_ONE, CopyKey.FORGET_PASSKEYS_KEPT_MANY, CopyKey.FORGET_PASSKEYS_UNKNOWN)

    /**
     * Logins the phone caught that the forgetting takes wait ([caughtLogins]), or this device cannot tell: neither
     * forgetting runs without a yes to a check that counted them (the plain calls answer
     * [PlainResult.UNSENT_NOT_CONFIRMED]), and that yes holds only while the very logins this check counted wait at the yes
     * ([counted]): one caught after the question was put makes another check, also where it takes the place of one that
     * waited, and the yes is STALE.
     */
    private fun caughtLoginsWouldGo(): Boolean = caughtLogins != 0

    /**
     * The line that counts the held copies the forgetting also removes ([heldCopies], with the changes parked in them),
     * shown right after [countLine] (alone where [countLine] is null), as [SignOutCheck.heldLine] follows the sign-out's
     * count. Where the count cannot be told, the line says that vaults may be kept here and go with the forgetting. Null
     * at 0. Where a copy there is stopped at a jump of the server's change counter ([restoredStop]), nothing can be copied
     * out of it, so each line ends before its pointer to Recently removed (the *_STOPPED keys). Additive.
     */
    val heldLine: CopyLine?
        get() = when (val n = heldCopies) {
            null -> CopyLine.of(if (restoredStop) CopyKey.FORGET_HELD_UNKNOWN_STOPPED else CopyKey.FORGET_HELD_UNKNOWN)
            0 -> null
            1 -> CopyLine.of(if (restoredStop) CopyKey.FORGET_HELD_LOST_ONE_STOPPED else CopyKey.FORGET_HELD_LOST_ONE, "1")
            else -> CopyLine.of(if (restoredStop) CopyKey.FORGET_HELD_LOST_STOPPED else CopyKey.FORGET_HELD_LOST, n.toString())
        }

    /**
     * How many logins autofill caught wait in [store] for any account of this server, counted by what each entry's outside
     * names (every account at this server's address, and at [formerOrigins]: the forgetting takes them all, over a stopped
     * copy too); entries that name nobody are not counted. Null where [store] cannot be read now: this device cannot tell.
     * The app reads it when it draws the question, and again at the yes: where the count changed, it forgets nothing and
     * shows the question again with the new count. Additive.
     */
    fun caughtLoginsWaiting(store: SaveQueueStore): Int? =
        CaughtLoginsCount.waiting(store, origin, null, everyAccount = true, formerOrigins = formerOrigins)

    /**
     * The forgetting needs the person's confirmation of this check with [caught], the count of [caughtLoginsWaiting] the
     * question shows: [needsConfirmation], or caught logins go ([caught] not 0, or null: this device cannot tell). Additive.
     */
    fun needsConfirmation(caught: Int?): Boolean = needsConfirmation || caught != 0

    /**
     * Drawn last of the lines that say what is lost, after [heldLine]: how many logins autofill caught go ([caught], the
     * count of [caughtLoginsWaiting]), or that this device cannot tell; null at 0. Additive.
     */
    fun caughtLine(caught: Int?): CopyLine? = when (caught) {
        null -> CopyLine.of(CopyKey.FORGET_CAUGHT_LOGINS_UNKNOWN)
        0 -> null
        1 -> CopyLine.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_ONE)
        else -> CopyLine.of(CopyKey.FORGET_CAUGHT_LOGINS_LOST_MANY, caught.toString())
    }

    /**
     * What the notes of the accounts the forgetting deletes still have to tell ([untold]), for every account there, whether
     * its vault is open here or not: one line per kind, in a fixed order, each once however many accounts bring it up, then
     * [CopyKey.UNTOLD_GOES]; no name and no number. Empty where nothing stands.
     * Drawn after every other line of the question; where it is not empty, no line of the question says that every change
     * has synced. Additive.
     */
    val notedLines: List<CopyLine> get() = io.silencelen.andvari.core.app.content.UnsavedAtLock.UntoldKind.lines(untold)

    /**
     * First, the question about a backup file: where the kept account's own copy is the stopped one,
     * [CopyKey.RESTORED_KEEP_SAVES_FORGET]; otherwise, where [backupOffered], [CopyKey.FORGET_UNSENT_KEEP_BACKUP] (also
     * where only another account's copy there is stopped), or its twin [CopyKey.FORGET_UNSENT_KEEP_BACKUP_PASSKEYS], in the
     * same words, where passkeys the AutoFill extension made wait or this device cannot tell ([queuedPasskeys] not 0).
     * Neither says what the forgetting deletes: [countLine] and the lines after it do. Otherwise, where
     * [restoredStop], [CopyKey.RESTORED_KEEP_SAVES_FORGET]; null otherwise.
     */
    val restoredLine: CopyLine?
        get() = when {
            ownStop -> CopyLine.of(CopyKey.RESTORED_KEEP_SAVES_FORGET)
            backupOffered -> CopyLine.of(if (queuedPasskeys != 0) CopyKey.FORGET_UNSENT_KEEP_BACKUP_PASSKEYS else CopyKey.FORGET_UNSENT_KEEP_BACKUP)
            restoredStop -> CopyLine.of(CopyKey.RESTORED_KEEP_SAVES_FORGET)
            else -> null
        }

    /**
     * "Export an encrypted backup" is offered under [restoredLine]. Where the kept account's own copy is the stopped one:
     * while its vault is open. Otherwise: while its vault is open there, where some of the changes that would go are ones
     * that the file can keep, or this device cannot tell ([backupKeepsSome]). That holds too over a copy that a change of
     * the server's identity stopped for good, and beside another account's stopped copy. Only the kept account's vault goes
     * into the file: no change of another account, and no signed change to a shared vault. Where only such changes would
     * go, no file is offered. A choice before the yes, never a bar.
     */
    val backupOffered: Boolean get() = if (ownStop) open else keptOpen && unsentChanges != 0 && backupKeepsSome

    /**
     * Last: what goes with the copies. A count, stopped or not, as the sign-out's check of a stopped copy says it
     * ([CopyKey.RESTORED_UNSENT_ONE], [CopyKey.RESTORED_UNSENT_MANY]: changes made here that have not synced; any the
     * server does not have go with this device's copy); where an account that signed out here made some of them
     * ([signedOutChanges]), a line that names no copy ([CopyKey.FORGET_SERVER_UNSENT_ONE], [CopyKey.FORGET_SERVER_UNSENT_MANY]).
     * Where it cannot be counted, the line is chosen by why: where the lock is the only thing
     * that hides it ([onlyLockHidesCount]), it says that it cannot be counted while locked ([CopyKey.RESTORED_UNSENT_UNKNOWN]),
     * chosen by the vault's state as the sign-out's line is: where the kept account's vault is open there ([keptOpen]), the
     * form that says nothing of a lock ([CopyKey.RESTORED_UNSENT_UNKNOWN_OPEN]); everywhere else unlocking would not tell
     * it, so [CopyKey.FORGET_SERVER_UNSENT_UNKNOWN]. Null where nothing goes.
     */
    val countLine: CopyLine?
        get() = when {
            unsentChanges == 1 && signedOutChanges -> CopyLine.of(CopyKey.FORGET_SERVER_UNSENT_ONE)
            unsentChanges != null && signedOutChanges -> CopyLine.of(CopyKey.FORGET_SERVER_UNSENT_MANY, unsentChanges.toString())
            unsentChanges != null -> stoppedCopyCountLine(unsentChanges, vaultOpen = keptOpen)
            onlyLockHidesCount -> stoppedCopyCountLine(null, vaultOpen = keptOpen)
            else -> CopyLine.of(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN)
        }
}

/** What following a signed move came to (the engine's `InstanceTrust.followMove`). */
enum class MoveResult(override val trouble: Trouble? = null, override val sentence: CopyKey? = null) : IntentResult {
    /** The namespace moved to the new address. */
    DONE,

    /**
     * This device already holds a pin for the new address (`pin_conflict`): a move never replaces a pin that exists
     * (§4.4 "Rules for the pin store"). Nothing moved, and the prompt stays, now with
     * [InstanceCardState.Moved.alreadyPinnedThere] set: the way on is to forget one of the two servers.
     *
     * GAP (§4.4): the design gives no wording for it.
     */
    ALREADY_PINNED_THERE,

    /**
     * The move stands, but this device's data could not be moved to the new address: [AppSnapshot.instance] now
     * carries [InstanceSnapshot.unfinishedMove], and [InstanceApi.finishMove] tries again. A vault that was open is
     * locked, and does not open until the move is finished.
     */
    NOT_FINISHED,

    /**
     * The address moved and this device followed (the pin, its records and the session are at the new address), but the
     * new address did not check out: it serves another chain (a fork), an older one, or one that is refused.
     * [AppSnapshot.instance] is now the new address with the card that says so (a fork shows the stop card and
     * "Forget this server"). Nothing is sent there while it stands.
     *
     * GAP (§4.4): the design gives no wording for it.
     */
    MOVED_NOT_VERIFIED,
    STALE(Trouble.STALE),
    UNREACHABLE(Trouble.UNREACHABLE),
    RATE_LIMITED(Trouble.RATE_LIMITED),
    UPDATE_REQUIRED(Trouble.UPDATE_REQUIRED),
    FAILED(Trouble.FAILED),

    /** [Trouble.SERVER_STOPPED]: this device's copy is stopped, and nothing was sent. Additive. */
    SERVER_STOPPED(Trouble.SERVER_STOPPED, CopyKey.RESTORED_NOT_ASKED),
    ;

    override val done: Boolean get() = this == DONE
}
