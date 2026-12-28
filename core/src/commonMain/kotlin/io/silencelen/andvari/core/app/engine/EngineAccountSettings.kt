package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.DeletionBlockerKind
import io.silencelen.andvari.core.app.DeletionBlockerRow
import io.silencelen.andvari.core.app.DeletionPlan
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.PasswordChangeResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.account.WireAccountSettings
import io.silencelen.andvari.core.client.deletion.DeletionOutcome
import io.silencelen.andvari.core.client.deletion.DeletionPreview
import io.silencelen.andvari.core.client.deletion.WireAccountDeletion
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.model.wire.DeleteBlockerKind
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.launch

/**
 * Settings › Change master password (spec 03 §3 `PUT /account/password`) on the engine. The change goes through the
 * engine's one re-authentication path to the session's own server ([WireAccountSettings.change]); the account's key
 * does not change, so the kit and any operator recovery stay valid and no new kit is due (§10 asks one only after a
 * recovery or a followed move). Once the server answered, this device keeps the very wrap the server took, under the
 * new password ([io.silencelen.andvari.core.client.session.SessionKeeper.passwordChangedTo]), so the old one no longer
 * opens it here.
 */
internal class EngineAccountSettings(private val app: EngineAppApi) {
    private fun unlocked() = app.phase == AppPhase.UNLOCKED && app.keeper.established != null && app.vault?.signedOutByServer != true

    private fun settings(): WireAccountSettings? {
        val est = app.keeper.established ?: return null
        val pin = app.trust.pinFor(est.origin) ?: return null
        val reauth = app.keeper.reauth() ?: return null
        return WireAccountSettings(est.origin, est.emailNorm, pin.card0Hash, est.account, app.clientFor(est.origin), app.crypto, reauth, changeCost(est.origin), thisDevice = est.deviceId)
    }

    /**
     * The KDF cost a new master password is derived at: the account's present
     * cost, raised to the policy's when the policy is a legitimate upgrade within the fence
     * ([io.silencelen.andvari.core.client.KdfUpgrade.shouldUpgrade]), and never lower than the account already had.
     */
    private fun changeCost(origin: String): io.silencelen.andvari.core.crypto.KdfParams {
        val account = app.keeper.accountKdfParams() ?: io.silencelen.andvari.core.crypto.KdfParams.DEFAULT
        val policy = app.policies.get(origin)?.kdfParams ?: return account
        return if (io.silencelen.andvari.core.client.KdfUpgrade.shouldUpgrade(account, policy)) policy else account
    }

    suspend fun changeMasterPassword(current: String, replacement: String): PasswordChangeResult {
        if (!unlocked()) return PasswordChangeResult.STALE
        if (current.isEmpty()) return PasswordChangeResult.WRONG_PASSWORD
        val est = app.keeper.established ?: return PasswordChangeResult.STALE
        // A change sent earlier whose answer never came is settled first, against what the
        // server holds now (the read an opening makes), so that no second change replaces its pending wrap. When the
        // server cannot say yet, nothing is sent.
        if (app.keeper.hasPendingWrap(est.userId)) {
            app.working { app.readAccountKeys(est.origin, est.userId) }
            if (!unlocked() || app.keeper.established !== est) return PasswordChangeResult.STALE
            if (app.keeper.hasPendingWrap(est.userId)) return PasswordChangeResult.UNREACHABLE
        }
        val s = settings() ?: return PasswordChangeResult.STALE
        // No key is held here: the new wrap is sealed inside the change, before its
        // re-authentication, and this device keeps that same wrap once the server took it, so no key and no KDF is
        // needed after the answer. The current password is proven on this device first (spec 01 §7): a wrong one sends
        // nothing. The new wrap is kept as pending before the request goes, so a lost answer never leaves
        // the person locked out.
        var sent: String? = null
        val r = try {
            app.working {
                s.changeWrap(current.toCharArray(), replacement.toCharArray()) { w ->
                    sent = w.wrappedUvk
                    app.keeper.passwordChangePending(est.userId, w.kdfSalt, w.kdfParams, w.wrappedUvk)
                }
            }
        } catch (e: KeysGoneException) {
            // A lock before the request went (the seal refused, or the guard's check after the proof): nothing was sent
            // and no pending wrap was kept; the password is unchanged everywhere.
            return PasswordChangeResult.STALE
        }
        // A recovery kit kept on this device is sealed under the account's vault key, which a password change keeps: a
        // copy of that record would still open with the old password. So it goes at once, with any kit on show, once the
        // change was taken or may have been.
        if (r is Reauthed.Done || r == Reauthed.Unknown) app.kitFlow.drop()
        when (r) {
            is Reauthed.Done -> {
                // The server's password is the new one now, whatever happens next (a lock that came while the answer was
                // on its way included): this device keeps the very wrap the server took. When the kept session is no
                // longer this account's, nothing is kept and the person is told the previous password still opens this
                // device's copy.
                val followed = app.keeper.passwordChangedTo(est.userId, r.value.kdfSalt, r.value.kdfParams, r.value.wrappedUvk)
                app.publish()
                if (!followed) return PasswordChangeResult.CHANGED_PREVIOUS_OPENS_HERE
            }
            // No answer: the change may have landed. The pending wrap stays, and the next opening settles it.
            Reauthed.Unknown -> app.publish()
            // The server answered that it was not made (or nothing was sent): this request's pending wrap goes, no other.
            else -> sent?.let { app.keeper.passwordChangeNotTaken(est.userId, it) }
        }
        return result(r)
    }

    // ---- Settings › Delete account (§3.11, the account-deletion design of 2026-11-10) ----

    private var deletionOpen = false

    /** The server's plan on show ([plan]) and the preview it was made from ([from]), whose vaults a yes to the page stands for. */
    private class Planned(val from: DeletionPreview, val plan: DeletionPlan) {
        /** Every vault the page names: those that go, those the account leaves, and those that stand in the way. */
        val named: Set<String> = (from.deletedVaults + from.leftVaults + from.blockers.mapNotNull { it.vaultId }).toSet()
    }

    private var planned: Planned? = null
    private var retrying = false
    private var shown: DeletionScreen? = null

    /**
     * A Delete account is out, from its start (before the wait for the policy's wipe) to its own end. While it stands, a
     * second Delete account is refused at once and leaves the first one's hold alone; opening the screen and Check are
     * refused too. Only [deleteAccount]'s own `finally` clears it, never [ended]: a lock while the request is out must not
     * let a second yes take a second hold. Intents run on the engine's main, as for the screen's other fields.
     */
    private var deleting = false

    /** Moves on at the start of each Delete account, so a preview asked before it is not applied after it. */
    private var deletionsBegun = 0

    /** A Delete account is out now ([deleting]): read by an answer of the server that must not settle what it decides. */
    internal val deletionUnderWay: Boolean get() = deleting

    /** How many Delete accounts began in this run of the app ([deletionsBegun]): read before a request and after it. */
    internal val deletionsBegunSoFar: Int get() = deletionsBegun

    /**
     * "We cannot tell yet whether the account was deleted": kept durably for the kept
     * session's origin and account, so a lock, a restart or a session the server ends (the likely sign that the deletion
     * landed) does not drop it. Only a server's answer settles it: a preview that answers (the account is there), the
     * account's keys read at an opening, a refusal by the server at a later attempt (where the screen went meanwhile, only
     * one that proves that nothing was deleted), or the deletion's own `200`; and the account's own end (sign-out, "Forget
     * this server", the deletion) clears it.
     */
    private var outcomeUnknown: Boolean
        get() = app.keeper.session?.let { deletionOutcomeUnknown(it.origin, it.userId) } == true
        set(value) {
            val kept = app.keeper.session ?: return
            setDeletionOutcomeUnknown(kept.origin, kept.userId, value)
        }

    internal fun deletionOutcomeUnknown(origin: String, userId: String): Boolean = app.engine.state.get("$OUTCOME_UNKNOWN_KEY$origin|$userId") != null

    // The accounts whose deletion the server answered in this run of the app, by canonical address, in memory only: no key
    // of theirs is published again here, even where this device's mark of the deletion ([DELETION_KEY], which
    // [finishWaits] reads) could not be written.
    private val answeredLock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val answeredDeleted = HashSet<Pair<String, String>>()

    /** The server answered, in this run of the app, that [userId]'s account at [origin] is deleted ([answeredDeleted]). */
    internal fun deletedHere(origin: String, userId: String): Boolean {
        val key = io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(origin) to userId
        return kotlinx.atomicfu.locks.synchronized(answeredLock) { key in answeredDeleted }
    }

    // The accounts whose deletion has an outcome not known in this run of the app, by canonical address, in memory only,
    // under [answeredLock]: no key of theirs is published here until a server's answer settles it, also where the durable
    // mark ([OUTCOME_UNKNOWN_KEY]) could not be written, or none was due (a throw or a cancel after the request may have
    // gone). A restart forgets it.
    private val undecided = HashSet<Pair<String, String>>()

    /** The outcome of [userId]'s deletion at [origin] is not known in this run of the app ([undecided]). */
    internal fun undecided(origin: String, userId: String): Boolean {
        val key = io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(origin) to userId
        return kotlinx.atomicfu.locks.synchronized(answeredLock) { key in undecided }
    }

    private fun markUndecided(origin: String, userId: String, unknown: Boolean) {
        val key = io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(origin) to userId
        kotlinx.atomicfu.locks.synchronized(answeredLock) { if (unknown) undecided.add(key) else undecided.remove(key) }
    }

    /**
     * At a start: a mark of a deletion of unknown outcome whose key names no account ([outcomeUnknownOf] null) is removed.
     * Nothing reads it as any account's, and it would hold the sweep back for good. A removal the store refuses leaves it,
     * and the sweep's diagnostic line names it.
     */
    internal fun dropOutcomeMarksNamingNoAccount() {
        val st = app.engine.state
        val keys = try { st.keys() } catch (e: Exception) { null } ?: return
        for (k in keys) if (k.startsWith(OUTCOME_UNKNOWN_KEY) && outcomeUnknownOf(k) == null) {
            try { st.set(k, null) } catch (e: Exception) { return }
        }
    }

    internal fun setDeletionOutcomeUnknown(origin: String, userId: String, unknown: Boolean) {
        val key = "$OUTCOME_UNKNOWN_KEY$origin|$userId"
        try {
            if ((app.engine.state.get(key) != null) == unknown) return
            app.engine.state.set(key, if (unknown) "1" else null)
        } finally {
            // In memory too, whatever the store did: where the durable mark could not be written, an outcome not known
            // still bars the key in this run of the app.
            markUndecided(origin, userId, unknown)
        }
    }

    /** Moves on at every lock and end, and at every opening of the screen, so a late answer is not applied. */
    private var generation = 0

    /** The vault closed (a lock, an end): the screen closes. A request in flight is not cancelled; its answer is dropped. */
    fun ended() {
        deletionOpen = false
        planned = null
        retrying = false
        // An unknown outcome is not dropped here: it is kept durably until a server's answer settles it.
        shown = null
        generation++
    }

    fun deletionScreen(): DeletionScreen? = screenAndCounted()?.first

    /**
     * The ids a deletion's question counted (null: this device cannot tell): of the caught logins ([caught]) and of the
     * passkeys the AutoFill extension made that wait ([passkeys]); and the former addresses of the account's server
     * that those counts read ([former]).
     */
    private class Counted(val caught: Set<String>?, val passkeys: Set<String>?, val former: List<String>)

    /**
     * The question as it stands now, and the ids its counts read: of the caught logins and of the waiting passkeys. A yes
     * to it keeps those ids as what it counted ([DeletionMark.counted], [DeletionMark.countedPasskeys]).
     */
    private fun screenAndCounted(): Pair<DeletionScreen, Counted>? {
        if (!deletionOpen || !unlocked()) return null
        val email = app.accountEmail ?: app.keeper.established?.emailNorm ?: return null
        // What the deletion removes from this device, counted now (and so again at the confirm, which needs this very screen).
        val plan = planned?.plan
        val (unsent, vaultsLost, waiting) = app.endCounts(planned?.named)
        val held = vaultsLost?.size
        // The account the deletion takes, and the logins autofill caught for it: at its server and at the former addresses
        // its drop takes too. Other entries than those counted make a new screen, also where there are fewer, or as many.
        // This device cannot tell where the deletion's mark cannot keep one of their ids
        // ([io.silencelen.andvari.core.app.SaveQueue.validId]).
        val account = app.keeper.established
        val former = account?.let { app.formerAddresses(it.origin, it.userId) }.orEmpty()
        val caughtThere = app.stores.caughtEntries(account?.origin, account?.userId, former)
            ?.takeIf { found -> found.keys.all { io.silencelen.andvari.core.app.SaveQueue.validId(it) } }
        val ids = caughtThere?.keys
        val caught = ids?.size
        // The passkeys the AutoFill extension made for the account that wait, the only copy of their private half, which go
        // with it: read by their outsides at its server and at the same former addresses, by the one reader the deletion's
        // removal uses ([io.silencelen.andvari.core.app.content.ContentStores.passkeyIds]). Their ids are what the yes
        // counts. This device cannot tell (null), and none goes, where the store cannot be read, where entries wait and no
        // account is named, or where the deletion's mark cannot keep one of the ids
        // ([io.silencelen.andvari.core.app.SaveQueue.validId]). Other entries than those counted make a new screen too.
        val passkeysThere = app.stores.passkeyEntries(account?.origin, account?.userId, former)
            ?.takeIf { found -> found.keys.all { io.silencelen.andvari.core.app.SaveQueue.validId(it) } }
        val passkeyIds = passkeysThere?.keys
        val passkeys = passkeyIds?.size
        // What the yes covers: these very entries, vaults and changes, and no others at the same numbers.
        val counted = io.silencelen.andvari.core.app.CountedEntries(caughtThere, passkeysThere, vaultsLost, waiting)
        // What the notes the deletion takes still have to tell, by kind only: every note at its server where it forgets the
        // server too, the note of the vault open here included. A change makes a new screen, so the older one's confirm is
        // STALE.
        val untold = account?.let { app.untoldAtDeletion(it.origin, it.userId, it.emailNorm, former) }.orEmpty()
        val s = shown
        if (s != null && s.email == email && s.plan === plan && s.retrying == retrying && s.outcomeUnknown == outcomeUnknown &&
            s.unsentChanges == unsent && s.counted.sameAs(counted) && s.untold == untold
        ) return s to Counted(ids, passkeyIds, former)
        val made = DeletionScreen(email, plan, retrying, outcomeUnknown, unsent, held, account?.origin, account?.userId, caught, former, queuedPasskeys = passkeys, untold = untold, counted = counted)
        shown = made
        return made to Counted(ids, passkeyIds, former)
    }

    private fun deletion(): WireAccountDeletion? {
        val est = app.keeper.established ?: return null
        val v = app.vault?.takeIf { !it.closed } ?: return null
        val reauth = app.keeper.reauth() ?: return null
        return WireAccountDeletion(est.userId, est.emailNorm, est.account.signing, app.clientFor(est.origin), app.crypto, reauth, v.logs, app.engine.clock) {}
    }

    /** The preview as a plan, the vaults by the names this device can read (the personal vault as "Personal"). */
    private fun planOf(p: DeletionPreview): DeletionPlan {
        val est = app.keeper.established
        val rows = app.snapshot.account?.vaults.orEmpty().associateBy { it.vaultId }
        fun name(id: String): String = if (id == est?.account?.personalVaultId) PERSONAL else rows[id]?.name.orEmpty()
        return DeletionPlan(
            deletedVaults = p.deletedVaults.map(::name),
            leftVaults = p.leftVaults.map(::name),
            blockers = p.blockers.map { b ->
                when (b.kind) {
                    DeleteBlockerKind.SHARED_VAULT -> DeletionBlockerRow(DeletionBlockerKind.SHARED_VAULT_WITH_OTHERS, b.vaultId?.let { rows[it]?.name }, b.others)
                    DeleteBlockerKind.OPERATOR -> DeletionBlockerRow(DeletionBlockerKind.OPERATOR_ACCOUNT, null, b.others)
                    else -> DeletionBlockerRow(DeletionBlockerKind.NOT_KNOWN, null, b.others)
                }
            },
            codeNeeded = p.totpRequired,
        )
    }

    /**
     * The page stands on [p] from now on. Where this device still keeps a shared vault that [p] names nowhere, the page
     * counts it with those under "Recently removed" ([EngineAppApi.endCounts]), and this starts the sync that puts it there.
     */
    private fun plan(p: DeletionPreview) {
        val now = Planned(p, planOf(p))
        planned = now
        val v = app.vault?.takeIf { !it.closed } ?: return
        if (app.lostSinceTheSync(v, now.named)?.isNotEmpty() == true) v.afterLogAction()
    }

    suspend fun openDeletion(): PlainResult {
        // Not while a Delete account is out, and not applied once one began: a preview asked before its request landed
        // would settle an outcome that request decides.
        if (!unlocked() || deleting) return PlainResult.STALE
        val d = deletion() ?: return PlainResult.STALE
        ended()
        deletionOpen = true
        val g = generation
        val begun = deletionsBegun
        app.publish()
        val p = app.working { d.preview() }
        if (g != generation || !unlocked() || begun != deletionsBegun) return PlainResult.STALE
        // The screen stays open without a plan: nothing is offered until the server answered.
        if (p == null) return PlainResult.UNREACHABLE
        // The preview answers only while the account exists: an unknown outcome kept from before is settled.
        outcomeUnknown = false
        plan(p)
        app.publish()
        return PlainResult.DONE
    }

    fun closeDeletion() {
        if (!deletionOpen) return
        ended()
        app.publish()
    }

    /**
     * Read the preview again for the screen on show, after a refusal that changes what the page says. The answer is [said].
     * Where the account can be deleted by that preview, and with other vaults than the page [named], it is STALE instead: the
     * question changed.
     */
    private suspend fun replan(d: WireAccountDeletion, g: Int, named: DeletionPreview, said: DeletionResult): DeletionResult {
        val p = d.preview() ?: return said
        if (g != generation || !deletionOpen) return said
        plan(p)
        return if (p.canProceed && !p.sameVaultsAs(named)) DeletionResult.STALE else said
    }

    suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
        // A second yes while one is out (a second press before the screen redrew) is refused at once, before the wait
        // below: it takes no hold and gives none back, so the first one's hold stands until the first one ends.
        if (deleting) return DeletionResult.UNDER_WAY
        deleting = true
        deletionsBegun++
        try {
            // A run of the policy's wipe under way is waited for first: what it changes, and any write while it runs, is
            // counted again below, once the lock is free (a count that changed hands a new screen, and this one is STALE).
            // The wait counts as the app's work, so the page shows the deletion under way meanwhile, as
            // [DeletionResult.UNDER_WAY] says.
            if (app.policyWipe.lock.held) app.working { app.policyWipe.lock.idle() }
            // The account's published key is held back before the count below, until the server answers: a login autofill
            // catches, or a passkey it makes, is refused before its site meanwhile, so nothing is sealed to an account that
            // may be gone, and a site never gets a passkey this device cannot keep; the count then reads all that came before.
            // The key is given back only where nothing was sent or the answer proves this request did nothing ([keyGoesBack]),
            // and only while the account kept here is still that one. Any other answer, a throw or a cancel keeps it back in
            // this run of the app ([undecided]), and after a restart too where the mark of an outcome not known was written
            // ([io.silencelen.andvari.core.app.content.ContentStores.keyBarred]), until a server's answer settles it; a
            // deletion removes it. The cost: a cancel before the request went (the screen left during the re-authentication)
            // keeps autofill's saving off for the account until the server next answers that it is there (when its vault or
            // this screen opens, for example), an end, or a restart.
            val account = app.keeper.established?.let { it.origin to it.userId }
            val keyHold = account?.let { (o, u) -> app.stores.holdKey(o, u, app.formerAddresses(o, u)) }
            var saidDeleted = false
            var there = false
            try {
                return deleteAccountHeld(screen, typedEmail, password, code, { saidDeleted = true }) { there = true }
            } finally {
                if (account != null && keyHold != null) {
                    val (o, u) = account
                    val giveBack = there && !saidDeleted
                    try {
                        // Not given back and not deleted: the outcome is not known, so the key stays back in this run of
                        // the app, also where its durable mark could not be written.
                        if (!giveBack && !saidDeleted) markUndecided(o, u, true)
                    } finally {
                        // Once the server has said the account is deleted, its key is never given back, even where forgetting
                        // the account here failed part way and the session kept is still that account's.
                        val same = giveBack && app.keeper.session?.let { it.origin == o && it.userId == u } == true
                        app.stores.releaseKey(keyHold, publishAgain = same)
                    }
                }
            }
        } finally {
            deleting = false
        }
    }

    /**
     * Whether [o] proves that the deletion's request did nothing, so the account's key may go back. That is so where the
     * server's code says that the account is there (`account_delete_blocked`, `account_delete_log_stale`,
     * `account_delete_vaults_changed`, `at_ahead`, `totp_code_required`, `bad_totp_code`, `confirm_email_mismatch`), and
     * where this device decided before the request was sent. Every other refusal (`401`, `403`, `404`, `410`, `426`,
     * `429`, the refused proof, a code this build does not know), no answer and a deletion keep it back: a request the
     * transport sent again after a copy that deleted, or one sent after another device deleted the account, is refused so
     * too.
     *
     * A preview that got no good answer, a `401` included, gives the key back ([DeletionOutcome.Unreachable]): no request
     * went after it, and one before it was refused with `account_delete_log_stale` or `account_delete_vaults_changed`,
     * which delete nothing. So the key goes back even where that `401` means that another device deleted the account.
     * Where the outcome of an earlier deletion from this device is not known, that one's bar still holds the key
     * ([io.silencelen.andvari.core.app.content.ContentStores.keyBarred]).
     *
     * `bad_leaves` keeps the key back, also where this device refused before the send because the account would leave more
     * than [WireAccountDeletion.MAX_LEAVES] vaults: the server answers with the same code, and the two can't be told apart
     * here. The cost for such an account: autofill saves nothing for it until the server next answers that it is there
     * (when its vault or this screen opens, for example), an end, or a restart. Each save refused meanwhile is told.
     */
    private fun keyGoesBack(o: DeletionOutcome): Boolean = when (o) {
        // The server's codes for an account that is there, and their twins decided here before the send (the preview's
        // blockers or its code asked, the typed address).
        is DeletionOutcome.Blocked, is DeletionOutcome.LogStale, DeletionOutcome.ClockAhead, DeletionOutcome.TotpNeeded,
        DeletionOutcome.BadTotp, DeletionOutcome.EmailMismatch -> true
        // A preview that answered: the account is there, and the request was not sent or was refused.
        is DeletionOutcome.VaultsChanged -> true
        // Decided on this device before the deletion was sent: at most its preview was read.
        DeletionOutcome.WrongPassword, DeletionOutcome.ReauthRefused, DeletionOutcome.Unreachable, DeletionOutcome.FutureHead -> true
        // The deletion's own refusal of a preview it cannot sign after, before the send; the server never sends this code.
        is DeletionOutcome.Refused -> o.code == "bad_preview"
        DeletionOutcome.Unknown, is DeletionOutcome.Deleted -> false
    }

    private suspend fun deleteAccountHeld(
        screen: DeletionScreen,
        typedEmail: String,
        password: String,
        code: String?,
        serverSaidDeleted: () -> Unit,
        accountThere: () -> Unit,
    ): DeletionResult {
        // Nothing is sent on these returns, so the key may go back.
        fun unsent(r: DeletionResult): DeletionResult {
            accountThere()
            return r
        }
        // The re-count right before the server call: a count that changed since the question was drawn (a login caught or
        // gone, a queue that cannot be read now) makes a new screen, which is put again; nothing is sent. The ids this
        // count read are what the yes counted.
        val now = screenAndCounted()
        if (!unlocked() || now == null) return unsent(DeletionResult.STALE)
        if (now.first !== screen) {
            app.publish()
            return unsent(DeletionResult.STALE)
        }
        val counted = now.second
        // The vaults that this very screen named. A screen with no plan named none.
        val named = planned?.from ?: DeletionPreview(emptyList(), emptyList(), emptyList(), 0, false)
        val d = deletion() ?: return unsent(DeletionResult.STALE)
        val est = app.keeper.established ?: return unsent(DeletionResult.STALE)
        if (password.isEmpty()) return unsent(DeletionResult.WRONG_PASSWORD)
        val g = generation
        var outcome: DeletionOutcome = DeletionOutcome.Unreachable
        var rounds = 0
        app.working {
            while (true) {
                // The engine wipes the password it is handed: each round has its own copy.
                outcome = try {
                    d.delete(typedEmail, password.toCharArray(), code?.trim()?.ifEmpty { null }, named)
                } catch (e: KeysGoneException) {
                    // A lock before the request went: nothing was sent; the closed screen drops the answer.
                    DeletionOutcome.ReauthRefused
                }
                if (outcome !is DeletionOutcome.LogStale || ++rounds >= STALE_ROUNDS || g != generation) break
                // `409 account_delete_log_stale`: a vault's history moved; the engine fetches the heads again.
                retrying = true
                app.publish()
            }
            retrying = false
        }
        val o = outcome
        // Before any write: an answer that proves this request did nothing gives the key back; any other keeps it back.
        if (keyGoesBack(o)) accountThere()
        if (o is DeletionOutcome.Deleted) {
            serverSaidDeleted()
            // The server deleted the account, so no sign-in of it is live there anymore: every entry in the sign-out's mark
            // that still names the account goes ([EngineAppApi.signOutMarksAllEnded]).
            app.signOutMarksAllEnded(est.origin, est.userId)
            val answered = io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(est.origin) to est.userId
            // The same account kept here now at another address (the person followed a move of its server while the
            // request was out): its key is held back at that address too in this run of the app, whatever happens below.
            val keptNow = app.keeper.session?.takeIf { it.userId == est.userId }?.let {
                io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(it.origin) to it.userId
            }
            kotlinx.atomicfu.locks.synchronized(answeredLock) { answeredDeleted += listOfNotNull(answered, keptNow) }
            // The server deleted the account: this device's state for it goes, whatever screen is on show now, as
            // long as the session kept is still that account's (the deletion's own `revoked` may have ended it).
            deleted(est.origin, est.userId, counted)
            return DeletionResult.DONE
        }
        // What the outcome says about "we cannot tell yet". An unknown outcome (one of the deletion's own requests got no
        // answer, or a fault of the server) sets it, whatever screen is on show now (a lock, the server's end).
        // These leave it as it was: a deletion not sent because of a typo in the address, a wrong password proven locally,
        // a gate's refusal, a preview with no good answer or a far-future head, and the server's answer that the address
        // does not match, the safer reading.
        // Every other refusal clears it while the screen stands, the server's refusal of the proof included. Such a refusal
        // does not always mean that the account is there: an earlier copy of the same request, or another device, may have
        // deleted it first. So the key goes back by a stricter rule ([keyGoesBack]). Where it does not, it is held back in
        // this run of the app only.
        // Where the screen went meanwhile (a lock, the server's end), that stricter rule decides here too: such a refusal
        // clears it where it proves that nothing was deleted, and sets it where it does not. The server ends the session of
        // an account that is deleted, so the screen may have gone for that very reason. Where the account is no longer kept
        // here at that address, no mark stays.
        val went = g != generation || !unlocked()
        val unproven = went && !keyGoesBack(o)
        val keptHere = app.keeper.session?.let { it.origin == est.origin && it.userId == est.userId } == true
        when (o) {
            DeletionOutcome.Unknown -> setDeletionOutcomeUnknown(est.origin, est.userId, true)
            DeletionOutcome.EmailMismatch, DeletionOutcome.WrongPassword, DeletionOutcome.ReauthRefused, DeletionOutcome.Unreachable,
            DeletionOutcome.FutureHead -> Unit
            is DeletionOutcome.Blocked, is DeletionOutcome.VaultsChanged, is DeletionOutcome.LogStale, DeletionOutcome.ClockAhead,
            DeletionOutcome.TotpNeeded, DeletionOutcome.BadTotp, is DeletionOutcome.Refused -> setDeletionOutcomeUnknown(est.origin, est.userId, unproven && keptHere)
            is DeletionOutcome.Deleted -> Unit
        }
        if (went) {
            // The screen on show now is drawn again: the lock screen, say, tells whether the outcome is known. STALE says
            // that this try deleted nothing, so it is the answer only where that is certain.
            app.publish()
            return if (unproven) DeletionResult.OUTCOME_UNKNOWN else DeletionResult.STALE
        }
        val r = when (o) {
            is DeletionOutcome.Deleted -> DeletionResult.DONE
            is DeletionOutcome.Blocked -> replan(d, g, named, DeletionResult.BLOCKED)
            // The page names the vaults of the preview that this answer brings, with no read of its own: one that got no
            // answer would leave the older names there.
            is DeletionOutcome.VaultsChanged -> (if (o.now.canProceed) DeletionResult.STALE else DeletionResult.BLOCKED).also { plan(o.now) }
            is DeletionOutcome.LogStale -> DeletionResult.STILL_CHANGING
            DeletionOutcome.FutureHead -> DeletionResult.FAR_FUTURE
            DeletionOutcome.ClockAhead -> DeletionResult.CLOCK_AHEAD
            DeletionOutcome.TotpNeeded -> replan(d, g, named, DeletionResult.CODE_NEEDED)
            DeletionOutcome.BadTotp -> DeletionResult.WRONG_CODE
            DeletionOutcome.WrongPassword -> DeletionResult.WRONG_PASSWORD
            DeletionOutcome.EmailMismatch -> DeletionResult.EMAIL_MISMATCH
            DeletionOutcome.Unknown -> DeletionResult.OUTCOME_UNKNOWN
            DeletionOutcome.Unreachable -> DeletionResult.UNREACHABLE
            DeletionOutcome.ReauthRefused -> DeletionResult.FAILED
            is DeletionOutcome.Refused -> {
                app.noteRetryAfter(o.retryAfterSeconds)
                when (o.code) {
                    WireErrors.RATE_LIMITED -> DeletionResult.RATE_LIMITED
                    WireErrors.UPGRADE_REQUIRED -> DeletionResult.UPDATE_REQUIRED
                    WireErrors.CREDENTIAL_CHANGED -> DeletionResult.CHANGED_ELSEWHERE
                    Reauthed.PROOF_REFUSED -> app.proofRefused(DeletionResult.KEYS_NOT_KNOWN_HERE, DeletionResult.PROOF_REFUSED)
                    else -> DeletionResult.FAILED
                }
            }
        }
        app.publish()
        return r
    }

    /**
     * After an unknown outcome: the preview answers only while the account exists, so an answer clears the state. No
     * answer says nothing. A session the server ended meanwhile (its `401`) cannot be told from another end of the
     * session (the operator, a password change elsewhere): the account stands as signed out by the server, its copy and
     * its identity record kept, and nothing here says it was deleted (the design's step 7).
     */
    suspend fun checkDeletion(screen: DeletionScreen): PlainResult {
        // Not while a Delete account is out, and not applied once one began (as at [openDeletion]).
        if (!unlocked() || deleting || deletionScreen() !== screen || !outcomeUnknown) return PlainResult.STALE
        val d = deletion() ?: return PlainResult.STALE
        val g = generation
        val begun = deletionsBegun
        val p = app.working { d.preview() }
        if (g != generation || !unlocked() || begun != deletionsBegun) return PlainResult.STALE
        if (p == null) return PlainResult.UNREACHABLE
        outcomeUnknown = false
        plan(p)
        app.publish()
        return PlainResult.DONE
    }

    /**
     * The account is deleted: the session is forgotten with its identity record, its copy goes (§4.4's own act), and this
     * device is as new for that server (nothing stays): everything "Forget this server" removes
     * goes too, the pin and the address with it.
     */
    private fun deleted(origin: String, userId: String, counted: Counted) {
        val kept = app.keeper.session
        // The same account kept here at the address that a followed move of its server took it to while the request was
        // out: the address the deletion was sent to is a former address of that one, and the deletion is finished at the
        // address the account is kept at now.
        val moved = kept != null && kept.userId == userId && kept.origin != origin && app.formerAddresses(kept.origin, userId).any {
            io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(it) == io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(origin)
        }
        if (kept == null || kept.userId != userId || (kept.origin != origin && !moved)) {
            // The server said that the account is deleted, and nothing of the deletion is finished here: no session is
            // kept, another account's is, or the same account is kept at an address that is neither the one the deletion
            // was sent to nor one its server moved to. Its key stays held back, also after a restart: at the address the
            // account is kept at now, and at the address the deletion was sent to. The first is written first, so that a
            // stop between the two writes never leaves the address the account is kept at unbarred after a restart. Each
            // mark holds in memory too where the store refuses to write it.
            try {
                if (kept != null && kept.userId == userId) setDeletionOutcomeUnknown(kept.origin, userId, true)
            } finally {
                setDeletionOutcomeUnknown(origin, userId, true)
            }
            return
        }
        // The address the account is kept at now: the one the deletion was sent to, or the one a followed move took it to.
        val at = kept.origin
        // Whether something at another server ties the account, read once, before anything of the deletion is removed (a
        // tie can run through this server's record of the address, which the keeper removes): it decides the identity
        // record and the records kept by the account's id alone, on both roads. Tied too where the sweep's own rule knows the
        // account apart from what this deletion removes (a copy held at another server, say): the two never disagree.
        val tied = app.keptElsewhere(userId, at, kept.emailNorm)
        // The first screen says it once (an added field, not a new FirstRunNotice): the address and the server as the pin
        // named it, read before the pin goes.
        // Nothing of another account at that server is taken with it unsaid (its copy, its device row, its trust records,
        // its address's record): where this device keeps any, only this account's records go, and the server stays known
        // (the line says so).
        val othersHeld = app.othersKnownAt(at, userId, kept.emailNorm)
        val said = app.labelFor(at)?.let {
            io.silencelen.andvari.core.app.AccountDeletedNotice(app.accountEmail ?: kept.emailNorm, it, serverForgotten = !othersHeld)
        }
        // The former addresses the yes's counts read. After a followed move, those of the address the account is kept at
        // now join them, the address the deletion was sent to among them, so that the finish reads every one.
        val former = if (at == origin) counted.former else (counted.former + app.formerAddresses(at, userId)).filter { it != at }.distinct()
        // The mark of a deletion begun, written before anything of it is removed: a stop at any later step is finished at
        // the next start ([settleDeletions]) by the same steps, with what was read here, the ids of the caught logins
        // and of the waiting passkeys the yes counted, and the former addresses above.
        val mark = DeletionMark(at, userId, kept.emailNorm, tied, othersHeld, app.keptMark(), counted.caught, countedPasskeys = counted.passkeys, former = former)
        setDeletionMarks(deletionMarks().filterNot { it.origin == at && it.userId == userId } + mark)
        finish(mark, said)
        app.publish()
    }

    /**
     * The steps of a deletion that [DeletionMark.origin] confirmed, after its mark: run once by the deletion itself ([said]:
     * the first screen's notice), and again at a start for a deletion a stop cut part-way ([settleDeletions]). Each step
     * changes nothing that is already done. A mark is finished only while nothing has been taken at its server that uses
     * what it would remove: a take there of the account, or of any account under its address, ends the mark before that
     * take writes anything ([takeEndsDeletions]), so a session of the account kept at that server now is the one the
     * deletion began with. Where that session's take is not the one the mark names (its at-rest mark was lost), nothing
     * tells it from a later take: nothing of the account goes, the mark alone. A session of the account kept at another
     * server, or of another account, decides nothing: the deletion finishes at its own server, and what is kept there and
     * by the account's id for that session stays (the tie, the sweep).
     */
    private fun finish(m: DeletionMark, said: io.silencelen.andvari.core.app.AccountDeletedNotice?) {
        val kept = app.keeper.session
        val here = kept != null && kept.origin == m.origin && kept.userId == m.userId
        if (takenAgain(m)) {
            setDeletionMarks(deletionMarks().filterNot { it.origin == m.origin && it.userId == m.userId })
            return
        }
        // As read when the deletion began; a read now can only add a tie (one that ran through a record already removed is
        // in the mark).
        val tied = m.tied || app.keptElsewhere(m.userId, m.origin, m.emailNorm)
        setDeletionOutcomeUnknown(m.origin, m.userId, false)
        // The server's name for a notice made here, read before the finish forgets the server.
        val label = app.labelFor(m.origin)
        val atStart = said == null && app.phase == AppPhase.STARTING
        // The deletion's steps complete whatever the vault's close threw; that throw is thrown on at their end.
        var fault: Throwable? = null
        app.afterClose({ fault }) {
            if (here) {
                app.kitFlow.drop()
                fault = app.endVaultCaught(null)
                app.keeper.forget(forgetIdentity = true, tied = tied)
            } else {
                // A stop came after the keeper's end of the session (or the account is kept at another server now): what
                // that end removes at this server is removed again, where it is left.
                app.keeper.forgetDeleted(m.origin, m.emailNorm, m.userId, tied)
            }
            // The logins caught for the account that its yes did not count: each is written into the mark before anything
            // removes it, so that it is said, also after a stop; then every login of the account goes. The road's own
            // drops below find nothing more of it.
            val late = lateCaught(m, remove = true)
            // The passkeys the AutoFill extension made for the account that wait, the only copy of their private half, go
            // with it (their sites keep a half this device can never use again): each by its id, at its server and at the
            // same former addresses, after the key went. Each one its yes did not count is written into the mark before
            // anything removes it, so that it is said, also after a stop ([latePasskeys]). Where the yes could not count
            // them, none goes. Where a read after that cannot tell, or still finds one, the notice says passkeys may still
            // be on this device.
            val (passkeysLate, passkeysLeft) = latePasskeys(m)
            // The copy goes as the deletion's own (the reason the content is told), then every other record of that
            // server, the mark that a kit was shown there among them ([EngineKit.SHOWN_KEY] is a record of its server). The
            // deletion the person confirmed is a stop's own end: a stopped copy goes too, also where a stop cut the deletion
            // and a start finishes it from its mark ([CopyRoad.StopEnd.afterConfirmedDeletion] says why it asks nothing).
            val road = CopyRoad.StopEnd.afterConfirmedDeletion(m)
            // The notice this deletion owes the person where something came late, or passkeys may be left: kept at rest in the
            // same write that removes the mark below, until the person closes it ([noticeClosed]).
            var owed: io.silencelen.andvari.core.app.AccountDeletedNotice? = null
            if (!atStart) {
                // The deletion's notice with the logins and the passkeys that came late and the passkeys that may be left;
                // where it had none, one is made for them.
                val notice = when {
                    said != null -> io.silencelen.andvari.core.app.AccountDeletedNotice(said.email, said.instance, said.serverForgotten, late, passkeysLeft, passkeysLate)
                    late != 0 || passkeysLate != 0 || passkeysLeft ->
                        io.silencelen.andvari.core.app.AccountDeletedNotice(m.emailNorm, label ?: nameGone(m.origin), !m.othersHeld, late, passkeysLeft, passkeysLate)
                    else -> null
                }
                if (late != 0 || passkeysLate != 0 || passkeysLeft) owed = notice
                fault = app.joinFaults(fault, app.sessionGoneCaught(CopyDeletion.ACCOUNT_DELETED, notice, road))
            } else {
                app.dropHeldBy(m.origin, m.userId, road)
                app.settleOwnEndsNow(m.origin to m.userId)
            }
            // The server confirmed the deletion. The entries that name the account are gone from the sign-out's mark
            // already, unless a stop came before that and this start finishes the deletion: then they go here
            // ([EngineAppApi.signOutMarksAllEnded]).
            app.signOutMarksAllEnded(m.origin, m.userId)
            // Another account this device keeps at that server keeps the server known: as read when the deletion began, and
            // as it is now (one taken there since a stop is not forgotten with the server).
            val others = m.othersHeld || app.othersKnownAt(m.origin, m.userId, m.emailNorm) ||
                app.keeper.session?.let { it.origin == m.origin && it.userId != m.userId } == true
            if (others) app.dropDeletedAccountOnly(m.origin, m.emailNorm, m.userId, tied)
            // The deletion forgets its server too; it is not the person's "Forget this server": a stopped copy there stays.
            else app.instancePart.forgetOrigin(m.origin, listOf(m.userId), if (tied) listOf(m.userId) else emptyList(), CopyRoad.Other(CopyDeletion.FORGOT_SERVER))
            // A deletion a start finishes says its late logins, the passkeys written into its mark as late, and passkeys that
            // may be left, under its own line, never alone: on the first screen, or with the lock screen of another account
            // kept here. Its ending is the one this finish took; where the server's name is gone, its address stands in the
            // name's place.
            if (atStart && (late != 0 || passkeysLate != 0 || passkeysLeft)) {
                owed = io.silencelen.andvari.core.app.AccountDeletedNotice(
                    m.emailNorm, label?.takeIf { it.name.isNotEmpty() } ?: nameGone(m.origin), serverForgotten = !others, lateCaughtLogins = late,
                    passkeysMayBeLeft = passkeysLeft, latePasskeys = passkeysLate,
                )
                app.deletedAtStart = owed
            }
            // The mark of the take whose session ended (kept with its server): gone with the session, also where the server
            // stays known and a stop came before this process let go of it.
            app.keptMarkGone(m.origin, m.userId)
            // The mark goes in the same write that keeps the notice it owes ([OWED]): the logins and passkeys that came late
            // are said nowhere else, so a stop or a kill before the person closes it never loses it; a start says it again.
            setDeletionMarks(deletionMarks().filterNot { it.origin == m.origin && it.userId == m.userId }, owedNow() + listOfNotNull(owed))
            // Whatever the tie said: what is kept by the id of an account this device no longer knows anywhere goes.
            app.sweepAccounts()
        }
    }

    /**
     * At a start, after the person's own ends are settled: each deletion begun and not finished (a stop cut it after its
     * mark) is finished by the deletion's own steps ([finish]). A record whose text is not the marks' form, or that holds
     * an entry that is not one, names no deletion this device can finish and would hold back every finish and every sweep
     * for good: it is written again first from the entries that read (none: no record), with a diagnostic line saying how
     * many were dropped. Nothing is removed for a dropped entry: a deletion not finished only keeps more. Nothing is
     * finished while the secure store holds a session record it cannot read now (it may be the account's, taken again);
     * the marks then stay and the sweep reads them as in flight. A record the store throws at is left as it is (the sweep
     * then removes nothing).
     */
    internal fun settleDeletions() {
        for (m in marksToFinish() ?: return) finish(m, null)
    }

    /**
     * At a start, before the person's own ends and wipes are settled (an own end of a deleted account takes its caught
     * logins, [EngineAppApi.settleOwnEnds]): for each deletion [settleDeletions] will finish, the account's key goes and the
     * logins its yes did not count are written into its mark, so that the finish says them. Nothing is removed here.
     */
    internal fun recordLateAtStart() {
        for (m in marksToFinish() ?: return) if (!takenAgain(m)) lateCaught(m, remove = false)
    }

    /**
     * The marks a start finishes, read as [settleDeletions] says: a record not in their form is written again first, and
     * none is finished while the secure store holds a session record it cannot read now. Null: none now.
     */
    private fun marksToFinish(): List<DeletionMark>? {
        val text = try { app.engine.state.get(DELETION_KEY) } catch (e: Exception) { null } ?: return null
        val all = deletionEntries(text)
        val marks = all.orEmpty().filterNotNull()
        if (all == null || all.any { it == null }) rewrite(marks, all)
        if (app.keeper.sessionRecordUnreadable()) return null
        return marks
    }

    /**
     * A deletion of [userId] at [origin] waits to be finished: its mark reads and the account is not kept here again from
     * another take ([takenAgain]), or the record of deletions begun cannot be read now (it may hold one). While the app
     * starts, the account's own end is then left to that finish ([EngineAppApi.settleOwnEnds]).
     */
    internal fun finishWaits(origin: String, userId: String): Boolean {
        val text = try { app.engine.state.get(DELETION_KEY) } catch (e: Exception) { return true } ?: return false
        return deletionEntries(text).orEmpty().any { it != null && it.origin == origin && it.userId == userId && !takenAgain(it) }
    }

    /** The account's session is kept at its server from another take than the one [m] names: nothing of it goes, the mark alone. */
    private fun takenAgain(m: DeletionMark): Boolean {
        val kept = app.keeper.session
        return kept != null && kept.origin == m.origin && kept.userId == m.userId && (m.take.isEmpty() || app.keptMark() != m.take)
    }

    /**
     * The former addresses a finish of [m] reads: those the mark keeps, each one only while its pin reads as none
     * ([io.silencelen.andvari.core.client.pin.PinState.None]). The mark keeps those the yes read, also where the list of
     * held accounts let go of them before a stop, and after a followed move those of the address the account was kept at
     * when the server answered. An address with a pin, or with one that cannot be read, may be a server this device knows
     * again, where an account is kept and live: a login caught or a passkey made there is left alone, and is not added to
     * those said as late. The last read for passkeys still covers every address the mark keeps ([latePasskeys]). Where the
     * mark does not say them (a host with no passkey store writes none, and an earlier build wrote none), they are read as
     * they are now ([EngineAppApi.formerAddresses]), which judges a pin the same way.
     */
    private fun formerOf(m: DeletionMark): List<String> =
        m.former?.filter { app.trust.pinState(it) == io.silencelen.andvari.core.client.pin.PinState.None }
            ?: app.formerAddresses(m.origin, m.userId)

    /**
     * The logins autofill caught for [m]'s account that its yes did not count ([DeletionMark.counted]), at its server and at
     * the former addresses this finish reads ([formerOf]). The account's published key goes first where it names one of
     * those or cannot be read, so that no login is sealed to it after this. Each one found is written into the mark
     * ([DeletionMark.late]) before anything removes it. Where [remove], every login of the account found goes, counted or
     * not, and the queue is read once more for one sealed before the key went. Answers how many came late (the mark's late
     * ids); null where the queue cannot be read; 0 where the yes could not count (the mark keeps no ids): nothing is said
     * then.
     */
    private fun lateCaught(m: DeletionMark, remove: Boolean): Int? {
        // The former addresses this finish reads ([formerOf]).
        val former = formerOf(m)
        app.stores.unpublishCaught(m.origin, m.userId, former)
        val counted = m.counted ?: return 0
        var late = m.late
        val rounds = if (remove) 2 else 1
        for (round in 1..rounds) {
            val found = app.stores.caughtIds(m.origin, m.userId, former) ?: return if (round == 1) null else late.size
            val more = found - counted - late
            if (more.isNotEmpty()) {
                late = late + more
                setDeletionMarks(deletionMarks().map { if (it.origin == m.origin && it.userId == m.userId) it.withLate(late) else it })
            }
            if (remove) app.stores.removeCaught(found)
        }
        return late.size
    }

    /**
     * The passkeys the AutoFill extension made for [m]'s account that its yes did not count ([DeletionMark.countedPasskeys]),
     * read at the same addresses as the logins ([lateCaught]), after the account's key went. Each one found whose id the
     * mark can keep ([io.silencelen.andvari.core.app.SaveQueue.validId]) is written into the mark
     * ([DeletionMark.latePasskeys]) before anything removes it, so that it is said, also after a stop. Then only those the
     * yes counted and those the mark holds as late go, each by its id. Where the yes could not count, none is late and
     * none goes: one that came in after the yes cannot be told from one that waited before it. A mark that an earlier
     * build wrote holds no passkey ids, so it is read the same way. The store is read twice, for one that lands late.
     * Answers how many came late (the mark's late ids, never "cannot tell") and whether some may be left: a last read still
     * finds one of the account's, or a read cannot be done now (nothing more goes then). That last read finds one the store
     * refused to remove, one whose id the mark cannot keep, and one at a former address that has a pin now.
     */
    private fun latePasskeys(m: DeletionMark): Pair<Int, Boolean> {
        // The former addresses this finish reads ([formerOf]).
        val former = formerOf(m)
        val counted = m.countedPasskeys
        var late = m.latePasskeys
        for (round in 1..2) {
            val found = app.stores.passkeyIds(m.origin, m.userId, former) ?: return late.size to true
            val more = if (counted == null) emptySet() else found.filter {
                it !in counted && it !in late && io.silencelen.andvari.core.app.SaveQueue.validId(it)
            }.toSet()
            if (more.isNotEmpty()) {
                late = late + more
                setDeletionMarks(deletionMarks().map { if (it.origin == m.origin && it.userId == m.userId) it.withLatePasskeys(late) else it })
            }
            // None goes unsaid: only what the yes counted, and what the mark now holds as late. Where the yes could not
            // count, none goes, so the read after finds them and the notice says they may be left. One whose id the mark
            // cannot keep never goes.
            val goes = if (counted == null) emptyList<String>() else found.filter { it in counted || it in late }
            app.stores.removePasskeys(goes)
        }
        // The last read covers every former address the mark keeps, also one that has a pin now: a passkey of the account's
        // id that waits there is not taken, and may be the deleted account's, so the notice says that passkeys may be left.
        // Where the mark does not say the former addresses, it covers them as they are now.
        val every = m.former ?: app.formerAddresses(m.origin, m.userId)
        return late.size to (app.stores.passkeyIds(m.origin, m.userId, every)?.isNotEmpty() ?: true)
    }

    /** A server named by its address without "https://", where this device no longer holds its name. */
    private fun nameGone(origin: String) = io.silencelen.andvari.core.app.InstanceLabel(
        origin.removePrefix("https://"), origin, io.silencelen.andvari.core.app.ServerKind.PRIVATE_SERVER, selfNamed = true,
    )

    /**
     * A take at [origin] of the account [userId] under the address [emailNorm] (as its address record is keyed), told by
     * the session keeper before the take writes anything of its own ([io.silencelen.andvari.core.client.session.SessionKeeper.beforeTake]):
     * every deletion begun at that server of that account, or of any account under that address, ends here, and nothing
     * of it is removed, then or later; the take uses what it would remove (the address's record, the identity record, the
     * server's pin, the records kept by the account's id). A deletion begun there of another account under another
     * address goes on, and so does one of the same account at another server. An entry that does not read is dropped, as
     * at a start. A record that cannot be read stops the take (the exception goes to the take's caller).
     */
    internal fun takeEndsDeletions(origin: String, emailNorm: String, userId: String) {
        val text = app.engine.state.get(DELETION_KEY) ?: return
        val all = deletionEntries(text)
        val marks = all.orEmpty().filterNotNull()
        val left = marks.filterNot { it.origin == origin && (it.userId == userId || it.emailNorm == emailNorm) }
        if (all == null || all.any { it == null }) rewrite(left, all) else if (left.size != marks.size) setDeletionMarks(left)
    }

    /** The record of deletions begun written again as [marks], from [all] as read (null: not the marks' form); said once. */
    private fun rewrite(marks: List<DeletionMark>, all: List<DeletionMark?>?) {
        setDeletionMarks(marks)
        val detail = if (all == null) "the record of deletions begun could not be read: written again with no entry"
            else "the record of deletions begun was written again without ${all.count { it == null }} of its ${all.size} entries, which could not be read"
        app.diagnostics.warn(io.silencelen.andvari.core.client.CoreLog.EVENT_DELETION_RECORD_REWRITTEN, detail)
    }

    private fun deletionMarks(): List<DeletionMark> =
        app.engine.state.get(DELETION_KEY)?.let { deletionEntries(it) }.orEmpty().filterNotNull()

    private fun setDeletionMarks(marks: List<DeletionMark>, owed: List<io.silencelen.andvari.core.app.AccountDeletedNotice> = owedNow()) {
        // A host that keeps neither caught logins nor passkeys writes the six fields an earlier build reads: nothing can come
        // late there. One that keeps caught logins alone writes eight. One that keeps a passkey store writes ten, with the
        // caught logins' two whether it keeps those or not, so that no mark is written in a form the parse drops. Where the
        // mark says the former addresses, also that there are none, they are the eleventh. One that does not say them
        // (read from an earlier build's ten fields) is written with ten again.
        // The notices owed ([OWED]) follow the marks, as [owed] gives them: by default those the record holds now.
        val ids = app.stores.keepsCaught
        val passkeys = app.stores.keepsPasskeys
        app.engine.state.set(DELETION_KEY, marks.takeIf { it.isNotEmpty() || owed.isNotEmpty() }?.let { m ->
            kotlinx.serialization.json.JsonArray(m.map { d ->
                val six = listOf(d.origin, d.userId, d.emailNorm, TIE + yesNo(d.tied), OTHERS + yesNo(d.othersHeld), d.take)
                val more = if (!ids && !passkeys) emptyList() else listOf(COUNTED + (d.counted?.joinToString(",") ?: CANNOT_TELL), LATE + d.late.joinToString(","))
                val made = if (!passkeys) emptyList() else listOf(
                    PASSKEYS + (d.countedPasskeys?.joinToString(",") ?: CANNOT_TELL), PASSKEYS_LATE + d.latePasskeys.joinToString(","),
                )
                val where = if (!passkeys) emptyList() else listOfNotNull(d.former?.let { FORMER + it.joinToString(ADDRESS_BREAK.toString()) })
                kotlinx.serialization.json.JsonArray((six + more + made + where).map { kotlinx.serialization.json.JsonPrimitive(it) })
            } + owed.map { owedEntry(it) }).toString()
        })
    }

    /** The deletions' notices owed ([OWED]), in their order, as the record of deletions begun keeps them now. */
    private fun owedNow(): List<io.silencelen.andvari.core.app.AccountDeletedNotice> =
        app.engine.state.get(DELETION_KEY)?.let { owedEntries(it) }.orEmpty()

    /**
     * At a start: the oldest deletion's notice that the record of deletions begun still owes ([OWED]), said again on the
     * first screen or with the lock screen ([EngineAppApi.deletedAtStart]) until the person closes it ([noticeClosed]).
     * The next one owed is said at a start after that. Null where none is owed, or where the record cannot be read now.
     */
    internal fun noticeOwed(): io.silencelen.andvari.core.app.AccountDeletedNotice? = runCatching { owedNow().firstOrNull() }.getOrNull()

    /**
     * The person closed [notice] on the screen on show ([EngineEntry.dismissAccountDeletedNotice], [EngineAppApi.dismissAccountDeleted]):
     * the record of deletions begun owes it once less, in one write that leaves every mark as it is. One close is one
     * telling: only the first notice owed that is the same as [notice] goes, and an equal one that another deletion owes
     * (the same address at the same server, made again and deleted again) stays for a later start to say. Where the record
     * cannot be read or written now, or holds an entry that does not read (a start writes the record again first), it
     * stays as it is, and a later start says the notice again.
     */
    internal fun noticeClosed(notice: io.silencelen.andvari.core.app.AccountDeletedNotice) {
        runCatching {
            val text = app.engine.state.get(DELETION_KEY) ?: return
            val all = deletionEntries(text) ?: return
            if (all.any { it == null }) return
            val owed = owedEntries(text)
            val first = owed.indexOfFirst { sameNotice(it, notice) }
            if (first >= 0) setDeletionMarks(all.filterNotNull(), owed.filterIndexed { i, _ -> i != first })
        }
    }

    // ---- "Forget this account on this device" after a deletion whose outcome is not known ----

    private var forgetShown: io.silencelen.andvari.core.app.ForgetUnknownDeletion? = null

    /** [io.silencelen.andvari.core.app.AppApi.forgetAfterUnknownDeletionCheck]. */
    fun forgetUnknownCheck(): io.silencelen.andvari.core.app.ForgetUnknownDeletion? {
        val kept = app.keeper.session
        if (app.phase == AppPhase.STARTING || kept == null || !deletionOutcomeUnknown(kept.origin, kept.userId)) {
            forgetShown = null
            return null
        }
        val email = app.accountEmail ?: kept.emailNorm
        val label = app.labelFor(kept.origin)
            ?: io.silencelen.andvari.core.app.InstanceLabel("", kept.origin, io.silencelen.andvari.core.app.ServerKind.PRIVATE_SERVER, selfNamed = true)
        // Counted as a sign-out counts, with the account's signed changes to shared vaults not sent: the confirmation says
        // how many go, or that it cannot tell.
        val waiting = app.waitingEntries(kept.origin, kept.userId)
        val unsent = waiting?.size
        // The copy stopped at a jump of the server's change counter: the forgetting is that stop's own end, and asks about
        // the backup file first, as the sign-out does.
        val restored = app.keptCopyStopped(kept.origin, kept.userId)
        // The vaults kept under "Recently removed" that go with the copy, counted as the account's own deletion counts them
        // (its vault open here or not), at its server and at every former address of it held here. Other vaults than those
        // the confirmation counted make a new object, so a yes given to the older one is STALE.
        val open = app.vault?.takeIf { !it.closed && it.origin == kept.origin && it.userId == kept.userId }
        val vaultsLost = app.heldGoingWithAccount(kept.origin, kept.userId, open)
        // The logins the phone caught for the account, counted as its forgetting takes them: at its server and at the former
        // addresses its end takes too; none over a copy stopped at a jump, whose forgetting keeps them
        // ([CopyRoad.StopEnd.afterForgetQuestion]). Other entries than those counted, also at the same count, make a new
        // object, so a yes given to the older one is STALE and nothing is deleted.
        val former = app.formerAddresses(kept.origin, kept.userId)
        val caughtThere = app.stores.caughtEntries(kept.origin, kept.userId, former)
        val caught = if (restored) 0 else caughtThere?.size
        // Over such a copy those logins stay for the account's next sign-in here, each only while it is less than 30 days old
        // ([io.silencelen.andvari.core.app.SaveQueue.ageOthers]): counted too, so the question names them as kept, and other
        // entries than those counted make a new object.
        val caughtKept = if (restored) caughtThere?.size else 0
        // The passkeys the AutoFill extension made for the account that wait, counted by their outsides at the same addresses,
        // over a copy stopped at a jump too: the forgetting keeps them, and its question says so. Other entries than those
        // counted make a new object, so a yes given to the older one is STALE.
        val passkeysThere = app.stores.passkeyEntries(kept.origin, kept.userId, former)
        val counted = io.silencelen.andvari.core.app.CountedEntries(caughtThere, passkeysThere, vaultsLost, waiting)
        // What the account's notes still have to tell, by kind only, whether its vault is open here or not: the forgetting
        // deletes them, so the question says so, and a change makes a new object.
        val untold = app.untoldOfAccount(kept.origin, kept.userId, former)
        val s = forgetShown
        if (s != null && s.origin == kept.origin && s.userId == kept.userId && s.email == email && app.sameLabel(s.instance, label) &&
            s.unsentChanges == unsent && s.restoredStop == restored && s.counted.sameAs(counted) && s.untold == untold
        ) return s
        return io.silencelen.andvari.core.app.ForgetUnknownDeletion(email, label, kept.origin, kept.userId, unsent, restored, vaultsLost?.size, caught, former, queuedPasskeys = passkeysThere?.size, caughtKept = caughtKept, untold = untold, counted = counted).also { forgetShown = it }
    }

    /**
     * The person confirmed [check]: the keeper removes exactly that account's session and keys and hands back the end of
     * that session at its server; the copy goes with the session; the account's identity record and the address's record
     * stay, as at a sign-out, and so does the pin (the account may still be there, and other accounts there are not this
     * act's). Where the deletion did not happen, the session must not
     * stay open at the server for a device that no longer holds it, so its end is sent.
     */
    fun forgetAfterUnknownDeletion(check: io.silencelen.andvari.core.app.ForgetUnknownDeletion): PlainResult {
        if (forgetUnknownCheck() !== check) return PlainResult.STALE
        return app.keyHeldThrough(check.origin, check.userId, check.formerOrigins) { forgetUnknownHeld(check) }
    }

    /** The steps of [forgetAfterUnknownDeletion], with the account's key held back. */
    private fun forgetUnknownHeld(check: io.silencelen.andvari.core.app.ForgetUnknownDeletion): PlainResult {
        // The keeper ends only the kept session of this very account ([SessionKeeper.forgetAfterUnknownDeletion]). That is
        // checked here, before anything goes: after the first removal, STALE would no longer be true.
        if (app.keeper.session?.let { it.origin == check.origin && it.userId == check.userId } != true) return PlainResult.STALE
        val road = CopyRoad.StopEnd.afterForgetQuestion(check)
        // The yes is used up here, as in "Forget this server": where this device refuses a removal, the question is put again
        // over what is still there.
        forgetShown = null
        // Synchronous from the vault's close on. The forgetting completes whatever that close threw, then throws it on.
        var fault = app.lockedForForgetting()
        app.afterClose({ fault }) {
            // Everything that the confirmation counted as lost goes first. The account's signed changes to shared vaults that
            // were not sent: wherever the app stops after that, none is left that a later sign-in, or the next change to such a
            // vault after it, would send unasked. Then its copy with what waits in it (a stopped copy goes too where this check
            // asked about the backup file: it is that stop's own end) and the caught logins that [road] names. The engine's
            // other records of the account (what it verified of its vaults) stay, as at a sign-out. Only then does the session
            // end; where that end hands back nothing to send, no token was left to end there, and every later step is made all
            // the same. Where this device refuses a removal or the end's own first mark, the forgetting stops, and the person
            // is told.
            var end: (suspend () -> Unit)? = null
            val begun = app.accountGoesFirst(check.origin, check.userId, check.formerOrigins, road, signedToo = true) &&
                app.unlessRefused(check.userId, false) { end = app.keeper.forgetAfterUnknownDeletion(check.origin, check.userId, road.named); true }
            if (!begun) {
                fault = null
                return app.notAllRemoved()
            }
            setDeletionOutcomeUnknown(check.origin, check.userId, false)
            ended()
            fault = app.joinFaults(fault, app.sessionGoneCaught(CopyDeletion.FORGOT_SERVER, null, road))
            end?.let { send -> app.scope.launch { send() } }
        }
        return PlainResult.DONE
    }

    private fun result(r: Reauthed<*>): PasswordChangeResult = when (r) {
        is Reauthed.Done -> PasswordChangeResult.DONE
        Reauthed.WrongPassword -> PasswordChangeResult.WRONG_PASSWORD
        Reauthed.PasswordTooWeak -> PasswordChangeResult.WEAK_PASSWORD
        Reauthed.NoSession -> PasswordChangeResult.FAILED
        Reauthed.Unknown -> PasswordChangeResult.UNREACHABLE
        is Reauthed.Refused -> {
            app.noteRetryAfter(r.retryAfterSeconds)
            when (r.code) {
                WireErrors.RATE_LIMITED -> PasswordChangeResult.RATE_LIMITED
                WireErrors.UPGRADE_REQUIRED -> PasswordChangeResult.UPDATE_REQUIRED
                WireErrors.CREDENTIAL_CHANGED -> PasswordChangeResult.CHANGED_ELSEWHERE
                Reauthed.PROOF_REFUSED -> app.proofRefused(PasswordChangeResult.KEYS_NOT_KNOWN_HERE, PasswordChangeResult.PROOF_REFUSED)
                else -> PasswordChangeResult.FAILED
            }
        }
    }

    internal companion object {
        /** Device state: "the deletion's outcome is not known yet" for `origin|userId`. */
        const val OUTCOME_UNKNOWN_KEY = "ovh.delunknown|"

        /**
         * Device state: the deletions begun and not finished, a JSON list of `[origin, userId, address, "tie:yes"|"tie:no",
         * "others:yes"|"others:no", take, "counted:" ids, "late:" ids, "passkeys:" ids, "passkeysLate:" ids, "former:"
         * addresses]`: the account's server and id, its address there, whether something kept the account elsewhere and
         * whether the device kept another account at that server (both as read before anything was removed), the mark of the
         * take whose session the deletion ended ([EngineAppApi.keptMark]), the ids of the caught logins the yes counted
         * ("counted:?": cannot tell), and the ids of those caught after it, then the same two for the passkeys the AutoFill
         * extension made ("passkeys:?": cannot tell), each late one written before anything removes it, then the former
         * addresses of the account's server ([DeletionMark.former]). Ids are joined with commas. The former addresses are
         * joined with line breaks (Char(0x0A)): each one is read from the list of held accounts, which keeps one account to a
         * line, so no address in it can hold a line break; "former:" alone says that there are none.
         * An entry of the first six fields alone (an earlier build's, or one a host that keeps neither caught logins nor
         * passkeys writes) reads as "cannot tell, none late" for both; one of eight (an earlier build's, or one a host that
         * keeps no passkeys writes) reads so for the passkeys. Neither says the former addresses, and one of ten (an earlier
         * build's) doesn't either: a finish at a start reads them as they are then. A host that keeps a passkey store writes
         * all eleven. An earlier build that reads only six, eight or ten fields drops a longer entry and does not finish that
         * deletion: it keeps more, never less. Written before the deletion's first removal and removed after its last; a
         * start finishes what one names ([settleDeletions]); a take at its server of its account, or of any account under its
         * address, removes it first ([takeEndsDeletions]). The sweep reads each as the account's step in flight.
         * Beside the marks, the list holds the notices a finished deletion owes ([OWED]): they are not marks, and neither a
         * start's finish nor the sweep reads one as a deletion in flight ([deletionEntries] leaves them out).
         */
        const val DELETION_KEY = "ovh.app.deleting"

        private const val TIE = "tie:"
        private const val OTHERS = "others:"
        private const val COUNTED = "counted:"
        private const val LATE = "late:"
        private const val PASSKEYS = "passkeys:"
        private const val PASSKEYS_LATE = "passkeysLate:"
        private const val FORMER = "former:"
        private const val CANNOT_TELL = "?"

        /**
         * The first field of an entry of [DELETION_KEY]'s list that is a notice owed, not a deletion's mark: a deletion was
         * finished with logins or passkeys from autofill that came in after its yes, with logins it could not check, or with
         * passkeys that may be left, and the person has not closed its notice yet. Ten strings: [OWED], the deleted account's
         * address, the server's name and address as the notice names them, the server's kind (the name of its
         * [io.silencelen.andvari.core.app.ServerKind]), "selfNamed:yes"|"selfNamed:no", "forgotten:yes"|"forgotten:no" (the
         * server went with the account), "late:" and how many logins came late ("late:?": the end could not check),
         * "passkeysLate:" and how many passkeys came late, and "left:yes"|"left:no" (passkeys may be left). No id, no item's
         * name and no secret. Written in the same write that removes the deletion's mark ([finish]); removed only where the
         * person closes the notice on the screen on show ([noticeClosed]). A mark's first field is an address, never this.
         * An earlier build reads such an entry as one that is not a mark, and drops it from the record at its next
         * start.
         */
        private const val OWED = "notice:"
        private const val SELF_NAMED = "selfNamed:"
        private const val FORGOTTEN = "forgotten:"
        private const val LEFT = "left:"

        /** Between two former addresses in a mark: a line break, which no address in the list of held accounts can hold. */
        private val ADDRESS_BREAK = Char(0x0A)

        private fun yesNo(b: Boolean) = if (b) "yes" else "no"

        /** Ids joined with commas, each one a queue's ([io.silencelen.andvari.core.app.SaveQueue.validId]); null where one is not. */
        private fun idsOf(text: String): Set<String>? =
            if (text.isEmpty()) emptySet() else text.split(',').takeIf { ids -> ids.all { io.silencelen.andvari.core.app.SaveQueue.validId(it) } }?.toSet()

        /**
         * A deletion begun ([DELETION_KEY]), with the ids of the caught logins its yes [counted] (null: cannot tell) and of
         * those caught [late], after it; and of the passkeys the AutoFill extension made that its yes counted
         * ([countedPasskeys], null: cannot tell) and of those that came in after it ([latePasskeys]); and the former
         * addresses of the account's server ([former], null: the mark does not say them): those its yes read and, after a
         * followed move, those of the address the account was kept at when the server answered.
         */
        internal class DeletionMark(
            val origin: String, val userId: String, val emailNorm: String, val tied: Boolean, val othersHeld: Boolean, val take: String,
            val counted: Set<String>? = null, val late: Set<String> = emptySet(),
            val countedPasskeys: Set<String>? = null, val latePasskeys: Set<String> = emptySet(),
            val former: List<String>? = null,
        ) {
            /** This mark with [ids] as the logins caught after the yes; the passkeys' ids and the former addresses as they are. */
            fun withLate(ids: Set<String>) = DeletionMark(origin, userId, emailNorm, tied, othersHeld, take, counted, ids, countedPasskeys, latePasskeys, former)

            /** This mark with [ids] as the passkeys that came in after the yes; the logins' ids and the former addresses as they are. */
            fun withLatePasskeys(ids: Set<String>) = DeletionMark(origin, userId, emailNorm, tied, othersHeld, take, counted, late, countedPasskeys, ids, former)
        }

        /**
         * The entries of [DELETION_KEY]'s [text]: null where the text is not a JSON list; an entry null where it is not one
         * of six, eight, ten or eleven strings in the form above with an account's id. An entry that does not read is never
         * finished: a start writes the record again without it ([settleDeletions]), and until then the sweep removes nothing.
         * A notice owed ([OWED]) is not an entry here: [owedEntries] reads those.
         */
        internal fun deletionEntries(text: String): List<DeletionMark?>? {
            val all = runCatching { io.silencelen.andvari.core.model.wire.WireJson.json.parseToJsonElement(text) }.getOrNull() as? kotlinx.serialization.json.JsonArray
                ?: return null
            return all.filterNot { isOwed(it) }.map entry@{ e ->
                val f = (e as? kotlinx.serialization.json.JsonArray)?.map { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return@entry null }
                    ?: return@entry null
                if ((f.size != 6 && f.size != 8 && f.size != 10 && f.size != 11) || f[0].isEmpty() || !io.silencelen.andvari.core.trust.TrustGrammar.isUuid(f[1])) return@entry null
                val tied = when (f[3]) { TIE + "yes" -> true; TIE + "no" -> false; else -> return@entry null }
                val others = when (f[4]) { OTHERS + "yes" -> true; OTHERS + "no" -> false; else -> return@entry null }
                if (f.size == 6) return@entry DeletionMark(f[0], f[1], f[2], tied, others, f[5])
                val countedText = f[6].takeIf { it.startsWith(COUNTED) }?.removePrefix(COUNTED) ?: return@entry null
                val counted = if (countedText == CANNOT_TELL) null else idsOf(countedText) ?: return@entry null
                val late = idsOf(f[7].takeIf { it.startsWith(LATE) }?.removePrefix(LATE) ?: return@entry null) ?: return@entry null
                if (f.size == 8) return@entry DeletionMark(f[0], f[1], f[2], tied, others, f[5], counted, late)
                // Fields 9-10: the passkeys the yes counted ("passkeys:?": cannot tell) and those that came in after it.
                val passkeysText = f[8].takeIf { it.startsWith(PASSKEYS) }?.removePrefix(PASSKEYS) ?: return@entry null
                val countedPasskeys = if (passkeysText == CANNOT_TELL) null else idsOf(passkeysText) ?: return@entry null
                val latePasskeys = idsOf(f[9].takeIf { it.startsWith(PASSKEYS_LATE) }?.removePrefix(PASSKEYS_LATE) ?: return@entry null) ?: return@entry null
                if (f.size == 10) return@entry DeletionMark(f[0], f[1], f[2], tied, others, f[5], counted, late, countedPasskeys, latePasskeys)
                // Field 11: the former addresses, with a line break between two; "former:" alone: none.
                val formerText = f[10].takeIf { it.startsWith(FORMER) }?.removePrefix(FORMER) ?: return@entry null
                val former = if (formerText.isEmpty()) emptyList() else formerText.split(ADDRESS_BREAK).takeIf { a -> a.none { it.isEmpty() } } ?: return@entry null
                DeletionMark(f[0], f[1], f[2], tied, others, f[5], counted, late, countedPasskeys, latePasskeys, former)
            }
        }

        /**
         * The notices owed in [DELETION_KEY]'s [text] ([OWED]), in their order; none where the text is not a JSON list. An
         * entry that does not read in that form is left out, and the record's next write drops it.
         */
        internal fun owedEntries(text: String): List<io.silencelen.andvari.core.app.AccountDeletedNotice> {
            val all = runCatching { io.silencelen.andvari.core.model.wire.WireJson.json.parseToJsonElement(text) }.getOrNull() as? kotlinx.serialization.json.JsonArray
                ?: return emptyList()
            return all.filter { isOwed(it) }.mapNotNull entry@{ e ->
                val f = (e as kotlinx.serialization.json.JsonArray).map { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return@entry null }
                if (f.size != 10 || f[1].isEmpty() || f[3].isEmpty()) return@entry null
                val kind = io.silencelen.andvari.core.app.ServerKind.entries.firstOrNull { it.name == f[4] } ?: return@entry null
                val selfNamed = yesNoOf(f[5], SELF_NAMED) ?: return@entry null
                val forgotten = yesNoOf(f[6], FORGOTTEN) ?: return@entry null
                val lateText = f[7].takeIf { it.startsWith(LATE) }?.removePrefix(LATE) ?: return@entry null
                val late = if (lateText == CANNOT_TELL) null else lateText.toIntOrNull()?.takeIf { it >= 0 } ?: return@entry null
                val passkeysLate = f[8].takeIf { it.startsWith(PASSKEYS_LATE) }?.removePrefix(PASSKEYS_LATE)?.toIntOrNull()?.takeIf { it >= 0 } ?: return@entry null
                val left = yesNoOf(f[9], LEFT) ?: return@entry null
                io.silencelen.andvari.core.app.AccountDeletedNotice(f[1], io.silencelen.andvari.core.app.InstanceLabel(f[2], f[3], kind, selfNamed), forgotten, late, left, passkeysLate)
            }
        }

        /** [n] as an entry of [DELETION_KEY]'s list that owes it ([OWED]). */
        private fun owedEntry(n: io.silencelen.andvari.core.app.AccountDeletedNotice) = kotlinx.serialization.json.JsonArray(
            listOf(
                OWED, n.email, n.instance.name, n.instance.origin, n.instance.kind.name, SELF_NAMED + yesNo(n.instance.selfNamed),
                FORGOTTEN + yesNo(n.serverForgotten), LATE + (n.lateCaughtLogins?.toString() ?: CANNOT_TELL), PASSKEYS_LATE + n.latePasskeys,
                LEFT + yesNo(n.passkeysMayBeLeft),
            ).map { kotlinx.serialization.json.JsonPrimitive(it) },
        )

        /** [e] is an entry of [DELETION_KEY]'s list that owes a notice ([OWED]), whether or not the rest of it reads. */
        private fun isOwed(e: kotlinx.serialization.json.JsonElement): Boolean =
            ((e as? kotlinx.serialization.json.JsonArray)?.firstOrNull() as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content == OWED

        /** [text] as [prefix] with "yes" (true) or "no" (false); null where it is neither. */
        private fun yesNoOf(text: String, prefix: String): Boolean? = when (text) {
            prefix + "yes" -> true
            prefix + "no" -> false
            else -> null
        }

        /** [a] and [b] say the same notice, field by field. */
        private fun sameNotice(a: io.silencelen.andvari.core.app.AccountDeletedNotice, b: io.silencelen.andvari.core.app.AccountDeletedNotice): Boolean =
            a.email == b.email && a.instance.name == b.instance.name && a.instance.origin == b.instance.origin && a.instance.kind == b.instance.kind &&
                a.instance.selfNamed == b.instance.selfNamed && a.serverForgotten == b.serverForgotten && a.lateCaughtLogins == b.lateCaughtLogins &&
                a.passkeysMayBeLeft == b.passkeysMayBeLeft && a.latePasskeys == b.latePasskeys

        /**
         * The account an [OUTCOME_UNKNOWN_KEY] record's [key] names, as (origin, user id); null for a key whose part after
         * the origin is not an account's id. The sweep reads none of these marks while one does not read, and a start
         * removes such a one ([dropOutcomeMarksNamingNoAccount]).
         */
        internal fun outcomeUnknownOf(key: String): Pair<String, String>? {
            val f = key.removePrefix(OUTCOME_UNKNOWN_KEY).split('|')
            val id = f.getOrNull(1)?.takeIf { io.silencelen.andvari.core.trust.TrustGrammar.isUuid(it) } ?: return null
            return f[0] to id
        }

        /** How many times a deletion is sent while the vaults' histories keep moving (`409 account_delete_log_stale`). */
        const val STALE_ROUNDS = 3

        /**
         * The personal vault's name in a plan, as the fake names it. GAP (§3.11): the design gives the personal vault no
         * name; a screen may show its own word for it.
         */
        const val PERSONAL = "Personal"
    }
}
