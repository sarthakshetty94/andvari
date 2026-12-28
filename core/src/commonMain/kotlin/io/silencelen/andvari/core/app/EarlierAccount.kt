package io.silencelen.andvari.core.app

/**
 * "Forget the earlier account on this device". A device remembers, for an address at a server,
 * which account it is (its id and identity key), and that memory outlives a sign-out on purpose: it stops a server from
 * handing the device another account under a known address. It also means that when a person deletes their account and
 * makes it again under the same address, this device refuses the new one. This is that refusal, and the person's way out.
 *
 * It stands in [AppSnapshot.earlierAccount] while the screen whose refusal raised it is on show: a sign-in, a registration
 * before anything was made, a recovery with the kit (its check or its commit, nothing committed), a request for the
 * operator's help (its answer, kept), or a device link's pickup, each refused because this device knows the address under
 * an earlier account (the session keeper's own reason, not a fault of the server's answer in itself), ANOTHER account (by
 * its id) than the one the server serves now. It is never raised where the server serves the SAME account under another
 * identity key (that is the identity fault, and nothing can be forgotten there: a remade account never has its old id),
 * where the device cannot tell the two apart, where the refusal was about something else, and never for an account this
 * device keeps open, keeps under another address or at the server's new address, or holds as its server's operator.
 *
 * The screen shows [title], [refusal], [ifRemade], [ifServer] and [howToTell] (each a sentence of its own), with
 * [forgetLabel] and [CopyKey.CANCEL], neither preselected or focused:
 * - [forgetLabel] is [EntryApi.askToForgetEarlierAccount]: the second confirmation, this object again with [confirming],
 *   which shows [confirmTitle], [confirmLines] and [confirmLabel] with [CopyKey.CANCEL]. Nothing is forgotten yet.
 * - [confirmLabel] is [EntryApi.forgetEarlierAccount] with the confirming object; [ForgetEarlierResult] says what came of
 *   it, and [lineFor] its sentence with the address.
 * - [CopyKey.CANCEL] is [EntryApi.keepEarlierAccount]: from the confirmation back to the offer, from the offer away.
 *
 * Only the person, on this device, sets it off: no server answer, link, mail or timer reaches it, and a lock between the two
 * steps takes the confirmation back (nothing is forgotten). It carries the person's confirmation, so only the app interface
 * makes one, and it has no `copy`.
 */
class EarlierAccountKnown internal constructor(
    /** The address the refused flow was for. */
    val email: String,
    /** The server the refusal is about, as this device's pin names it. */
    val instance: InstanceLabel,
    /**
     * This device keeps a copy of the earlier account (locked, its session ended), or holds its data without reading it as
     * the kept session (a session record that could not be read), which the forgetting deletes with its changes that were
     * not sent. False when no copy of it is kept or held here.
     */
    val keptCopy: Boolean,
    /**
     * How many changes made on this device under that account were never sent and go with the forgetting: with [keptCopy],
     * those of its copy counted as a sign-out counts them ([AppApi.signOutCheck]) plus its signed changes to shared vaults
     * waiting here; without a copy, those signed changes alone (a sign-out keeps them; the forgetting does not). Null when
     * this device cannot tell (always, where its data is held here). Never 0 over a change that waits.
     */
    val unsentChanges: Int?,
    /** The second confirmation is on show ([EntryApi.askToForgetEarlierAccount] was taken). */
    val confirming: Boolean,
    internal val origin: String,
    internal val emailNorm: String,
    /** The account this device knows under the address: the one the forgetting forgets, and no other. */
    internal val earlierUserId: String,
    /** The screen whose refusal raised it: shown only while that screen is on show. */
    internal val on: Any,
    /**
     * The account the server served when the refusal was made: ANOTHER account than [earlierUserId] (by id), or no offer is
     * made. Where the address comes to be tied to this very account, the offer is not made and its confirmation is not taken.
     */
    internal val servedUserId: String,
    /**
     * The copy of the earlier account this device keeps ([keptCopy]) stopped at a jump of the server's change counter: the
     * forgetting this object confirms is that stop's own end, and deletes the copy with the saves the server may no longer
     * have; [confirmLines] says so in a line of its own. Additive.
     */
    val restoredStop: Boolean = false,
    /**
     * The vaults kept on this device under "Recently removed" (with any changes waiting in them) that the forgetting deletes
     * with that account's data here, at this server and at every former address of it: in a copy kept or held, and in the
     * store kept apart from a copy (where a server's rules allow none on devices, or removed it). Null: this device cannot
     * tell (always where a copy of it is held here on a platform that keeps cache files: that copy is not opened to count
     * them). 0 where none goes. Additive.
     */
    val heldCopies: Int? = 0,
    /**
     * How many logins the phone caught for that account the forgetting takes, as the engine counted them for this offer:
     * that account's own at this server and at [formerOrigins], over a stopped copy too. The count the confirmation says;
     * null where it cannot tell. Where the count at the yes is another, nothing is forgotten and the confirmation is shown
     * again with it ([ForgetEarlierResult.NOT_CONFIRMED]).
     */
    internal val caughtLogins: Int? = 0,
    /**
     * The former addresses of that account held here, whose caught logins the forgetting takes too: [caughtLoginsWaiting]
     * counts them there as well. Filled by the engine.
     */
    internal val formerOrigins: List<String> = emptyList(),
    /**
     * How many passkeys the iPhone's AutoFill extension made for that account wait on this device, the only copy of their
     * private half, as the engine counted them for this offer by their outsides only: that account's own at this server and
     * at [formerOrigins], over a stopped copy too. The forgetting keeps them, and the confirmation says so ([passkeysLine]).
     * Null where this device cannot tell. Where the count at the yes is another, nothing is forgotten and the confirmation
     * is shown again with it ([ForgetEarlierResult.NOT_CONFIRMED]).
     */
    internal val queuedPasskeys: Int? = 0,
    /**
     * What that account's notes still have to tell, by kind only, as the engine read them for this offer (that account
     * is never open here): the forgetting deletes them, and [notedLines] says them. Where they differ at the yes,
     * nothing is forgotten and the confirmation is shown again with them ([ForgetEarlierResult.NOT_CONFIRMED]).
     */
    internal val untold: Set<io.silencelen.andvari.core.app.content.UnsavedAtLock.UntoldKind> = emptySet(),
    /**
     * The very entries behind [caughtLogins], [queuedPasskeys] and [heldCopies], from the same reading. Where others are there
     * at the yes, also at the same number, nothing is forgotten and the confirmation is shown again
     * ([ForgetEarlierResult.NOT_CONFIRMED]).
     */
    internal val counted: CountedEntries = CountedEntries.NOT_READ,
) {
    val title: CopyKey get() = CopyKey.REMADE_ACCOUNT_TITLE

    /** The address and the server's name. */
    val refusal: CopyLine get() = CopyLine.of(CopyKey.REMADE_ACCOUNT_REFUSAL, email, instance.name)

    /** The first possibility: the account was deleted and made again, and this device remembers the earlier one. */
    val ifRemade: CopyKey get() = CopyKey.REMADE_ACCOUNT_IF_REMADE

    /** The second possibility: the server is not giving this device the account it knows; nothing should be forgotten. */
    val ifServer: CopyKey get() = CopyKey.REMADE_ACCOUNT_IF_SERVER

    /** How to tell: the person knows whether they (or the operator, with their knowledge) deleted it and made it again. */
    val howToTell: CopyKey get() = CopyKey.REMADE_ACCOUNT_HOW_TO_TELL

    /** The offer's button. Never preselected. */
    val forgetLabel: CopyKey get() = CopyKey.REMADE_ACCOUNT_FORGET

    /** While [confirming]: the second confirmation's heading; null otherwise. */
    val confirmTitle: CopyKey? get() = if (confirming) CopyKey.REMADE_ACCOUNT_CONFIRM_TITLE else null

    /**
     * While [confirming], in this order: what goes; with [keptCopy], that its copy is deleted with how many changes were
     * not sent (or that this device cannot tell); right after that line, the vaults kept under "Recently removed" that go
     * ([heldCopies]: one, how many, or that this device cannot tell; no line at 0); with [restoredStop] too, that the
     * stopped copy goes with the saves the server may no longer have ([CopyKey.REMADE_ACCOUNT_CONFIRM_STOPPED_COPY]); and
     * always, that it cannot be undone and what it means if the account was not made again; then, last, what that
     * account's notes still have to tell ([notedLines]). Where kept vaults go, or it cannot be told, the copy's line
     * never says that nothing is lost ([CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT_KEPT]); where the notes' lines
     * stand, it never says that every change was synced ([CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_DELETED] in place of
     * either ALL_SENT line). Empty otherwise.
     */
    val confirmLines: List<CopyLine>
        get() {
            if (!confirming) return emptyList()
            val copy = if (!keptCopy) {
                // No copy here: only that account's signed changes to shared vaults never sent go; said where there are any.
                when (val n = unsentChanges) {
                    null -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_SHARED_CANNOT_TELL, email)
                    0 -> null
                    1 -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_SHARED_ONE_UNSENT, email)
                    else -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_SHARED_UNSENT, email, n.toString())
                }
            } else when (val n = unsentChanges) {
                null -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_CANNOT_TELL, email)
                // Where the notes' lines stand ([notedLines]), the copy's line never says that every change was synced.
                0 -> CopyLine.of(if (untold.isNotEmpty()) CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_DELETED else if (heldCopies != 0) CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT_KEPT else CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT, email)
                1 -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ONE_UNSENT, email)
                else -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_UNSENT, email, n.toString())
            }
            // Right after the line about the copy: the vaults kept under "Recently removed" that go, with it or apart from any copy.
            val kept = when (val h = heldCopies) {
                null -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_HELD_UNKNOWN, email)
                0 -> null
                1 -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_HELD_ONE, email)
                else -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_HELD, email, h.toString())
            }
            val stopped = if (keptCopy && restoredStop) CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_STOPPED_COPY) else null
            return listOfNotNull(CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM, email), copy, kept, stopped, CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS)) + notedLines
        }

    /** While [confirming]: the button that forgets ([EntryApi.forgetEarlierAccount]); null otherwise. */
    val confirmLabel: CopyKey? get() = if (confirming) CopyKey.REMADE_ACCOUNT_CONFIRM_FORGET else null

    /** [result]'s sentence for this address; null for a result with no sentence of its own ([ForgetEarlierResult.STALE]). */
    fun lineFor(result: ForgetEarlierResult): CopyLine? = result.sentence?.let { CopyLine.of(it, email) }

    /**
     * How many logins autofill caught for the earlier account at this server wait in [store] and go with the forgetting
     * (that account's own, whether a copy of it is kept or not), counted by what each entry's outside names; entries that
     * name nobody are not counted. Null where [store] cannot be read now: this device cannot tell. The app reads it when it
     * shows the confirmation, and again at the yes: where the count changed, it forgets nothing and shows the confirmation
     * again with the new count. Additive.
     */
    fun caughtLoginsWaiting(store: SaveQueueStore): Int? =
        CaughtLoginsCount.waiting(store, origin, earlierUserId, formerOrigins = formerOrigins)

    /**
     * The line of the passkeys that wait ([queuedPasskeys]): one, how many ({0}), or that this device cannot tell, each
     * saying that they stay on this device and that andvari can add them only if the earlier account signs in here again;
     * null at 0. [confirmLinesWith] draws it while [confirming], right before [CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS].
     * Additive.
     */
    val passkeysLine: CopyLine?
        get() = QueuedPasskeysCount.line(queuedPasskeys, CopyKey.REMADE_ACCOUNT_PASSKEYS_KEPT_ONE, CopyKey.REMADE_ACCOUNT_PASSKEYS_KEPT_MANY, CopyKey.REMADE_ACCOUNT_PASSKEYS_UNKNOWN)

    /**
     * [confirmLines] for a confirmation that shows [caught], the count of [caughtLoginsWaiting]. Where caught logins go
     * ([caught] not 0, or null), or passkeys the AutoFill extension made wait ([queuedPasskeys] not 0, or null): the copy's
     * line never says that every change was synced ([CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_DELETED] in place of either
     * ALL_SENT line); the caught logins' line comes last of the lines that say what is lost, and [passkeysLine] after it,
     * right before [CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS]; what that account's notes still have to tell ([notedLines])
     * stays last, after it, as in [confirmLines]. [confirmLines] otherwise, and empty while not [confirming]. Additive.
     */
    fun confirmLinesWith(caught: Int?): List<CopyLine> {
        val lines = confirmLines
        if (lines.isEmpty()) return lines
        val said = when (caught) {
            null -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_UNKNOWN)
            0 -> null
            1 -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_LOST_ONE)
            else -> CopyLine.of(CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_LOST_MANY, caught.toString())
        }
        val passkeys = passkeysLine
        if (said == null && passkeys == null) return lines
        // The notes' lines end [confirmLines]: the caught logins' and the passkeys' lines go before them.
        val noted = notedLines
        val out = lines.dropLast(noted.size).map {
            val allSent = it.key == CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT || it.key == CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT_KEPT
            if (allSent) CopyLine.of(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_DELETED, email) else it
        }
        return out.dropLast(1) + listOfNotNull(said, passkeys) + out.last() + noted
    }

    /**
     * What that account's notes still have to tell ([untold]): one line per kind, each once, then
     * [CopyKey.UNTOLD_GOES]; no name and no number. Empty where nothing stands. Drawn while [confirming], last, after
     * [CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS], inside [confirmLines] and so inside [confirmLinesWith]; where it is not
     * empty, the copy's line never says that every change was synced. Additive.
     */
    val notedLines: List<CopyLine> get() = io.silencelen.andvari.core.app.content.UnsavedAtLock.UntoldKind.lines(untold)
}

/** What [EntryApi.forgetEarlierAccount] came to. Nothing is sent to the server in any of them. */
enum class ForgetEarlierResult(override val trouble: Trouble? = null, override val sentence: CopyKey? = null) : IntentResult {
    /**
     * Forgotten: this device no longer ties the address at that server to the earlier account, and nothing of that account
     * is left here (its copy, if one was kept, with its changes not sent, and every record kept for it). What this device
     * knows of the server stays: it is checked as before. [AppSnapshot.earlierAccount] goes; the next sign-in, registration,
     * recovery or link under the address is taken as on a device that never knew it, and [AppSnapshot.rememberedNewAccount]
     * says so once.
     */
    FORGOTTEN(sentence = CopyKey.REMADE_ACCOUNT_FORGOTTEN),

    /** This device no longer remembers an earlier account under the address: nothing was removed. The offer goes. */
    NOTHING_TO_FORGET(sentence = CopyKey.REMADE_ACCOUNT_NOTHING_TO_FORGET),

    /** A flow for that address at that server is under way on this device: nothing was removed. The offer stays, at its first step. */
    UNDER_WAY(sentence = CopyKey.REMADE_ACCOUNT_FORGET_UNDER_WAY),

    /**
     * This device keeps a request for the operator's help at that server, which holds the address for as long as it is kept:
     * nothing was removed. The way on is to leave the request first ([EntryApi.abandonOperatorHelp]). The offer stays, at its
     * first step.
     */
    REQUEST_KEPT(sentence = CopyKey.REMADE_ACCOUNT_FORGET_REQUEST_KEPT),

    /**
     * The account the address is tied to is one this device keeps (open, kept under another address or at the server's new
     * address, or held as its server's operator): nothing was removed. The offer goes; the way out is that account's own
     * (its sign-out, or the removal of the operator's account).
     */
    ACCOUNT_OPEN(sentence = CopyKey.REMADE_ACCOUNT_FORGET_ACCOUNT_OPEN),

    /**
     * Not the confirming step, or what it said no longer holds (a lock took the confirmation back; the copy or its count of
     * changes not sent changed): nothing was removed. The snapshot shows what holds now; confirm that.
     */
    NOT_CONFIRMED(sentence = CopyKey.REMADE_ACCOUNT_FORGET_NOT_CONFIRMED),

    /**
     * The address came to name, on this device, the very account the server serves (a take of it under the address while
     * the confirmation was on show): nothing was forgotten, because this device now knows the address as that account. No
     * offer stands, so there is nothing to read again; the way on is to try again (a sign-in). Where the address came to
     * name a third account, the answer is [NOT_CONFIRMED] with the confirmation shown again. Additive.
     */
    ADDRESS_NOW_THE_SERVED_ACCOUNT(sentence = CopyKey.REMADE_ACCOUNT_FORGET_ADDRESS_NOW_SERVED),

    /**
     * This device could not remove all that the confirmation counted as lost, or could not note the forgetting itself (a full
     * disk, for example, or a file that another program holds): some of it may be gone, and the account is not forgotten. It is
     * the answer too where a forgetting of that account had begun before and this device could not read its own records at
     * this yes. The offer stays, made anew at its first step, also where a forgetting begun earlier was to be finished. Additive.
     */
    NOT_ALL_REMOVED(sentence = CopyKey.FORGET_NOT_ALL_REMOVED),

    /**
     * At the yes, this device could not read its own records, so nothing could be compared with what the confirmation
     * counted: nothing was removed. The offer stays, made anew at its first step; where the records still cannot be read,
     * none stands. Where a forgetting of that account had begun before, some of it may be gone already, and the answer is
     * [NOT_ALL_REMOVED]. Additive.
     */
    NOT_READ(sentence = CopyKey.REMADE_ACCOUNT_FORGET_NOT_READ),

    STALE(Trouble.STALE),
    ;

    override val done: Boolean get() = this == FORGOTTEN
}

/**
 * [AppSnapshot.rememberedNewAccount]: said once, after the person forgot an earlier account under [email], when the next
 * account under that address at that server was taken on this device. [AppApi.dismissNewAccountRemembered] takes it away.
 */
class NewAccountRememberedNotice internal constructor(
    val email: String,
) {
    val line: CopyLine get() = CopyLine.of(CopyKey.REMADE_ACCOUNT_REMEMBERED, email)
}
