package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitDocument
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.TokenSource
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.KeptSession
import io.silencelen.andvari.core.client.session.WireTransport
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
 * Beds for the mark at rest of a sign-out its server did not confirm, across the roads that change what this device keeps
 * of an account at a server: the forgetting of the server, a recovery of the account here, its confirmed deletion, a
 * sign-in on another device entry, a device link, and a deletion that a start finishes. Its pieces are those of
 * [EditorLineOverTheDeletionNoticeRig] (whose sign-out from the vault it uses), EngineKitRecoveryTest and
 * EngineDeletionNoticeOutlivesTheProcessTest, with one change: it holds only one logout, the first after
 * [FirstLogoutHeld.holdNext]. Every other request goes on at once, a later logout included, so nothing else waits on the
 * one it holds.
 */
internal class SignOutMarkRoadsRig {
    val crypto = createCryptoProvider()

    /** The beds this rig shares: the sign-out from the vault, as the person takes it, and the second device link. */
    val notices = EditorLineOverTheDeletionNoticeRig()

    /**
     * [inner], with the logout's answer chosen as the request goes out. As made, [inner] answers it, as [BearerTransport]
     * does: the server ended the session. While [unanswered], it gets no answer. After [holdNext], the next logout waits,
     * still out, until [release]: then it gets no answer, or [inner]'s where [release] says so. A logout sent while that
     * one waits is answered at once, as one sent before.
     */
    class FirstLogoutHeld(private val inner: WireTransport) : WireTransport by inner {
        /** While true, a logout gets no answer. */
        var unanswered = false

        /** The next logout's hold ([holdNext]); what [release] completes it with says whether [inner] answers it. */
        private var gate: CompletableDeferred<Boolean>? = null

        /** Whether the held logout is out now. */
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
                if (unanswered) return WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
                val g = gate
                if (g == null || held) return c.call(route, pathParams, query, bodyJson, authenticated, decode)
                held = true
                val answered = try {
                    g.await()
                } finally {
                    held = false
                    gate = null
                }
                if (!answered) return WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
                return c.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    /** [inner], whose request of [route] waits at [gate] once [reached] says it came; every other request goes on at once. */
    class HeldRoute(private val inner: FakeInstance, private val route: WireRoute) : WireClient by inner {
        val reached = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (route == this.route) {
                reached.complete(Unit)
                gate.await()
            }
            return inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
        }
    }

    /** One run of the app over [FirstLogoutHeld], and its logout. */
    class Run(val e: Env, val logout: FirstLogoutHeld)

    /**
     * The next start over [from]'s server and stores ([from] closed first), made as [RestoredStopRig.env] makes it but over
     * [FirstLogoutHeld], with its next logout held. Like any process made outside that env, its stop stops nothing.
     */
    fun nextStartWithTheLogoutHeld(from: Env): Run {
        runCatching { from.app.close() }
        from.server.sent.clear()
        val logout = FirstLogoutHeld(BearerTransport(mapOf(from.instance.origin to from.server)))
        logout.holdNext()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", logout,
            from.state, from.secure, crypto, { from.instance.now }, baked = null, storeBuild = false, stores = null,
            main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = from.files, keepsAtRest = { from.consent.on },
            contentStores = ContentStores(crypto, from.records, from.queue))
        val app = EngineAppApi(engine).also { it.start() }
        return Run(Env(from.instance, from.server, from.files, from.state, from.secure, from.records, from.queue, from.consent, app), logout)
    }

    /**
     * A first run's account, its copy kept at rest, and its sign-out cut part-way by a stop (the sign-out's first durable
     * step, then the process closed); then the next start, which finishes the sign-out on this device and shows the first
     * screen while its logout is held ([nextStartWithTheLogoutHeld]). Answers that run, and the session it signed out.
     */
    suspend fun cutPartWayWithTheLogoutHeld(): Pair<Run, KeptSession> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val s = assertNotNull(e.app.keeper.session, "the bed: signed in")
        e.app.keeper.signOutUnderWay()
        val r = nextStartWithTheLogoutHeld(e)
        assertNull(r.e.app.keeper.session, "the bed: the start finished the sign-out on this device")
        assertTrue(r.logout.held, "the bed: its logout is still out")
        assertIs<EntryScreen.FirstRun>(r.e.app.snapshot.entry, "the bed: the start shows the first screen")
        return r to s
    }

    /**
     * The account open in [e] is deleted, its question answered with its password: the server takes the deletion, as
     * [RestoredStopRig]'s server answers its two requests for EngineDeletionNoticeOutlivesTheProcessTest, with nothing
     * late. Answers what the deletion came to, or null where a stop cut it.
     */
    suspend fun deleteTheAccount(e: Env): DeletionResult? {
        val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId, "the bed: the account's own vault")
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "the bed: the deletion's question opens")
        val question = assertNotNull(e.app.snapshot.account?.deletion, "the bed: the deletion's question is on show")
        return runCatching { e.app.settings.deleteAccount(question, EMAIL, STRONG, null) }.getOrNull()
    }

    /**
     * One device over [client] at [origin], apart from [RestoredStopRig.env]'s, as EngineKeptAccountLateTest makes it: its
     * logout answered by [logout], its state at rest in [state]. [start] makes the process on show: the first, or the next
     * start once the one on show is closed.
     */
    inner class Device(origin: String, client: WireClient, private val clock: () -> Long) {
        val state = MemoryDeviceState()
        private val secure = MemoryDeviceState()
        private val files = RestoredStopRig.Files()
        val logout = FirstLogoutHeld(BearerTransport(mapOf(origin to client)))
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
            val first = notices.signedOutFrom(app)
            logout.unanswered = false
            assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, first.notice, "the bed: the sign-out's notice")
        }
    }

    /** The kit on show, confirmed as the person types its groups: answers the kit's document. */
    suspend fun kitConfirmed(a: EngineAppApi): KitDocument {
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit), "the bed: the kit's document")
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }), "the bed: the kit is confirmed")
        return doc
    }

    /** From the first screen of [d]: a sign-up at its server under [address], through the kit. Its vault is open; answers the kit's document. */
    suspend fun signedUpWithTheKit(d: Device, address: String = "h.example"): KitDocument {
        val a = d.app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), address), "the bed: the server's address")
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()), "the bed: the server is trusted")
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()), "the bed: a sign-up begins there")
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), EMAIL, true), "the bed: the address")
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"), "the bed: the code")
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", STRONG, true)), "the bed: the account is made")
        val doc = kitConfirmed(a)
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the bed: its vault is open")
        return doc
    }

    /** From the first screen of [a]: the kit [doc] scanned for a lost master password and the recovery confirmed. The new password's screen. */
    suspend fun kitRecoveryToTheNewPassword(a: EngineAppApi, doc: KitDocument): EntryScreen.ReplacePassword {
        a.entry.openSignIn(a.at())
        a.entry.openForgot(a.at())
        a.entry.openKitEntry(a.at())
        assertEquals(KitScanResult.DONE, a.entry.submitKit(a.at(), doc.qrPayload, PayloadSource.SCANNED), "the bed: the kit is scanned")
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it), "the bed: the server is trusted") }
        assertEquals(KitRecoverResult.DONE, a.entry.confirmKitRecovery(a.at()), "the bed: the recovery is confirmed")
        return a.at()
    }

    companion object {
        /** The master password a kit recovery here chooses, as EngineKeptAccountLateTest's. */
        const val REPLACEMENT = "a brand new Master password 7"

        /** An older device entry of an account there than the one in use. */
        const val EARLIER = "0f0f0f0f-0000-4000-8000-00000000000d"

        /** The key at rest of the sign-out's mark, as the engine names it ([EditorLineOverTheDeletionNoticeRig.SIGN_OUT_MARK_AT_REST]). */
        const val MARK = EditorLineOverTheDeletionNoticeRig.SIGN_OUT_MARK_AT_REST

        /** How an entry of that mark begins while its notice is owed, as the engine writes it. */
        const val OWED = "unconfirmed|"
    }
}
