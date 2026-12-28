package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.entriesStrict

/**
 * The count of logins autofill caught that wait in the phone's save queue, for the questions that delete them
 * ([ForgetServerCheck], [ForgetUnknownDeletion], [EarlierAccountKnown], [HeldOperatorAccount], [DeletionScreen]), as
 * [SignOutCheck.caughtLoginsWaiting] counts the sign-out's, and the line that names one account's.
 */
internal object CaughtLoginsCount {
    /**
     * The entries of [store] whose outside names an account at [origin]: [userId]'s, or any account's where [everyAccount];
     * entries that name nobody are not counted. 0 where [store] holds no entry; null where it cannot be read now, or where
     * it holds entries and no account is named to count them by ([origin] null, or [userId] null without [everyAccount]):
     * this device cannot tell.
     */
    fun waiting(
        store: SaveQueueStore, origin: String?, userId: String?, everyAccount: Boolean = false,
        formerOrigins: Collection<String> = emptyList(),
    ): Int? = entriesWaiting(store, origin, userId, everyAccount, formerOrigins)?.size

    /**
     * Exactly the entries [waiting] counts, with the same nulls: each by its id, with what [store] holds under it. A question
     * keeps them beside its number, because another entry can take a waiting one's place ([CountedEntries]).
     */
    fun entriesWaiting(
        store: SaveQueueStore, origin: String?, userId: String?, everyAccount: Boolean = false,
        formerOrigins: Collection<String> = emptyList(),
    ): Map<String, String>? {
        val entries = try {
            store.entriesStrict()
        } catch (e: Exception) {
            return null
        }
        if (entries.isEmpty()) return emptyMap()
        if (origin == null || (userId == null && !everyAccount)) return null
        // At [origin] and at [formerOrigins]: the addresses the account was held at before a followed move, where an entry
        // the move's carry could not file again stays, and where the account's end deletes it.
        val at = (formerOrigins + origin).map { io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(it) }.toSet()
        return entries.filter { (_, bytes) ->
            io.silencelen.andvari.core.app.content.QueueEntries.decode(bytes)?.let { it.origin in at && (everyAccount || it.userId == userId) } == true
        }.mapValues { (_, bytes) -> io.silencelen.andvari.core.crypto.Bytes.toB64(bytes) }
    }

    /** The line for one account's [caught] logins: one, how many ({0}), or that this device cannot tell; null at 0. */
    fun line(caught: Int?): CopyLine? = when (caught) {
        null -> CopyLine.of(CopyKey.CAUGHT_LOGINS_UNKNOWN)
        0 -> null
        1 -> CopyLine.of(CopyKey.CAUGHT_LOGINS_LOST_ONE)
        else -> CopyLine.of(CopyKey.CAUGHT_LOGINS_LOST_MANY, caught.toString())
    }

    /**
     * The line of [kept] logins that an end keeps beside a stopped copy: [one], [many] with the count ({0}), or [unknown]
     * where this device cannot tell; null at 0.
     */
    fun keptLine(kept: Int?, one: CopyKey, many: CopyKey, unknown: CopyKey): CopyLine? = when (kept) {
        null -> CopyLine.of(unknown)
        0 -> null
        1 -> CopyLine.of(one)
        else -> CopyLine.of(many, kept.toString())
    }

    /**
     * The ids of exactly the entries [waiting] counts, with the same nulls: for every input, [waiting] is the size of
     * this set. An account's deletion keeps them, so that its end can tell a login caught after its yes by its id.
     */
    fun idsWaiting(
        store: SaveQueueStore, origin: String?, userId: String?, everyAccount: Boolean = false,
        formerOrigins: Collection<String> = emptyList(),
    ): Set<String>? = entriesWaiting(store, origin, userId, everyAccount, formerOrigins)?.keys

    /**
     * [idsWaiting] for one account, null where an id among them is not one a deletion's mark can keep
     * ([SaveQueue.validId]): this device cannot tell. A deletion counts by this one rule wherever it counts: its question,
     * a host's own count ([DeletionScreen.caughtLoginsWaiting]) and its confirm, so no two of them differ.
     */
    fun keptIdsWaiting(
        store: SaveQueueStore, origin: String?, userId: String?, formerOrigins: Collection<String> = emptyList(),
    ): Set<String>? = idsWaiting(store, origin, userId, formerOrigins = formerOrigins)?.takeIf { ids -> ids.all { SaveQueue.validId(it) } }
}

/**
 * The count of the passkeys the iPhone's AutoFill extension made while andvari was locked that wait in their own store
 * ([PasskeyQueue]), the only copy of their private half, for the six questions that end an account here: the sign-out
 * ([SignOutCheck]), "Forget this server" here or at its new address ([ForgetServerCheck]), the account's deletion
 * ([DeletionScreen]), the forgetting after a deletion whose outcome is not known ([ForgetUnknownDeletion]), the
 * removal of an account held as its server's operator ([HeldOperatorAccount]) and the forgetting of the earlier account
 * ([EarlierAccountKnown]); and the line that says one question's count. It reads each entry's outside only
 * ([PasskeyQueue.outside]): it never opens a seal, so it needs no key and counts while locked. It writes nothing and logs
 * nothing, and its lines name a count, never a site.
 */
internal object QueuedPasskeysCount {
    /**
     * The entries of [store] whose outside names an account at [origin] or at [formerOrigins]: [userId]'s, or any account's
     * where [everyAccount]. An entry whose outside does not read as one of this version is not counted. 0 where [store]
     * holds no entry; null where its listing cannot be read now, or where it holds entries and no account is named to count
     * them by ([origin] null, or [userId] null without [everyAccount]): this device cannot tell, never 0. It is the size of
     * [idsWaiting], so it counts exactly the entries an account's deletion reads.
     */
    fun waiting(
        store: SaveQueueStore, origin: String?, userId: String?, everyAccount: Boolean = false,
        formerOrigins: Collection<String> = emptyList(),
    ): Int? = idsWaiting(store, origin, userId, everyAccount, formerOrigins)?.size

    /**
     * The ids of exactly the entries [waiting] counts, with the same nulls (empty where [store] holds no entry): the one
     * reading of the store that every count of waiting passkeys and an account's deletion use, so none of them misses an
     * entry that another reads. The deletion keeps the ids its yes counted, removes by id, and tells a passkey that came
     * in after its yes by its id ([io.silencelen.andvari.core.app.content.ContentStores.passkeyIds]).
     */
    fun idsWaiting(
        store: SaveQueueStore, origin: String?, userId: String?, everyAccount: Boolean = false,
        formerOrigins: Collection<String> = emptyList(),
    ): Set<String>? = entriesWaiting(store, origin, userId, everyAccount, formerOrigins)?.keys

    /**
     * The same reading with what [store] holds under each id, sealed as it is. A question keeps the entries beside its
     * number, because another entry can take a waiting one's place ([CountedEntries]).
     */
    fun entriesWaiting(
        store: SaveQueueStore, origin: String?, userId: String?, everyAccount: Boolean = false,
        formerOrigins: Collection<String> = emptyList(),
    ): Map<String, String>? {
        val entries = try {
            store.entriesStrict()
        } catch (e: Exception) {
            return null
        }
        if (entries.isEmpty()) return emptyMap()
        if (origin == null || (userId == null && !everyAccount)) return null
        // The outside names the canonical address the passkey was sealed under, and the content's reader compares it with
        // the canonical address: this reads what the reader would take there.
        val at = (formerOrigins + origin).map { io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(it) }.toSet()
        return entries.filter { (_, bytes) ->
            PasskeyQueue.outside(bytes)?.let { it.origin in at && (everyAccount || it.userId == userId) } == true
        }.mapValues { (_, bytes) -> io.silencelen.andvari.core.crypto.Bytes.toB64(bytes) }
    }

    /** The line for [count] waiting passkeys: [one], [many] with the number ({0}), or [unknown] where this device cannot tell; null at 0. */
    fun line(count: Int?, one: CopyKey, many: CopyKey, unknown: CopyKey): CopyLine? = when (count) {
        null -> CopyLine.of(unknown)
        0 -> null
        1 -> CopyLine.of(one)
        else -> CopyLine.of(many, count.toString())
    }
}

/**
 * Settings › Delete account (§3.11, spec 03 §13): what a deletion would do now, and the request itself. A deletion
 * carries one signed `leave` for every shared vault the account is a member of, so each of those vaults' histories
 * shows the account leaving, signed by itself.
 */
class DeletionScreen internal constructor(
    /** This account's address, which the person types to confirm. */
    val email: String,
    /** Null until the server answered. */
    val plan: DeletionPlan?,
    /**
     * The server refused the request because a vault's history moved on while the leaves were being built
     * (`409 account_delete_log_stale`): the app fetched the heads again and is retrying by itself. Nothing was deleted.
     */
    val retrying: Boolean,
    /**
     * The last request got no answer that says what happened: the account may have been deleted. Never report it as
     * done or as failed; [AccountSettingsApi.checkDeletion] finds out.
     */
    val outcomeUnknown: Boolean,
    /**
     * What deleting the account removes from this device and never sends, counted now as a sign-out counts it, and
     * counted again at the confirm (a count that changed hands a new screen: the confirm of this one is STALE, and the
     * question is asked again). The changes made on this device not sent yet; null where this device cannot tell.
     * Additive.
     */
    val unsentChanges: Int? = 0,
    /** The held copies (vaults this account no longer has, kept on this device) deleting removes; null: cannot tell. Additive. */
    val heldCopies: Int? = 0,
    /** The account's server: where its caught logins are counted ([caughtLoginsWaiting]). Null where the screen was made without it. */
    internal val origin: String? = null,
    /** The account's id: whose caught logins are counted ([caughtLoginsWaiting]). Null where the screen was made without it. */
    internal val userId: String? = null,
    /**
     * The logins autofill caught for this account that wait and go with the deletion, counted by the engine at its server
     * and at [formerOrigins]; null: this device cannot tell. Any change of it makes a new screen, so the confirm of this one
     * is STALE and nothing is sent.
     */
    internal val caughtLogins: Int? = 0,
    /** The account's former addresses held here, whose caught logins the deletion takes too. */
    internal val formerOrigins: List<String> = emptyList(),
    /**
     * How many passkeys the iPhone's AutoFill extension made for this account wait on this device, the only copy of their
     * private half, counted for this screen by their outsides only: the account's own at its server and at [formerOrigins].
     * They go with the account, as the question says ([passkeysLine]). Null where this device cannot tell: none is removed
     * then, but nothing can open them once the account is gone. Any change makes a new screen: this one's confirm is STALE.
     */
    internal val queuedPasskeys: Int? = 0,
    /**
     * What the notes the deletion takes still have to tell, by kind only, the note of the vault open here included: the
     * lines of [notedLines]. Any change makes a new screen: this one's confirm is STALE.
     */
    internal val untold: Set<io.silencelen.andvari.core.app.content.UnsavedAtLock.UntoldKind> = emptySet(),
    /**
     * The very entries behind [caughtLogins], [queuedPasskeys] and [heldCopies], from the same reading. Another entry in the
     * place of one of them makes a new screen, also at the same number: this one's confirm is STALE, and nothing is sent.
     */
    internal val counted: CountedEntries = CountedEntries.NOT_READ,
) {
    /**
     * How many logins autofill caught for this account wait in [store] and go with the deletion (the account's own, at
     * its server and at [formerOrigins]), counted by the one rule the engine counts [caughtLogins] by: by what each
     * entry's outside names; entries that name nobody are not counted. 0 where [store] holds no entry; null where it
     * cannot be read now, where it holds entries and the screen was made without the account, or where an id of the
     * account's is not one the deletion can keep: this device cannot tell. The engine draws the question's count itself
     * ([caughtLine], [countLinesAndCaught]) and counts again at the confirm, where a changed count makes the confirm STALE
     * with a new screen: this count is for a host that reads [store] itself. Additive.
     */
    fun caughtLoginsWaiting(store: SaveQueueStore): Int? =
        CaughtLoginsCount.keptIdsWaiting(store, origin, userId, formerOrigins = formerOrigins)?.size

    /**
     * [countLines] for a question that shows [caught], the count of [caughtLoginsWaiting]: the caught logins' line comes
     * after them, so after [CopyKey.DELETION_COUNTS_CLOSE] where that stands (it still comes only with an unsent or held
     * line), and [passkeysLine] comes after the caught logins' line, then [notedLines] last; [countLines] alone where none
     * of them stands. Additive.
     */
    fun countLinesWith(caught: Int?): List<CopyLine> = countLines + listOfNotNull(CaughtLoginsCount.line(caught), passkeysLine) + notedLines

    /** The line of the caught logins this question counted: one, how many ({0}), or that this device cannot tell; null at 0. Additive. */
    val caughtLine: CopyLine? get() = CaughtLoginsCount.line(caughtLogins)

    /**
     * The line of the passkeys that wait ([queuedPasskeys]): one, how many ({0}), or that this device cannot tell, each
     * saying that they are lost with the account and that the person should make sure of another way to sign in to their
     * sites; null at 0. Drawn after [caughtLine]. Additive.
     */
    val passkeysLine: CopyLine?
        get() = QueuedPasskeysCount.line(queuedPasskeys, CopyKey.DELETION_PASSKEYS_LOST_ONE, CopyKey.DELETION_PASSKEYS_LOST_MANY, CopyKey.DELETION_PASSKEYS_UNKNOWN)

    /**
     * What the notes the deletion takes still have to tell ([untold]), the note of the vault open here included: one line
     * per kind, each once, then [CopyKey.UNTOLD_GOES]; no name and no number. Empty where nothing stands. Drawn last,
     * inside [countLinesWith] and [countLinesAndCaught]. Additive.
     */
    val notedLines: List<CopyLine> get() = io.silencelen.andvari.core.app.content.UnsavedAtLock.UntoldKind.lines(untold)

    /** The lines the question draws: [countLines], then [caughtLine], then [passkeysLine], then [notedLines] last, each where there is one. Additive. */
    val countLinesAndCaught: List<CopyLine> get() = countLinesWith(caughtLogins)

    /** The lines about unsent changes and held vaults, which deleting removes from this device, in order; empty where both counts are 0. Additive. */
    val countLines: List<CopyLine>
        get() {
            val out = ArrayList<CopyLine>()
            when (val n = unsentChanges) {
                null -> out += CopyLine.of(CopyKey.DELETION_UNSENT_UNKNOWN)
                0 -> {}
                1 -> out += CopyLine.of(CopyKey.DELETION_UNSENT_ONE, "1")
                else -> out += CopyLine.of(CopyKey.DELETION_UNSENT, n.toString())
            }
            // The held count is the line's second value ({1}); the first is the unsent count, not said in it. A count that
            // cannot be told has its own line in the same place, and the closing line always follows it.
            when (val h = heldCopies) {
                null -> out += CopyLine.of(CopyKey.DELETION_HELD_UNKNOWN)
                0 -> {}
                1 -> out += CopyLine.of(CopyKey.DELETION_HELD_ONE, unsentChanges?.toString() ?: "", "1")
                else -> out += CopyLine.of(CopyKey.DELETION_HELD, unsentChanges?.toString() ?: "", h.toString())
            }
            if (out.isNotEmpty()) out += CopyLine.of(CopyKey.DELETION_COUNTS_CLOSE)
            return out
        }
}

/** What deleting the account would do now (the engine's `DeletionPreview`, with the vaults by name). */
class DeletionPlan internal constructor(
    /** The vaults that go with the account: its personal vault and every vault only it holds. By name, where this device can read it. */
    val deletedVaults: List<String>,
    /** The shared vaults it leaves. A `leave` is signed for no other vault. */
    val leftVaults: List<String>,
    /** What stands in the way. The deletion is not offered while there is one. */
    val blockers: List<DeletionBlockerRow>,
    /** The account has two-step sign-in: the deletion needs the current code. */
    val codeNeeded: Boolean,
) {
    val canProceed: Boolean get() = blockers.isEmpty()
}

class DeletionBlockerRow internal constructor(
    val kind: DeletionBlockerKind,
    /** [DeletionBlockerKind.SHARED_VAULT_WITH_OTHERS]: the vault, by name; null otherwise or when it cannot be read. */
    val vaultName: String?,
    /** How many other accounts hold that vault. */
    val others: Int,
)

enum class DeletionBlockerKind {
    /** The account owns a shared vault others hold: delete it or hand it over first. */
    SHARED_VAULT_WITH_OTHERS,

    /** The account is the instance's operator: a signed handover makes another account the operator first (§9.1). */
    OPERATOR_ACCOUNT,

    /** A kind this build does not know: show it as a blocker it cannot explain, and never offer to go past it. */
    NOT_KNOWN,
}

interface AccountSettingsApi {
    /**
     * Change the master password. Every other session of the account ends; the recovery kit and any operator
     * recovery stay valid, because the account's key does not change, so no new kit is due. The current password goes,
     * as a re-authentication, to the session's own server only. Once the server answered, this device's copy opens
     * with the new password only. It needs the vault open and the session live (not signed out by the server).
     */
    suspend fun changeMasterPassword(current: String, replacement: String): PasswordChangeResult

    suspend fun openDeletion(): PlainResult

    fun closeDeletion()

    /**
     * Delete the account: the typed address, the master password, and the code when the plan asks for one. The
     * leaves are built at the heads the server served, and a head dated more than a day ahead of this device's
     * clock stops the deletion before anything is signed ([DeletionResult.FAR_FUTURE]). The yes stands for the vaults that
     * [screen] names. Where the server's plan, read again before anything is signed, takes or leaves others, nothing is
     * deleted. The answer is [DeletionResult.STALE] then, and the page names what holds now, or it is
     * [DeletionResult.BLOCKED] where something stands in the way.
     */
    suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult

    /** After an unknown outcome: ask the server whether the account still exists. */
    suspend fun checkDeletion(screen: DeletionScreen): PlainResult

    // ---- quick unlock (spec 01 §8.1) ----

    /**
     * Turn quick unlock on: the platform's prompt asks for the biometric, and the account's key is sealed under a key
     * only it releases. It needs [QuickUnlockSetting.state] [QuickUnlockState.OFF]. Turning it on does not renew the
     * periodic full password: that stays 30 days from the last time the password was typed here.
     */
    suspend fun turnOnQuickUnlock(setting: QuickUnlockSetting): QuickEnrolResult

    /** Turn it off: the sealed key and the device's key for it are destroyed. */
    fun turnOffQuickUnlock(setting: QuickUnlockSetting)

    /**
     * "Not now" on the offer ([QuickUnlockSetting.offerNow]): it comes back only after three more unlocks with the
     * password, and at most twice (design 2026-08-23 §7.1).
     */
    fun quickUnlockNotNow(setting: QuickUnlockSetting)

    /**
     * The question in front of the vault ([QuickUnlockSetting.askInFront]) was put on show: it is marked as shown on
     * this device for this account and is never asked in front again, whatever the answer. Its "Turn on" is
     * [turnOnQuickUnlock]; a cancelled or failed check leaves quick unlock off and the offer as it was.
     */
    fun quickUnlockAskedInFront(setting: QuickUnlockSetting)

    /**
     * "Not now" to the question in front (a swipe away of it counts the same): it counts as shown, and the offer is put
     * off with no later return. Settings still turns quick unlock on.
     */
    fun quickUnlockNotNowInFront(setting: QuickUnlockSetting)

    // ---- two-step sign-in (spec 03 rows 13 to 16) ----

    /** Settings › Two-step sign-in: asks the server whether it is on (`GET /account/totp`). */
    suspend fun openTwoStep(): PlainResult

    fun closeTwoStep()

    /**
     * "Turn on two-step sign-in" while it is off: needs the master password, which goes, as a re-authentication, to
     * the session's own server only. On [TwoStepResult.DONE] the screen holds a [TwoStepScreen.enrolment]: show its
     * key ([twoStepKey]) for the authenticator app, then [confirmTwoStep] with a code from it.
     */
    suspend fun startTwoStep(screen: TwoStepScreen, password: String): TwoStepResult

    /**
     * The key for the authenticator app, while [enrolment] is on show. It is read through this call, never carried
     * by a snapshot, as a kit's secret is.
     */
    fun twoStepKey(enrolment: TwoStepEnrolment): TwoStepKey?

    /** The first code from the authenticator app: two-step sign-in is on once it is accepted. */
    suspend fun confirmTwoStep(enrolment: TwoStepEnrolment, code: String): TwoStepResult

    /**
     * Since 2026-11-16 a code alone no longer turns two-step sign-in off: this sends nothing and answers
     * [TwoStepResult.PASSWORD_NEEDED]. Kept so that no app breaks; call [turnOffTwoStepWithPassword].
     */
    suspend fun turnOffTwoStep(screen: TwoStepScreen, code: String): TwoStepResult

    /**
     * Turn two-step sign-in off with a current [code] and the master [password], whose proof goes, as a
     * re-authentication, to the session's own server only. The server checks the password first and looks at the code
     * only after a right one: [TwoStepResult.WRONG_PASSWORD], then [TwoStepResult.TOO_MANY_TRIES] (wrong passwords or
     * wrong codes, with the wait in [AppApi.retryAfterSeconds]), then [TwoStepResult.WRONG_CODE]. The server mails the
     * account that it was turned off.
     */
    suspend fun turnOffTwoStepWithPassword(screen: TwoStepScreen, code: String, password: String): TwoStepResult

    /**
     * A new key for the authenticator app while two-step sign-in is on ([TwoStepScreen.enabled]): a current [code] and
     * the master [password], with the same answers as [turnOffTwoStepWithPassword]. On [TwoStepResult.DONE] the screen
     * holds a [TwoStepScreen.enrolment], as after [startTwoStep]: show its key ([twoStepKey]), then [confirmTwoStep] with
     * a code from it. Until it is confirmed, the old key stays in force.
     */
    suspend fun replaceTwoStepKey(screen: TwoStepScreen, code: String, password: String): TwoStepResult
}

/** Quick unlock on this device, for the account that is open ([AccountSnapshot.quickUnlock]). */
class QuickUnlockSetting internal constructor(
    val state: QuickUnlockState,
    /** Offer it now, as a card: it can be turned on, is not on, and the person has not put it off. */
    val offerNow: Boolean,
    /**
     * Ask now, once, in front of the vault: right after the vault's first opening on this device for this account, while
     * it can be turned on and is off. An app that never asks in front leaves the offer as it was.
     */
    val askInFront: Boolean = false,
)

enum class QuickUnlockState {
    /** This build has no platform key, or the device has no strong biometric enrolled (a passcode does not count). */
    UNAVAILABLE,

    /** The server's policy forbids keys at rest on devices, or this device has not seen its policy for 7 days. */
    NOT_ALLOWED,

    /** It can be turned on. */
    OFF,
    ON,
}

/** What turning quick unlock on came to. */
enum class QuickEnrolResult(override val trouble: Trouble? = null, override val sentence: CopyKey? = null) : IntentResult {
    DONE,

    /** The person cancelled the prompt: nothing was sealed. */
    CANCELLED,

    /** No strong biometric, no platform key, or the policy forbids it: [QuickUnlockSetting.state] says which. */
    NOT_AVAILABLE,
    STALE(Trouble.STALE),
    UNREACHABLE(Trouble.UNREACHABLE),
    RATE_LIMITED(Trouble.RATE_LIMITED),
    UPDATE_REQUIRED(Trouble.UPDATE_REQUIRED),
    FAILED(Trouble.FAILED),
    ;

    override val done: Boolean get() = this == DONE
}

/**
 * The client policy the session's server last declared (spec 03 §1.1), as this device applies it: clamped to the
 * client's own bounds, so a server can make a window shorter but never longer (B1-1). Read-only. Until the policy has
 * been read on this device ([known] false) the times are the defaults ([DEFAULT_AUTO_LOCK_SECONDS],
 * [DEFAULT_CLIPBOARD_CLEAR_SECONDS]), not the ceilings, and keys at rest count as forbidden. A policy kept from an earlier
 * session ([known] true) is used until a new one is read: at every opening of the vault.
 */
class ServerPolicy internal constructor(
    /** The policy was read from the server. */
    val known: Boolean,
    /** Lock after this many idle seconds ([AppApi.lock] is the app's to call). */
    val autoLockSeconds: Int,
    /** Clear a copied secret from the clipboard after this many seconds. */
    val clipboardClearSeconds: Int,
    /** The server permits key material at rest on this device (an offline copy, quick unlock). */
    val offlineCacheAllowed: Boolean,
    /** The server's own limit for one attachment, in bytes; 0 when not known. */
    val attachmentMaxBytes: Long,
    /** The server's own limit for all attachments of one item, in bytes; 0 when not known. */
    val itemAttachmentsMaxBytes: Long,
    /**
     * On a phone whose autofill catches logins, while the server's policy forbids keeping data on it: logins andvari
     * catches are kept sealed on the phone until the person answers them. Show it with the
     * policy in Settings while it is not null. Additive.
     */
    val capturesKeptLine: CopyLine? = null,
) {
    companion object {
        /** The auto-lock before any policy was read on this device: 5 minutes. */
        const val DEFAULT_AUTO_LOCK_SECONDS: Int = 300

        /** The clipboard clear before any policy was read on this device: 30 seconds. */
        const val DEFAULT_CLIPBOARD_CLEAR_SECONDS: Int = 30
    }
}

/** Settings › Two-step sign-in (`GET /account/totp`). */
class TwoStepScreen internal constructor(
    /** It is on: every sign-in asks for a code. */
    val enabled: Boolean,
    /** A turn-on in progress: the key is shown and the first code is awaited. Null otherwise. */
    val enrolment: TwoStepEnrolment?,
)

/** A two-step enrolment awaiting its first code (`POST /account/totp/setup` answered; pending until confirmed). */
class TwoStepEnrolment internal constructor()

/** The authenticator app's key ([AccountSettingsApi.twoStepKey]): a secret, never in a snapshot. */
class TwoStepKey internal constructor(
    /** The key in base32, for typing by hand. */
    val secret: String,
    /** The `otpauth://` URI, for a QR code. */
    val uri: String,
)

/** Two-step sign-in in Settings (spec 03 rows 14 to 16). */
enum class TwoStepResult(override val trouble: Trouble? = null, override val sentence: CopyKey? = null) : IntentResult {
    DONE,

    /** As [ProofResult.KEYS_NOT_KNOWN_HERE]: never a wrong password while the session knows it. Additive. */
    KEYS_NOT_KNOWN_HERE(sentence = CopyKey.KEYS_NOT_KNOWN_HERE),

    /** As [ProofResult.PROOF_REFUSED]: the server refused a proof this device made; never a wrong password. Additive. */
    PROOF_REFUSED(sentence = CopyKey.SERVER_REFUSED_PROOF),

    /** `403 reauth_failed`: the master password is wrong. Never shown as an expired session (S3-K1). */
    WRONG_PASSWORD,

    /** `400 bad_totp_code`: the code is wrong or was used already; a code is single-use, so wait for the next one. */
    WRONG_CODE,

    /** `400 no_pending_totp` or `400 totp_not_enrolled`: the server's state moved on; the screen now shows what it is. */
    NOT_PENDING,

    /**
     * [AccountSettingsApi.turnOffTwoStep], the call that takes a code alone: turning two-step sign-in off needs the master
     * password as well since 2026-11-16. Nothing was sent. Additive.
     */
    PASSWORD_NEEDED(sentence = CopyKey.TWO_STEP_PASSWORD_NEEDED),

    /**
     * `429` on turning two-step sign-in off or replacing its key: too many wrong passwords, or too many wrong codes, on
     * this account; wait ([AppApi.retryAfterSeconds]) and try again. Nothing was looked at. Additive.
     */
    TOO_MANY_TRIES(sentence = CopyKey.TWO_STEP_TOO_MANY_TRIES),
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

/** `PUT /account/password`. */
enum class PasswordChangeResult(override val trouble: Trouble? = null, override val sentence: CopyKey? = null) : IntentResult {
    DONE,

    /** As [ProofResult.KEYS_NOT_KNOWN_HERE]: never a wrong password while the session knows it. Additive. */
    KEYS_NOT_KNOWN_HERE(sentence = CopyKey.KEYS_NOT_KNOWN_HERE),

    /** As [ProofResult.PROOF_REFUSED]: the server refused a proof this device made; never a wrong password. Additive. */
    PROOF_REFUSED(sentence = CopyKey.SERVER_REFUSED_PROOF),

    /** `403 reauth_failed`: the current password is wrong. Never shown as an expired session (S3-K1). */
    WRONG_PASSWORD,

    /** The new password is below the master-password floor. Nothing was sent. */
    WEAK_PASSWORD,

    /** `401 credential_changed`: a recovery or another device changed it meanwhile. */
    CHANGED_ELSEWHERE,

    /**
     * The new password IS in force at the server (other devices and sign-ins take it), but this device's copy could
     * not be wrapped again under it: HERE the previous password still opens the copy. Say so; never offer "try again"
     * (the current password is the new one now). The lock screen says it too ([LockedScreen.previousPasswordOpensCopy])
     * until a later change, a recovery or a sign-in wraps the copy again.
     */
    CHANGED_PREVIOUS_OPENS_HERE,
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

/** `POST /account/delete` (the engine's `DeletionOutcome`). */
enum class DeletionResult(override val trouble: Trouble? = null, override val sentence: CopyKey? = null) : IntentResult {
    /** Deleted. This device's state for the account is wiped, and the app is back at the first screen. */
    DONE,

    /** The typed address is not the account's. */
    EMAIL_MISMATCH,
    WRONG_PASSWORD,

    /** As [ProofResult.KEYS_NOT_KNOWN_HERE]: never a wrong password while the session knows it. Additive. */
    KEYS_NOT_KNOWN_HERE(sentence = CopyKey.KEYS_NOT_KNOWN_HERE),

    /** As [ProofResult.PROOF_REFUSED]: the server refused a proof this device made; never a wrong password. Additive. */
    PROOF_REFUSED(sentence = CopyKey.SERVER_REFUSED_PROOF),

    /** The account has two-step sign-in and no code was sent: ask for it. */
    CODE_NEEDED,
    WRONG_CODE,

    /** `409 account_delete_blocked`: the plan now lists what stands in the way. */
    BLOCKED,

    /** The vaults' histories kept moving while the leaves were built, and the retries ran out. Nothing was deleted: try again. */
    STILL_CHANGING,

    /** A shared vault's unverified head is dated more than a day ahead: nothing was signed (FS-R7). */
    FAR_FUTURE(sentence = CopyKey.DELETION_FAR_FUTURE),
    CLOCK_AHEAD(sentence = CopyKey.CLOCK_AHEAD),

    /** `401 credential_changed`. */
    CHANGED_ELSEWHERE,

    /**
     * No answer that says what happened: [DeletionScreen.outcomeUnknown]. Where the page went meanwhile (a lock, the
     * server's end), this is also the answer to a refusal that does not prove that nothing was deleted.
     */
    OUTCOME_UNKNOWN,

    /**
     * This try deleted nothing. The page has changed since the person opened it (other vaults or counts) and shows what
     * holds now. Or it went meanwhile (a lock, the server's end), and nothing was sent or the server's answer proves that
     * nothing was deleted.
     */
    STALE(Trouble.STALE, CopyKey.DELETION_PAGE_CHANGED),
    UNREACHABLE(Trouble.UNREACHABLE, CopyKey.DELETION_NOTHING_DELETED),
    RATE_LIMITED(Trouble.RATE_LIMITED),
    UPDATE_REQUIRED(Trouble.UPDATE_REQUIRED),
    FAILED(Trouble.FAILED),

    /** [Trouble.SERVER_STOPPED]: this device's copy is stopped, and nothing was sent. Additive. */
    SERVER_STOPPED(Trouble.SERVER_STOPPED, CopyKey.RESTORED_NOT_ASKED),

    /**
     * A deletion the person confirmed is still under way: this press sent nothing and changed nothing, and that deletion
     * goes on. An app says nothing for it, since the page already shows that deletion under way. Additive.
     */
    UNDER_WAY,
    ;

    override val done: Boolean get() = this == DONE
}
