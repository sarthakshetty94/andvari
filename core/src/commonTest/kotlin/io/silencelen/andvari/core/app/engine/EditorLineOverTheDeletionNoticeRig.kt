package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitDocument
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.devicelink.DeviceLinkServer
import io.silencelen.andvari.core.client.devicelink.ExistingStep
import io.silencelen.andvari.core.client.devicelink.WireDeviceLinks
import io.silencelen.andvari.core.client.link.CreateOutcome
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.link.LinkPerson
import io.silencelen.andvari.core.client.link.LinkServer
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.TokenSource
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.EstablishedSession
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SessionSink
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.WireTransport
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The first screen with two lines that can each be the only word on something that is gone: the one about an editor's work
 * that Forget this server didn't keep ([EntryScreen.FirstRun.editorNotKeptAtForget]), and the notice of an account deleted
 * earlier, with one login that came in after the yes ([EntryScreen.FirstRun.accountDeleted]). The record of deletions
 * begun still keeps that notice at rest. Each step is one that another test takes:
 * - the deletion with its late login: EngineDeletionNoticeOutlivesTheProcessTest (its ready, its question and its first case);
 * - a second account at the same server, its copy kept at rest: RestoredStopRig.signUp and copyAtRest. It takes another
 *   address: the rig itself answered the deletion's request, so the server still holds the first account and refuses its
 *   address as taken;
 * - the next start. Another account is kept, so its lock screen says the notice that the record still owes:
 *   EngineDeletionNoticeOutlivesTheProcessTest's restart;
 * - the unlock, the open editor and the Forget: ForgetLineAcrossSessionEndTest (its bed and its forget).
 * The start after that ([nextStartsFirstScreen]) is EngineDeletionNoticeOutlivesTheProcessTest's, too. The editor's line
 * alone ([editorLineAlone]) is ForgetLineAcrossSessionEndTest's bed and forget, and a sign-out that a stop cut part-way
 * ([signOutCutPartWay]) is the sign-out's own first durable step with the process closed after it. The deletion's own
 * first screen ([deletionNoticeAlone]) is that deletion's; two notices owed ([twoNoticesOwed]) are that deletion made
 * twice, the second over the other account, and a third account kept ([twoNoticesOwedLocked]) is the other account's
 * sign-up again, under [THIRD].
 *
 * The beds of a sign-out its server did not confirm run over [LogoutAnswers], whose logout gets the server's answer,
 * none, or a late one: the account's own sign-out with no answer ([signedOutUnconfirmed]); then another account's sign-up
 * from that first screen ([anotherSignedUpAfter]) or the same account's sign-in again on the same device entry
 * ([signedInAgainAfter], RestoredStopRig.signInAgain); a sign-out a stop cut part-way whose next start holds its logout
 * ([cutPartWayWithTheLogoutHeld]); the server's end of a session and Sign in again ([signedOutByTheServer], as
 * EngineRestoredStopLockedTest ends it); and "Switch to" another server's invitation ([switchWorld], the world of
 * EngineRestoredStopSwitchTest and EngineInviteOtherServerTest). Each calls only what the tree had before the sign-out's
 * notice was kept at rest.
 */
internal class EditorLineOverTheDeletionNoticeRig {
    private val crypto = createCryptoProvider()

    /** One run of the app, and the first screen it shows. */
    class Bed(val e: Env, val first: EntryScreen.FirstRun)

    /** [inner] as a capture that read [key] before the yes sees it: that key published, the entries the queue's own. */
    private class KeyReadBefore(private val inner: SaveQueueStore, private val key: ByteArray) : SaveQueueStore by inner {
        override fun publication(): ByteArray? = key
    }

    /**
     * [inner] with no answer to the logout: the request goes out and nothing comes back, as the front in
     * EngineSignOutNotConfirmedNoticeTest answers it. [BearerTransport] answers the logout itself, so the rig's server never
     * sees that request, and an answer set there for it is never given.
     */
    private class LogoutUnanswered(private val inner: WireTransport) : WireTransport by inner {
        override fun open(origin: String, tokens: TokenSource?): WireClient = Unanswered(inner.open(origin, tokens))

        private class Unanswered(private val c: WireClient) : WireClient by c {
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                if (route == WireRoute.LOGOUT) WireResult.NoAnswer(NoAnswerKind.TIMEOUT) else c.call(route, pathParams, query, bodyJson, authenticated, decode)
        }
    }

    /**
     * The next start over [from]'s server and stores, made as [RestoredStopRig.env] makes it, but over [LogoutUnanswered]. Like
     * any process made outside that env, its stop stops nothing.
     */
    private fun startWithTheLogoutUnanswered(from: Env): Env {
        from.server.sent.clear()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", LogoutUnanswered(BearerTransport(mapOf(from.instance.origin to from.server))),
            from.state, from.secure, crypto, { from.instance.now }, baked = null, storeBuild = false, stores = null,
            main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = from.files, keepsAtRest = { from.consent.on },
            contentStores = ContentStores(crypto, from.records, from.queue))
        val app = EngineAppApi(engine).also { it.start() }
        return Env(from.instance, from.server, from.files, from.state, from.secure, from.records, from.queue, from.consent, app)
    }

    /**
     * A first run of the app, or [over] with the account [email] open. Its account is deleted, and autofill catches one
     * login while the server has the request.
     */
    private suspend fun deletedWithALateLogin(over: Env? = null, email: String = EMAIL): Env {
        val e = over ?: RestoredStopRig.env(crypto)
        if (over == null) e.copyAtRest()
        val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId, "the bed: the account's own vault")
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "the bed: the deletion's question opens")
        val question = assertNotNull(e.app.snapshot.account?.deletion, "the bed: the deletion's question is on show")
        val keyRead = assertNotNull(e.queue.publication(), "rig: the account's key is published before the yes")
        val site = assertNotNull(ContentCapture.appSite("com.example.shop"), "the bed: the site reads")
        var late: SaveQueued? = null
        e.server.during[WireRoute.ACCOUNT_DELETE] = {
            late = ContentCapture.queue(KeyReadBefore(e.queue, keyRead), crypto, site, "late@example.com", "secret-late", e.instance.now)
        }
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(question, email, STRONG, null), "the bed: the account is deleted")
        assertEquals(SaveQueued.QUEUED, late, "the bed: a login was caught while the server held the request")
        assertNotNull(e.state.get(EngineAccountSettings.DELETION_KEY), "rig: the record of deletions begun keeps the notice it owes")
        return e
    }

    /** From the first screen: a second account signed up at the same server under [address], its copy kept at rest. */
    private suspend fun Env.otherAccountKeptAtRest(address: String = OTHER) {
        val a = app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"), "the bed: the server's address")
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it), "the bed: the server is trusted again") }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()), "the bed: a sign-up begins there")
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), address, true), "the bed: the other address")
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"), "the bed: the code")
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Bo", STRONG, true)), "the bed: the other account is made")
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit), "the bed: the kit's document")
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }), "the bed: the kit is confirmed")
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the bed: the other account's vault is open")
        a.lock()
        unlock()
        assertTrue(assertNotNull(a.vault, "the bed: the vault").keptAtRest, "the bed: the other account's copy is kept at rest")
    }

    /**
     * The next start over [from], with the other account kept: its lock screen says the deletion's notice, still owed. Where
     * [logoutUnanswered], that start's logout gets no answer ([startWithTheLogoutUnanswered]).
     */
    private fun lockedWithTheOwedNotice(from: Env, logoutUnanswered: Boolean = false): Env {
        runCatching { from.app.close() }
        val next = if (logoutUnanswered) startWithTheLogoutUnanswered(from) else RestoredStopRig.env(crypto, from = from)
        val locked = assertNotNull(next.app.snapshot.locked, "the bed: the next start keeps the other account, at its lock screen")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, locked.accountDeleted?.lateLine?.key, "the bed: the lock screen says the deletion's notice, with its late login")
        return next
    }

    /** The first screen with the editor's line and, beside it, the deletion's notice with its late login. */
    suspend fun bed(): Bed {
        val before = deletedWithALateLogin()
        before.otherAccountKeptAtRest()
        val e = lockedWithTheOwedNotice(before)
        e.unlock()
        val c = assertNotNull(e.app.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        assertNotNull(c.state.attachmentDraft, "the bed: an editor is open")
        val tapped = assertNotNull(e.app.snapshot.instance, "the bed: the server on show")
        val r = e.app.instance.forgetServer(tapped)
        if (r != PlainResult.DONE) {
            val check = assertNotNull(e.app.instance.forgetServerCheck(tapped), "the bed: the forget asks first ($r)")
            assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(check), "the bed: the forget is confirmed")
        }
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase, "the bed: at the first screen")
        val screen = assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: on the first screen")
        assertEquals(EDITOR_LINE, screen.editorNotKeptAtForget, "the bed: the first screen says the editor's line")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, screen.accountDeleted?.lateLine?.key, "the bed: and the deletion's notice, with its late login")
        assertNotNull(e.state.get(EngineAccountSettings.DELETION_KEY), "rig: the record of deletions begun still keeps the notice it owes")
        return Bed(e, screen)
    }

    /**
     * The first screen after the other account signed out and its server never confirmed it: its logout got no answer, as in
     * EngineSignOutNotConfirmedNoticeTest. It says so, and beside it stands the deletion's notice from the lock screen.
     */
    suspend fun signOutNotConfirmedOverTheNotice(): Bed {
        val before = deletedWithALateLogin()
        before.otherAccountKeptAtRest()
        val e = lockedWithTheOwedNotice(before, logoutUnanswered = true)
        e.unlock()
        val check = assertNotNull(e.app.signOutCheck(), "the bed: signed in")
        assertEquals(PlainResult.DONE, if (check.needsConfirmation) e.app.signOutConfirmed(check) else e.app.signOut(), "the bed: signed out")
        val screen = assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: on the first screen")
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, screen.notice, "the bed: the sign-out's notice")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, screen.accountDeleted?.lateLine?.key, "the bed: and the deletion's notice, with its late login")
        return Bed(e, screen)
    }

    /**
     * The first screen right after Forget this server over an open editor whose work wasn't saved, with no other line on
     * it: a first run's account, its copy kept at rest, as ForgetLineAcrossSessionEndTest's bed and forget make it.
     */
    suspend fun editorLineAlone(): Bed {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val c = assertNotNull(e.app.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        assertNotNull(c.state.attachmentDraft, "the bed: an editor is open")
        val tapped = assertNotNull(e.app.snapshot.instance, "the bed: the server on show")
        val r = e.app.instance.forgetServer(tapped)
        if (r != PlainResult.DONE) {
            val check = assertNotNull(e.app.instance.forgetServerCheck(tapped), "the bed: the forget asks first ($r)")
            assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(check), "the bed: the forget is confirmed")
        }
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase, "the bed: at the first screen")
        val screen = assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: on the first screen")
        assertEquals(EDITOR_LINE, screen.editorNotKeptAtForget, "the bed: the first screen says the editor's line")
        return Bed(e, screen)
    }

    /**
     * A sign-out that a stop cut part-way: a first run's account, its copy kept at rest, whose sign-out took its first
     * durable step ([io.silencelen.andvari.core.client.session.SessionKeeper.signOutUnderWay], as the engine's sign-out
     * does before anything goes), and then the app was closed. The next start, over [LogoutUnanswered], finishes it, and its
     * server never confirms it. Answers that start and the first screen it shows.
     */
    suspend fun signOutCutPartWay(): Bed {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        assertNotNull(e.app.keeper.session, "the bed: signed in")
        e.app.keeper.signOutUnderWay()
        runCatching { e.app.close() }
        val next = startWithTheLogoutUnanswered(e)
        assertNull(next.app.keeper.session, "the bed: the start finished the sign-out")
        return Bed(next, assertIs<EntryScreen.FirstRun>(next.app.snapshot.entry, "the bed: the next start shows the first screen"))
    }

    /** The next start over [e]'s stores, with nobody kept: that run, and the first screen it shows. */
    fun nextStart(e: Env): Bed {
        runCatching { e.app.close() }
        val next = RestoredStopRig.env(crypto, from = e)
        return Bed(next, assertIs<EntryScreen.FirstRun>(next.app.snapshot.entry, "the bed: the next start shows the first screen"))
    }

    /** The next start over [e]'s stores: the first screen it shows, with nobody kept. */
    fun nextStartsFirstScreen(e: Env): EntryScreen.FirstRun = nextStart(e).first

    /** The first screen right after the deletion with its late login, with nobody kept: it says the deletion's notice. */
    suspend fun deletionNoticeAlone(): Bed {
        val e = deletedWithALateLogin()
        val screen = assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: the deletion shows the first screen")
        assertEquals(CopyKey.ACCOUNT_DELETED_LATE_CAUGHT_ONE, screen.accountDeleted?.lateLine?.key, "the bed: it says the deletion's notice, with its late login")
        return Bed(e, screen)
    }

    /**
     * From the deletion's first screen, in place of the notice's Close: another account signed up at the same server, its
     * copy kept at rest. Then the next start, which keeps that account at its lock screen ([nextStartLocked]).
     */
    suspend fun signedUpInPlaceOfTheClose(): Env {
        val before = deletionNoticeAlone().e
        before.otherAccountKeptAtRest()
        return nextStartLocked(before)
    }

    /** The next start over [e]'s stores, with another account kept: that run, at its lock screen. */
    fun nextStartLocked(e: Env): Env {
        runCatching { e.app.close() }
        val next = RestoredStopRig.env(crypto, from = e)
        assertNotNull(next.app.snapshot.locked, "the bed: the next start keeps the other account, at its lock screen")
        return next
    }

    /**
     * Two deletions whose notices are owed, neither closed: the first run's account deleted with a late login, then the
     * other account signed up from that first screen and deleted the same way. Answers the first screen right after the
     * second deletion, which says its own notice.
     */
    suspend fun twoNoticesOwed(): Bed {
        val e = deletedWithALateLogin()
        e.otherAccountKeptAtRest()
        deletedWithALateLogin(over = e, email = OTHER)
        val screen = assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: the second deletion shows the first screen")
        assertEquals(OTHER, screen.accountDeleted?.email, "the bed: it says the second deletion's notice")
        return Bed(e, screen)
    }

    /**
     * [twoNoticesOwed], then a third account signed up at the same server under [THIRD], its copy kept at rest, and the next
     * start, at that account's lock screen ([nextStartLocked]).
     */
    suspend fun twoNoticesOwedLocked(): Env {
        val e = twoNoticesOwed().e
        e.otherAccountKeptAtRest(THIRD)
        return nextStartLocked(e)
    }

    /**
     * [inner], with the logout's answer chosen as the request goes out. As made, [inner] answers it, as [BearerTransport]
     * does: the server ended the session. While [unanswered], it gets no answer, as [LogoutUnanswered] gives it. After
     * [holdNext], the next logout waits, still out, until [release]: then it gets no answer, or [inner]'s where [release]
     * says so. That is a late answer, which comes after the person has moved on.
     */
    class LogoutAnswers(private val inner: WireTransport) : WireTransport by inner {
        /** While true, a logout gets no answer. */
        var unanswered = false

        /** The next logout's hold ([holdNext]); what [release] completes it with says whether [inner] answers it. */
        private var gate: CompletableDeferred<Boolean>? = null

        /** Whether a logout is out now, held until [release]. */
        var held = false
            private set

        /** The next logout waits until [release]. */
        fun holdNext() {
            gate = CompletableDeferred()
        }

        /** The held logout gets its answer now: [inner]'s where [answered], else none. */
        fun release(answered: Boolean = false) {
            assertTrue(held, "rig: a logout is held")
            assertNotNull(gate, "rig: a logout is held").complete(answered)
        }

        override fun open(origin: String, tokens: TokenSource?): WireClient = Answers(inner.open(origin, tokens))

        private inner class Answers(private val c: WireClient) : WireClient by c {
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                if (route != WireRoute.LOGOUT) return c.call(route, pathParams, query, bodyJson, authenticated, decode)
                val g = gate
                if (g != null) {
                    held = true
                    val answered = try {
                        g.await()
                    } finally {
                        held = false
                        gate = null
                    }
                    if (!answered) return WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
                } else if (unanswered) {
                    return WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
                }
                return c.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    /** One run of the app over [LogoutAnswers], and those answers. */
    class Run(val e: Env, val logout: LogoutAnswers)

    /**
     * A run over [from]'s server and stores (a restart: [from] is closed first), or a first run, made as
     * [RestoredStopRig.env] makes it but over [LogoutAnswers]. Where [held], the logout this start sends waits for
     * [LogoutAnswers.release]. Like any process made outside that env, its stop stops nothing.
     */
    fun runWithLogoutAnswers(from: Env? = null, held: Boolean = false): Run {
        val base = from ?: RestoredStopRig.env(crypto)
        runCatching { base.app.close() }
        base.server.sent.clear()
        val logout = LogoutAnswers(BearerTransport(mapOf(base.instance.origin to base.server)))
        if (held) logout.holdNext()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", logout,
            base.state, base.secure, crypto, { base.instance.now }, baked = null, storeBuild = false, stores = null,
            main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = base.files, keepsAtRest = { base.consent.on },
            contentStores = ContentStores(crypto, base.records, base.queue))
        val app = EngineAppApi(engine).also { it.start() }
        return Run(Env(base.instance, base.server, base.files, base.state, base.secure, base.records, base.queue, base.consent, app), logout)
    }

    /** The open account signs out from its vault, as the person does (the check's confirmation where it asks): the first screen. */
    suspend fun signedOutFrom(a: EngineAppApi): EntryScreen.FirstRun {
        val check = assertNotNull(a.signOutCheck(), "the bed: signed in")
        assertEquals(PlainResult.DONE, if (check.needsConfirmation) a.signOutConfirmed(check) else a.signOut(), "the bed: signed out")
        return assertIs<EntryScreen.FirstRun>(a.snapshot.entry, "the bed: the sign-out shows the first screen")
    }

    /** From the first screen of [e]: another account signed up at the same server under [address], its copy kept at rest. */
    suspend fun signUpAnother(e: Env, address: String = OTHER) = e.otherAccountKeptAtRest(address)

    /**
     * A first run's account, its copy kept at rest, signed out while its logout gets no answer: its server never confirmed
     * it, and the first screen says so. The run goes on with the logout answered again.
     */
    suspend fun signedOutUnconfirmed(): Run {
        val r = runWithLogoutAnswers()
        r.e.copyAtRest()
        r.logout.unanswered = true
        val first = signedOutFrom(r.e.app)
        r.logout.unanswered = false
        assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, first.notice, "the bed: the sign-out's notice")
        return r
    }

    /** [signedOutUnconfirmed], then another account signed up from that first screen under [address], its vault open. */
    suspend fun anotherSignedUpAfter(address: String = OTHER): Run {
        val r = signedOutUnconfirmed()
        r.e.otherAccountKeptAtRest(address)
        return r
    }

    /**
     * [signedOutUnconfirmed], then the same account signed in again at that server from that first screen with its
     * password: this device's entry there is the same one ([RestoredStopRig.signInAgain]). Its vault is open again.
     */
    suspend fun signedInAgainAfter(): Run {
        val r = signedOutUnconfirmed()
        assertEquals(SignInAnswer.DONE, r.e.signInAgain(), "the bed: the same account signs in again")
        assertEquals(AppPhase.UNLOCKED, r.e.app.snapshot.phase, "the bed: its vault is open again")
        return r
    }

    /**
     * [signOutCutPartWay], with the next start over [LogoutAnswers] and its logout held: that start finishes the sign-out on
     * this device and shows the first screen while the logout is still out. Answers that run.
     */
    suspend fun cutPartWayWithTheLogoutHeld(): Run {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        assertNotNull(e.app.keeper.session, "the bed: signed in")
        e.app.keeper.signOutUnderWay()
        val r = runWithLogoutAnswers(from = e, held = true)
        assertNull(r.e.app.keeper.session, "the bed: the start finished the sign-out on this device")
        assertTrue(r.logout.held, "the bed: its logout is still out")
        assertIs<EntryScreen.FirstRun>(r.e.app.snapshot.entry, "the bed: the start shows the first screen")
        return r
    }

    /**
     * [anotherSignedUpAfter], then the other account's sign-out cut part-way by a stop, and the next start with its logout
     * held ([cutPartWayWithTheLogoutHeld]'s way): the first account's sign-out is owed at rest, and the other's logout is
     * still out. Answers that run.
     */
    suspend fun anotherCutPartWayWithTheLogoutHeld(): Run {
        val before = anotherSignedUpAfter()
        assertNotNull(before.e.app.keeper.session, "the bed: the other account is signed in")
        before.e.app.keeper.signOutUnderWay()
        val r = runWithLogoutAnswers(from = before.e, held = true)
        assertNull(r.e.app.keeper.session, "the bed: the start finished the other account's sign-out on this device")
        assertTrue(r.logout.held, "the bed: its logout is still out")
        assertIs<EntryScreen.FirstRun>(r.e.app.snapshot.entry, "the bed: the start shows the first screen")
        return r
    }

    /** Forget this server from the open vault of [e], confirmed where it asks first: the first screen it shows. */
    suspend fun forgetThisServer(e: Env): EntryScreen.FirstRun {
        val tapped = assertNotNull(e.app.snapshot.instance, "the bed: the server on show")
        val r = e.app.instance.forgetServer(tapped)
        if (r != PlainResult.DONE) {
            val check = assertNotNull(e.app.instance.forgetServerCheck(tapped), "the bed: the forget asks first ($r)")
            assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(check), "the bed: the forget is confirmed")
        }
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase, "the bed: at the first screen")
        return assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: on the first screen")
    }

    /**
     * The server ends the session kept in [e] (its bell's revoked frame, as EngineRestoredStopLockedTest ends it), and the
     * person takes Sign in again on that lock screen: the first screen, which says the server signed the account out.
     */
    fun signedOutByTheServer(e: Env): EntryScreen.FirstRun {
        val s = assertNotNull(e.app.keeper.session, "the bed: signed in")
        e.app.bellRevoked(s.origin, s.userId)
        val locked = assertNotNull(e.app.snapshot.locked, "the bed: the server's end shows the lock screen")
        assertTrue(locked.signedOutByServer, "the bed: which says the server signed the account out")
        e.app.signInAgain(locked)
        val first = assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: Sign in again shows the first screen")
        assertEquals(FirstRunNotice.SIGNED_OUT_BY_SERVER, first.notice, "the bed: it says the server signed the account out")
        return first
    }

    /**
     * [signOutNotConfirmedOverTheNotice], then a third account signed up from that first screen under [THIRD], and the next
     * start, at that account's lock screen ([nextStartLocked]): the deletion's notice is owed, and so is the other
     * account's sign-out its server did not confirm.
     */
    suspend fun bothNoticesOwedLocked(): Env {
        val e = signOutNotConfirmedOverTheNotice().e
        e.otherAccountKeptAtRest(THIRD)
        return nextStartLocked(e)
    }

    /** A first run's account, its copy kept at rest, signed out with its logout answered: the server ended the session. */
    suspend fun signedOutConfirmed(): Bed {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val first = signedOutFrom(e.app)
        assertNull(first.notice, "the bed: the first screen says nothing of the sign-out")
        return Bed(e, first)
    }

    /**
     * "Switch to" another server's invitation, as EngineRestoredStopSwitchTest and EngineInviteOtherServerTest make it:
     * a device whose account at [home] came through Alice's connect link, and Carol's invite to [other]. The switch is a
     * sign-out here and then the invite's journey there (EngineLinks' switchTo). [start] makes the next process over the
     * same stores, its logout answered by [logout].
     */
    inner class Switch(val home: LinkServer, val other: LinkServer, val alice: LinkPerson, val carol: LinkPerson) {
        private val state = MemoryDeviceState()
        private val secure = MemoryDeviceState()
        private val files = RestoredStopRig.Files()
        private var self: EngineAppApi? = null

        /** The logout answers of the process on show. */
        lateinit var logout: LogoutAnswers
            private set

        /** The process on show. */
        val app: EngineAppApi get() = assertNotNull(self, "rig: the switch's world has started")

        private fun asApp(server: LinkServer): WireClient = object : WireClient {
            override val origin: String = server.instance.origin
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

            override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

            private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                val caller = self?.keeper?.session?.takeIf { it.origin == server.instance.origin }?.userId
                return server.client(caller).passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }

        /** A process over this world's stores: the first, or the next start once the one on show is closed. */
        fun start() {
            self?.let { runCatching { it.close() } }
            val answers = LogoutAnswers(BearerTransport(mapOf(home.instance.origin to asApp(home), other.instance.origin to asApp(other))))
            logout = answers
            EngineAppApi(
                AppEngine(AppPlatform.ANDROID, "Pixel", answers, state, secure, crypto, { home.instance.now }, baked = null, storeBuild = false,
                    stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = files),
            ).also {
                self = it
                it.linksFlow.answersPollMs = Long.MAX_VALUE
                it.start()
            }
        }

        private suspend fun link(p: LinkPerson): String =
            assertIs<CreateOutcome.Created>(p.flows.create("connect", 60 * 60 * 1000L, emptyList())).link.url

        /** From an invite's join screen: [email] signs up there as [name] and confirms the kit, its vault open. */
        private suspend fun joinAndSignUp(email: String, name: String) {
            val a = app
            assertEquals(ServerResult.DONE, a.entry.joinFromInvite(a.at()), "the bed: the invite's join")
            assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true), "the bed: the address")
            assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"), "the bed: the code")
            assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", name, STRONG, true)), "the bed: the account is made")
            val kit = a.at<EntryScreen.Kit>()
            val doc = assertNotNull(a.kit.kitDocument(kit.kit), "the bed: the kit's document")
            a.kit.proceedToConfirm(kit.kit)
            val confirm = a.at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }), "the bed: the kit is confirmed")
            assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the bed: its vault is open")
        }

        /** Signed in at [home] through Alice's connect link, as bob@example.com. */
        suspend fun signedInAtHome() {
            val a = app
            a.entry.openInviteEntry(a.at())
            assertEquals(InviteResult.DONE, a.entry.submitInvite(a.at(), link(alice), PayloadSource.SCANNED), "the bed: Alice's link")
            joinAndSignUp("bob@example.com", "Bob")
        }

        /**
         * Carol's invite opened, and "Switch to" taken while the logout here gets no answer: the sign-out at [home] is not
         * confirmed. Then dee@example.com signs up at [other] on the invite's journey, its vault open.
         */
        suspend fun switchedUnconfirmed() {
            val a = app
            assertEquals(InviteResult.DONE, a.links.openInvite(link(carol), PayloadSource.SCANNED), "the bed: Carol's invite")
            val ask = assertIs<OpenedInvite.OtherInstance>(a.snapshot.account?.opened, "the bed: an invite to another server")
            logout.unanswered = true
            assertEquals(ServerResult.DONE, a.links.switchInstance(ask), "the bed: the switch")
            logout.unanswered = false
            assertNull(a.keeper.session, "the bed: signed out at home")
            a.at<EntryScreen.JoinInvite>()
            joinAndSignUp("dee@example.com", "Dee")
            assertEquals(other.instance.origin, a.keeper.session?.origin, "the bed: signed in at the other server")
        }

        /** The lock screen this start shows, unlocked with the account's password: its vault is open. */
        suspend fun unlocked() {
            val locked = assertNotNull(app.snapshot.locked, "the bed: the next start keeps the other server's account, at its lock screen")
            assertEquals(VaultUnlockResult.DONE, app.unlock(locked, STRONG), "the bed: unlocked")
        }
    }

    /** [Switch]'s world, its first process started. */
    suspend fun switchWorld(): Switch {
        val home = LinkServer(crypto)
        val other = LinkServer(crypto, FakeInstance(crypto, origin = "https://b.example"))
        val alice = LinkPerson(crypto, home, 1, "11111111-1111-4111-8111-111111111111", "Alice").start()
        val carol = LinkPerson(crypto, other, 3, "33333333-3333-4333-8333-333333333333", "Carol").start()
        return Switch(home, other, alice, carol).also { it.start() }
    }

    /** The Master password a kit recovery chooses ([recoveredAfterAnUnconfirmedSignOut]), as EngineKeptAccountLateTest's. */
    private val replacement = "a brand new Master password 7"

    /**
     * One device over [client] at [origin], apart from [RestoredStopRig.env]'s, as EngineKeptAccountLateTest makes it: its
     * logout answered by [logout], its state at rest in [state]. [start] makes the process on show: the first, or the next
     * start once the one on show is closed.
     */
    inner class Device(origin: String, client: WireClient, private val clock: () -> Long) {
        val state = MemoryDeviceState()
        private val secure = MemoryDeviceState()
        private val files = RestoredStopRig.Files()
        val logout = LogoutAnswers(BearerTransport(mapOf(origin to client)))
        private var self: EngineAppApi? = null

        /** The process on show. */
        val app: EngineAppApi get() = assertNotNull(self, "rig: the device has started")

        /** A process over this device's stores. */
        fun start() {
            self?.let { runCatching { it.close() } }
            self = EngineAppApi(
                AppEngine(AppPlatform.ANDROID, "Pixel 9", logout, state, secure, crypto, clock, baked = null, storeBuild = false, stores = null,
                    main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = files),
            ).also {
                it.linkPollMs = Long.MAX_VALUE
                it.start()
            }
        }

        /** The open account signs out while its logout gets no answer: the first screen says its server did not confirm it. */
        suspend fun signedOutUnconfirmed() {
            logout.unanswered = true
            val first = signedOutFrom(app)
            logout.unanswered = false
            assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, first.notice, "the bed: the sign-out's notice")
        }
    }

    /** The kit on show, confirmed as the person types its groups: answers the kit's document. */
    private suspend fun kitConfirmed(a: EngineAppApi): KitDocument {
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit), "the bed: the kit's document")
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }), "the bed: the kit is confirmed")
        return doc
    }

    /**
     * (fx-1b-a)'s bed: a device over a [FakeInstance] that answers everything itself; a sign-up there through the kit, its
     * sign-out with no answer to the logout, and then the account's kit recovery on this device, as
     * EngineKeptAccountLateTest and EngineKitRecoveryTest take it: the kit scanned, the recovery confirmed, a new Master
     * password the server took, the new kit confirmed. The vault is open.
     */
    suspend fun recoveredAfterAnUnconfirmedSignOut(): Device {
        val server = FakeInstance(crypto)
        val d = Device(server.origin, server) { server.now }
        d.start()
        val a = d.app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"), "the bed: the server's address")
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()), "the bed: the server is trusted")
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()), "the bed: a sign-up begins there")
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), EMAIL, true), "the bed: the address")
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"), "the bed: the code")
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", STRONG, true)), "the bed: the account is made")
        val doc = kitConfirmed(a)
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the bed: its vault is open")
        d.signedOutUnconfirmed()
        a.entry.openSignIn(a.at())
        a.entry.openForgot(a.at())
        a.entry.openKitEntry(a.at())
        assertEquals(KitScanResult.DONE, a.entry.submitKit(a.at(), doc.qrPayload, PayloadSource.SCANNED), "the bed: the kit is scanned")
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it), "the bed: the server is trusted") }
        assertEquals(KitRecoverResult.DONE, a.entry.confirmKitRecovery(a.at()), "the bed: the recovery is confirmed")
        assertEquals(ReplacePasswordResult.DONE, a.entry.chooseReplacementPassword(a.at(), replacement), "the bed: the server took the new Master password")
        kitConfirmed(a)
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the bed: the vault is open again")
        return d
    }

    /** What a device made through a link at [server] sees there: the sessions its sign-up opened. */
    private class SessionsSeen : SessionSink {
        val sessions = ArrayList<EstablishedSession>()
        override suspend fun established(session: EstablishedSession) { sessions += session }
    }

    /** From the first screen of [d]: a link made on [other], scanned here and approved there, then the password. The vault is open. */
    private suspend fun linkedFrom(d: Device, other: WireDeviceLinks) {
        val a = d.app
        a.entry.openSignIn(a.at())
        a.entry.openLinkDevice(a.at())
        val shown = assertIs<ExistingStep.Shown>(other.create(), "the bed: the other device shows a link")
        assertEquals(DeviceLinkScanResult.DONE, a.entry.submitDeviceLink(a.at(), shown.url, PayloadSource.SCANNED), "the bed: the link is scanned here")
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it), "the bed: the server is trusted") }
        val fixed = assertIs<ExistingStep.ClaimFixed>(other.advance(shown), "the bed: the other device sees the claim")
        assertTrue(a.entryFlow.pollDeviceLink(), "the bed: the code comes")
        val code = a.at<EntryScreen.LinkDeviceCode>().code
        val type = assertIs<ExistingStep.TypeDigits>(other.advance(fixed), "the bed: the other device asks for the code")
        assertIs<ExistingStep.Approved>(other.approve(assertIs<ExistingStep.Approvable>(other.typeDigits(type, code), "the bed: the code matches")), "the bed: the other device approves")
        assertTrue(!a.entryFlow.pollDeviceLink(), "the bed: the poll stops at the password")
        assertEquals(LinkPasswordResult.DONE, a.entry.submitLinkPassword(a.at(), STRONG), "the bed: the password")
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the bed: the vault is open")
    }

    /**
     * (fx-1b-b)'s bed: a device over [DeviceLinkServer] whose account came through a device link made and approved on
     * another device that holds the registered account, as EngineDeviceLinkTest and EngineKeptAccountLateTest make them; its
     * sign-out with no answer to the logout, and then a second device link on this device, which this device's state knows
     * as a new device entry. The vault is open.
     */
    suspend fun linkedAgainAfterAnUnconfirmedSignOut(): Device {
        val instance = FakeInstance(crypto)
        val server = DeviceLinkServer(instance)
        val eState = MemoryDeviceState()
        val eTrust = instance.pinnedTrust(eState)
        val sink = SessionsSeen()
        val onboarding = WireOnboarding(instance.origin, server.client(null), eTrust, KnownDevices(eState, crypto), sink, crypto, eState, "desktop", "Laptop",
            { instance.now }, work = Dispatchers.Unconfined)
        onboarding.signupStart(EMAIL, true)
        val ticket = assertIs<SignupVerify.Ticket>(onboarding.signupVerify(EMAIL, "482915"), "rig: the other device's code")
        val reg = assertIs<Registration.Registered>(onboarding.register(RegistrationAuth.Ticket(ticket),
            RegistrationForm(EMAIL, "Alice", STRONG.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Laptop", "desktop")), "rig: the other device's account")
        instance.account(EMAIL).recoveryConfirmed = true
        val session = sink.sessions.single()
        val acct = LinkAccount.of(session, "Alice", StoredAccountState(reg.userId, session.account.uvk, server.client(reg.userId), crypto, eState))
        val other = WireDeviceLinks({ server.client(reg.userId, it) }, eTrust, eState, crypto, { instance.now }, { acct }, KnownDevices(eState, crypto), sink,
            { _, _ -> }, "Laptop", "desktop")
        val d = Device(instance.origin, server.client(null)) { instance.now }
        d.start()
        linkedFrom(d, other)
        d.signedOutUnconfirmed()
        linkedFrom(d, other)
        return d
    }

    companion object {
        /** The other account's address. */
        const val OTHER = "bo@example.com"

        /** A third account's address, for a bed that keeps one more account at the same server. */
        const val THIRD = "cy@example.com"

        /** The editor's line, as the first screen says it. */
        val EDITOR_LINE: String = CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT.english

        /**
         * The key at rest of the sign-out's mark, written out as the engine names it (EngineAppApi's SIGN_OUT_MARK_KEY), so
         * that a case reading it compiles on a tree whose engine keeps no such mark.
         */
        const val SIGN_OUT_MARK_AT_REST = "ovh.app.signoutmark"

        /** How an entry of that mark begins while its sign-out is under way, as the engine writes it. */
        const val UNDER_WAY_AT_REST = "underway|"
    }
}
