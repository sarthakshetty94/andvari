package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.MOVED
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.THERE
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.onShow
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.pinnedThere
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.link.CreateOutcome
import io.silencelen.andvari.core.client.link.LinkPerson
import io.silencelen.andvari.core.client.link.LinkServer
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The rig of the cases over what a yes may delete. Every question whose yes deletes logins that autofill caught is staged
 * here over the real engine, with one such login waiting: signing out, switching to another server's invitation, "Forget
 * this server", forgetting the server at a moved server's new address, forgetting the account after a deletion with no
 * answer, forgetting an earlier account, removing an account held as its server's operator, and deleting the account.
 * [Question] asks and answers each through one set of calls, so one case reads the same over all of them. The rig calls
 * what an app's screens call, and writes what the phone's autofill writes.
 */
internal object TheVeryEntriesRig {
    val crypto = createCryptoProvider()

    /** The time at which every server and phone of these rigs starts. */
    private val now: Long = FakeInstance(crypto).now

    /** The app that the logins are caught in, as its site. */
    val shop: String = assertNotNull(ContentCapture.appSite("com.example.shop"))

    /**
     * One question and its yes. [of]: the account whose logins the yes deletes, as (origin, user id). [counted]: the entry
     * that waits when the question is first put. [file]: another login waits for that account, by the road it takes there;
     * its entry's id. [ask]: the question on show now, and [caughtLogins]: how many logins it says go (null: it can't
     * tell). [yes]: the answer to a question that [ask] gave; [refused]: what it answers where that question no longer
     * holds, [done]: where it does. [process]: what it runs in (null over the invitation's two servers). [again]: the
     * question that the person comes to in the app's next process, which counts the same login; null where nothing asks
     * about it any more.
     */
    class Question(
        val process: Process?,
        val queue: InMemorySaveQueue,
        val of: Pair<String, String>,
        val counted: String,
        val file: () -> String,
        val ask: suspend () -> Any,
        val caughtLogins: (Any) -> Int?,
        val yes: suspend (Any) -> Any?,
        val refused: Any,
        val done: Any,
        val again: suspend (next: Env) -> Question? = { null },
    ) {
        val e: Env get() = assertNotNull(process, "rig: a process with stores that can stop").e

        /** The name of the copy at rest of the account whose logins the yes deletes. */
        val copy: String get() = EngineVault.cacheName(e.app, of.first, of.second)

        /** The ids of the logins that wait now, whoever's they are. */
        fun waiting(): Set<String> = queue.entries().keys

        /** A login filed for the same account by hand, as autofill files one when it read the key just before the end began. */
        fun fileByHand(): String = queue.filedFor(of.first, of.second)
    }

    // ---- what autofill writes ----

    /** Autofill catches a login of [shop] for the account signed in, sealed to the key the app published: its entry's id. */
    fun Env.catches(password: String): String {
        val before = queue.entries().keys
        assertEquals(SaveQueued.QUEUED, ContentCapture.queue(queue, crypto, shop, "caught@example.com", password, instance.now), "rig: autofill takes the login")
        return (queue.entries().keys - before).single()
    }

    /** An entry filed for [userId] at [origin], as its outside reads, with its time; its seal is not one that opens. Its id. */
    fun InMemorySaveQueue.filedFor(origin: String, userId: String): String {
        val id = SaveQueue.newId(crypto)
        val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA", caughtAtMs = now))
        assertTrue(add(id, bytes), "rig: the entry waits")
        return id
    }

    /** A passkey that the AutoFill extension made for [userId] at [origin], as its outside reads. Its id. */
    fun InMemorySaveQueue.passkeyFor(origin: String, userId: String): String {
        val id = PasskeyQueue.newId(crypto)
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertNotNull(PasskeyQueue.outside(bytes), "rig: the outside reads")
        assertTrue(add(id, bytes), "rig: the passkey waits")
        return id
    }

    // ---- processes and what they hold ----

    /**
     * Autofill's logins and the published key as one process of the app reads and writes them: once that process ended at a
     * write ([stop]) it removes no login and publishes no key. [unreadable]: the store can't be read now.
     */
    class LoginsOfAProcess(private val inner: InMemorySaveQueue, private val stop: RestoredStopRig.Stop) : SaveQueueStore by inner {
        var unreadable = false

        override fun entries(): Map<String, ByteArray> = if (unreadable) throw IllegalStateException("the store can't be read now") else inner.entries()

        override fun remove(id: String) {
            if (stop.stopped) throw IllegalStateException("the process ended before the login went")
            inner.remove(id)
        }

        override fun publish(bytes: ByteArray?) {
            if (stop.stopped) throw IllegalStateException("the process ended before the key was written")
            inner.publish(bytes)
        }

        override fun count(): Int = entries().size
    }

    /** The copies at rest as one process of the app deletes them: once that process ended at a write ([stop]) it deletes none. */
    class FilesOfAProcess(private val inner: RestoredStopRig.Files, private val stop: RestoredStopRig.Stop) : VaultCacheFiles by inner {
        override fun delete(fileName: String): Boolean =
            if (stop.stopped) throw IllegalStateException("the process ended before the copy went") else inner.delete(fileName)
    }

    /** A first process [e], and autofill's logins as it reads them. */
    class Process(val e: Env, val logins: LoginsOfAProcess)

    /** As [RestoredStopRig.env] makes a first process, reading autofill's logins as [LoginsOfAProcess] does; [passkeys]: the extension's passkeys. */
    fun process(passkeys: SaveQueueStore = SaveQueueStore.None): Process {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val logins = LoginsOfAProcess(queue, stop)
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = FilesOfAProcess(files, stop), keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, records, logins, passkeys = passkeys),
            keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return Process(Env(instance, server, files, state, secure, records, queue, consent, app, stop), logins)
    }

    /** [next], the process after one that ended, with what it holds. */
    private fun after(next: Env): Process = Process(next, LoginsOfAProcess(next.queue, next.stop))

    /**
     * A vault open with its copy at rest, which holds a login for [shop]; autofill then catches another password of it, which
     * waits for the person's answer (a password typed in an app replaces a saved one by itself only where that app may be
     * filled without asking). The id of what waits.
     */
    suspend fun Env.openWithOneCaught(): String {
        copyAtRest()
        val c = assertNotNull(app.content, "rig: the vault is open")
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Shop", "caught@example.com", "old", listOf(shop), "", "", false), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        return catches("first")
    }

    /** The server answers the deletion's preview and its request. */
    fun Env.serverTakesTheDeletion() {
        val personal = assertNotNull(app.keeper.established?.account?.personalVaultId, "rig: an account with a vault of its own")
        server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
    }

    /** The server's next card, signed: its address is [origin], and it names [operator] with the signing key [key] as its operator. */
    private fun Env.nextCard(origin: String, operator: String, key: ByteArray) {
        val s = instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), origin, "Home", s.kind,
                operator, Bytes.toB64(key), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
    }

    /** The newest card names the open account as its server's operator, and this phone reads it now: the account is held. */
    suspend fun Env.hold() {
        val me = assertNotNull(app.keeper.session, "rig: signed in").userId
        nextCard(instance.origin, me, assertNotNull(app.keeper.established, "rig: the vault is open").account.signing.publicKey)
        app.instancePart.refresh()
    }

    /** The held account's card on the first screen. */
    fun Env.heldCard(): HeldOperatorAccount = assertNotNull(app.at<EntryScreen.FirstRun>().heldAsOperator, "rig: the account is held")

    /** A vault kept under Recently removed, with no change parked in it. */
    fun kept(id: String): HeldVaultRecord =
        HeldVaultRecord(WireVault(id, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, emptyList(), Long.MAX_VALUE)

    /**
     * An account made here and signed out, then deleted and made again under the same address on another device: the earlier
     * account, as (origin, user id). [meanwhile] is what waits for it before the person signs in. The sign-in is refused with
     * the offer to forget it, and the second step is on show.
     */
    suspend fun Env.confirmingTheEarlierAccount(meanwhile: (origin: String, earlier: String) -> Unit): Pair<String, String> {
        signUp()
        val (origin, earlier) = account()
        assertEquals(PlainResult.DONE, app.signOut(), "rig: signed out")
        instance.accounts.remove(EMAIL)
        RestoredStopRig.env(crypto, from = this, otherDevice = true).signUp()
        meanwhile(origin, earlier)
        assertEquals(SignInAnswer.IDENTITY_FAULT, signInAgain(), "rig: the server serves another account under that address")
        askToForgetTheEarlierAccount()
        return origin to earlier
    }

    /** The offer to forget the earlier account is taken, and its second step is on show. */
    private fun Env.askToForgetTheEarlierAccount() {
        assertTrue(app.entry.askToForgetEarlierAccount(assertNotNull(app.snapshot.earlierAccount, "rig: the offer stands")))
        assertTrue(assertNotNull(app.snapshot.earlierAccount).confirming, "rig: the second step is on show")
    }

    // ---- the questions ----

    /** No [Question.again]: a sign-out that the app's stop cut is finished by the next start, wherever it was cut. */
    suspend fun signingOut(p: Process = process()): Question = overTheSignOut(p, p.e.openWithOneCaught())

    private fun overTheSignOut(p: Process, counted: String): Question {
        val e = p.e
        return Question(
            p, e.queue, e.account(), counted, { e.catches("another") },
            ask = { assertNotNull(e.app.signOutCheck(), "rig: signed in") },
            caughtLogins = { (it as SignOutCheck).caughtLogins },
            yes = { e.app.signOutConfirmed(it as SignOutCheck) },
            refused = PlainResult.UNSENT_NOT_CONFIRMED, done = PlainResult.DONE,
        )
    }

    suspend fun forgettingTheServer(p: Process = process()): Question = overTheServer(p, p.e.openWithOneCaught())

    private fun overTheServer(p: Process, counted: String): Question {
        val e = p.e
        return Question(
            p, e.queue, e.account(), counted, { e.catches("another") },
            ask = { assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance, "rig: the server on show")), "rig: it can be forgotten") },
            caughtLogins = { (it as ForgetServerCheck).caughtLogins },
            yes = { e.app.instance.forgetServerConfirmed(it as ForgetServerCheck) },
            refused = PlainResult.STALE, done = PlainResult.DONE,
            again = { next -> if (next.app.snapshot.instance == null) null else overTheServer(after(next), counted) },
        )
    }

    /**
     * The server at the moved server's new address, which this device pins already and where it holds another account's copy:
     * as [ForgettingRoadsNoteRig.bed] stages it, in a process whose end stops what the app writes, removes and publishes.
     */
    suspend fun forgettingTheServerAtTheNewAddress(p: Process = process()): Question {
        val e = p.e
        e.copyAtRest()
        val pins = PinStore(e.state)
        pins.put(assertNotNull(pins.get(e.server.origin), "rig: the server is pinned").copy(origin = MOVED, instanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"))
        e.files.open(EngineVault.cacheName(e.app, MOVED, THERE), THERE).close()
        e.app.noteHeld(MOVED, THERE)
        e.nextCard(MOVED, "99999999-9999-4999-8999-999999999999", e.instance.operatorSign.publicKey)
        return overTheNewAddress(p, pins, e.queue.filedFor(MOVED, THERE))
    }

    private suspend fun overTheNewAddress(p: Process, pins: PinStore, counted: String): Question {
        val e = p.e
        val b = ForgettingRoadsNoteRig.Bed(e, pins)
        b.pinnedThere()
        return Question(
            p, e.queue, MOVED to THERE, counted, { e.queue.filedFor(MOVED, THERE) },
            ask = { assertNotNull(e.app.instance.forgetServerAtNewAddressCheck(b.onShow()), "rig: it can be forgotten") },
            caughtLogins = { (it as ForgetServerCheck).caughtLogins },
            yes = { e.app.instance.forgetServerAtNewAddressConfirmed(it as ForgetServerCheck) },
            refused = PlainResult.STALE, done = PlainResult.DONE,
            again = { next ->
                val left = PinStore(next.state)
                if (left.get(MOVED) == null) null
                else {
                    next.unlock()
                    overTheNewAddress(after(next), left, counted)
                }
            },
        )
    }

    /** The account whose deletion got no answer. */
    suspend fun forgettingAfterAnUnansweredDeletion(p: Process = process()): Question {
        val counted = p.e.openWithOneCaught()
        val (origin, userId) = p.e.account()
        p.e.app.accountSettingsPart.setDeletionOutcomeUnknown(origin, userId, true)
        return overTheUnansweredDeletion(p, counted)
    }

    private fun overTheUnansweredDeletion(p: Process, counted: String): Question {
        val e = p.e
        return Question(
            p, e.queue, e.account(), counted, { e.catches("another") },
            ask = { assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands") },
            caughtLogins = { (it as ForgetUnknownDeletion).caughtLogins },
            yes = { e.app.forgetAfterUnknownDeletion(it as ForgetUnknownDeletion) },
            refused = PlainResult.STALE, done = PlainResult.DONE,
            // Where the app stopped before the session went, the account is signed in still, and its sign-out asks as well.
            again = { next ->
                if (next.app.forgetAfterUnknownDeletionCheck() != null) overTheUnansweredDeletion(after(next), counted)
                else if (next.app.keeper.session != null) overTheSignOut(after(next), counted)
                else null
            },
        )
    }

    suspend fun forgettingAnEarlierAccount(p: Process = process()): Question {
        var counted = ""
        val earlier = p.e.confirmingTheEarlierAccount { o, u -> counted = p.e.queue.filedFor(o, u) }
        return overTheEarlierAccount(p, earlier, counted)
    }

    private fun overTheEarlierAccount(p: Process, earlier: Pair<String, String>, counted: String): Question {
        val e = p.e
        return Question(
            p, e.queue, earlier, counted, { e.queue.filedFor(earlier.first, earlier.second) },
            ask = { assertNotNull(e.app.snapshot.earlierAccount, "rig: the confirmation is on show") },
            caughtLogins = { (it as EarlierAccountKnown).caughtLogins },
            yes = { e.app.entry.forgetEarlierAccount(it as EarlierAccountKnown) },
            refused = ForgetEarlierResult.NOT_CONFIRMED, done = ForgetEarlierResult.FORGOTTEN,
            again = { next ->
                if (next.signInAgain() != SignInAnswer.IDENTITY_FAULT) null
                else {
                    next.askToForgetTheEarlierAccount()
                    overTheEarlierAccount(after(next), earlier, counted)
                }
            },
        )
    }

    suspend fun removingAHeldOperatorAccount(p: Process = process()): Question {
        val counted = p.e.openWithOneCaught()
        p.e.hold()
        return overTheHeldAccount(p, counted)
    }

    private fun overTheHeldAccount(p: Process, counted: String): Question {
        val e = p.e
        val (origin, userId) = e.account()
        return Question(
            p, e.queue, origin to userId, counted, { e.queue.filedFor(origin, userId) },
            ask = { e.heldCard() },
            caughtLogins = { (it as HeldOperatorAccount).caughtLogins },
            yes = { e.app.entry.removeHeldOperatorAccount(it as HeldOperatorAccount) },
            refused = PlainResult.STALE, done = PlainResult.DONE,
            again = { next -> if (next.app.keeper.session == null) null else overTheHeldAccount(after(next), counted) },
        )
    }

    /** [beside]: what else waits for the account (origin, user id) before the page opens. */
    suspend fun deletingTheAccount(p: Process = process(), beside: (origin: String, userId: String) -> Unit = { _, _ -> }): Question {
        val e = p.e
        val counted = e.openWithOneCaught()
        e.account().let { (origin, userId) -> beside(origin, userId) }
        e.serverTakesTheDeletion()
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "rig: the page opens")
        return Question(
            p, e.queue, e.account(), counted, { e.catches("another") },
            ask = { assertNotNull(e.app.snapshot.account?.deletion, "rig: the page is on show") },
            caughtLogins = { (it as DeletionScreen).caughtLogins },
            yes = { e.app.settings.deleteAccount(it as DeletionScreen, EMAIL, STRONG, null) },
            refused = DeletionResult.STALE, done = DeletionResult.DONE,
        )
    }

    // ---- another server's invitation ----

    /** [app] is signed in at its own server through a person's link, its copy at rest in [files], with another server's invitation open. */
    class Invited(val files: RestoredStopRig.Files, val queue: InMemorySaveQueue, val app: EngineAppApi) {
        /** The invitation on show. */
        fun invitation(): OpenedInvite.OtherInstance = assertIs(assertNotNull(app.snapshot.account, "rig: signed in").opened, "rig: the invitation is open")

        /** The account signed in, as (origin, user id). */
        fun account(): Pair<String, String> = assertNotNull(app.keeper.session, "rig: signed in").let { it.origin to it.userId }
    }

    suspend fun invited(): Invited {
        val home = LinkServer(crypto)
        val other = LinkServer(crypto, FakeInstance(crypto, origin = "https://b.example"))
        val alice = LinkPerson(crypto, home, 1, "11111111-1111-4111-8111-111111111111", "Alice").start()
        val carol = LinkPerson(crypto, other, 3, "33333333-3333-4333-8333-333333333333", "Carol").start()
        var self: EngineAppApi? = null
        fun asApp(server: LinkServer) = object : WireClient {
            override val origin: String = server.instance.origin

            private fun client(): WireClient = server.client(self?.keeper?.session?.takeIf { it.origin == server.instance.origin }?.userId)

            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                client().passOn(route, pathParams, query, bodyJson, null, authenticated, decode)

            override suspend fun <T> callProved(
                route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T,
            ): WireResult<T> = client().passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
        }
        val files = RestoredStopRig.Files()
        val queue = InMemorySaveQueue()
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(home.instance.origin to asApp(home), other.instance.origin to asApp(other))),
                MemoryDeviceState(), MemoryDeviceState(), crypto, { home.instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = files, contentStores = ContentStores(crypto, null, queue)),
        ).also {
            self = it
            it.linksFlow.answersPollMs = Long.MAX_VALUE
            it.start()
        }
        app.entry.openInviteEntry(app.at())
        assertEquals(InviteResult.DONE, app.entry.submitInvite(app.at(), linkOf(alice), PayloadSource.SCANNED))
        assertEquals(ServerResult.DONE, app.entry.joinFromInvite(app.at()))
        assertEquals(SignUpStartResult.DONE, app.entry.startSignUp(app.at(), "bob@example.com", true))
        assertEquals(CodeResult.DONE, app.entry.verifySignUpCode(app.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, app.entry.createAccount(app.at(), NewAccountInput("", "Bob", STRONG, true)))
        val kit = app.at<EntryScreen.Kit>()
        val doc = assertNotNull(app.kit.kitDocument(kit.kit))
        app.kit.proceedToConfirm(kit.kit)
        val confirm = app.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, app.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        app.lock()
        assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), STRONG))
        assertTrue(assertNotNull(app.vault).keptAtRest, "rig: the copy is at rest")
        assertEquals(InviteResult.DONE, app.links.openInvite(linkOf(carol), PayloadSource.SCANNED))
        return Invited(files, queue, app).also { it.invitation() }
    }

    private suspend fun linkOf(p: LinkPerson): String = assertIs<CreateOutcome.Created>(p.flows.create("connect", 60 * 60 * 1000L, emptyList())).link.url

    /** "Switch to ..." another server's invitation, which signs out here first. */
    suspend fun switchingToAnInvitation(): Question {
        val w = invited()
        val (origin, userId) = w.account()
        return Question(
            null, w.queue, origin to userId, w.queue.filedFor(origin, userId), { w.queue.filedFor(origin, userId) },
            ask = { assertNotNull(w.app.signOutCheck(), "rig: signed in") },
            caughtLogins = { (it as SignOutCheck).caughtLogins },
            yes = { w.app.links.switchInstanceConfirmed(w.invitation(), it as SignOutCheck) },
            refused = ServerResult.UNSENT_NOT_CONFIRMED, done = ServerResult.DONE,
        )
    }
}
