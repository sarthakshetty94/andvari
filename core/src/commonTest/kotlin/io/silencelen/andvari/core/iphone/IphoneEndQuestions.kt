package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.content.StrictSaveQueueStore
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeScript
import io.silencelen.andvari.core.client.OriginCanon
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The questions on the iPhone that end an account here or forget a server, by what their yes does. */
internal enum class PhoneEnd {
    SIGN_OUT,
    FORGET_THIS_SERVER,
    FORGET_THE_SERVER_THERE,
    FORGET_AFTER_NO_ANSWER,
    FORGET_EARLIER_ACCOUNT,
    REMOVE_OPERATORS_ACCOUNT,
    DELETE_ACCOUNT,
}

/** What autofill left on this phone for an account while its vault was closed. It waits here until that vault opens. */
internal enum class LeftByAutofill {
    /** The logins it caught. Every end deletes them, except the sign-out, and the forgetting after no answer, over a stopped copy. */
    LOGINS {
        override fun kept(origin: String, userId: String): ByteArray = QueueEntries.encode(QueueEntry(origin = origin, userId = userId, sealed = "sealed"))

        override fun readFrom(script: FakeScript, store: SaveQueueStore) {
            script.caughtQueue = store
        }

        override fun words(end: PhoneEnd, waiting: Int?): String {
            val whose = when (end) {
                PhoneEnd.FORGET_THIS_SERVER, PhoneEnd.FORGET_THE_SERVER_THERE -> ""
                PhoneEnd.FORGET_EARLIER_ACCOUNT -> " for the old account"
                else -> " for this account"
            }
            return when (waiting) {
                null -> "andvari can't tell whether logins from autofill$whose are still waiting to be saved. If you continue, any that are waiting are lost."
                1 -> "1 login from autofill$whose hasn't been saved yet. If you continue, it's lost."
                else -> "$waiting logins from autofill$whose haven't been saved yet. If you continue, they're lost."
            }
        }
    },

    /** The passkeys it made. Only the deletion of the account removes them; at every other end they stay on this phone. */
    PASSKEYS {
        override fun kept(origin: String, userId: String): ByteArray =
            """{"v":${PasskeyQueue.VERSION},"origin":"$origin","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()

        override fun readFrom(script: FakeScript, store: SaveQueueStore) {
            script.passkeyQueue = store
        }

        override fun words(end: PhoneEnd, waiting: Int?): String {
            val (one, many, unknown) = when (end) {
                PhoneEnd.SIGN_OUT ->
                    Triple(CopyKey.SIGN_OUT_PASSKEYS_KEPT_ONE, CopyKey.SIGN_OUT_PASSKEYS_KEPT_MANY, CopyKey.SIGN_OUT_PASSKEYS_UNKNOWN)
                PhoneEnd.FORGET_THIS_SERVER, PhoneEnd.FORGET_THE_SERVER_THERE ->
                    Triple(CopyKey.FORGET_PASSKEYS_KEPT_ONE, CopyKey.FORGET_PASSKEYS_KEPT_MANY, CopyKey.FORGET_PASSKEYS_UNKNOWN)
                PhoneEnd.FORGET_AFTER_NO_ANSWER -> Triple(
                    CopyKey.DELETION_UNKNOWN_FORGET_PASSKEYS_KEPT_ONE,
                    CopyKey.DELETION_UNKNOWN_FORGET_PASSKEYS_KEPT_MANY,
                    CopyKey.DELETION_UNKNOWN_FORGET_PASSKEYS_UNKNOWN,
                )
                PhoneEnd.FORGET_EARLIER_ACCOUNT ->
                    Triple(CopyKey.REMADE_ACCOUNT_PASSKEYS_KEPT_ONE, CopyKey.REMADE_ACCOUNT_PASSKEYS_KEPT_MANY, CopyKey.REMADE_ACCOUNT_PASSKEYS_UNKNOWN)
                PhoneEnd.REMOVE_OPERATORS_ACCOUNT ->
                    Triple(CopyKey.OPERATOR_HELD_PASSKEYS_KEPT_ONE, CopyKey.OPERATOR_HELD_PASSKEYS_KEPT_MANY, CopyKey.OPERATOR_HELD_PASSKEYS_UNKNOWN)
                PhoneEnd.DELETE_ACCOUNT ->
                    Triple(CopyKey.DELETION_PASSKEYS_LOST_ONE, CopyKey.DELETION_PASSKEYS_LOST_MANY, CopyKey.DELETION_PASSKEYS_UNKNOWN)
            }
            val line = when (waiting) {
                null -> CopyLine.of(unknown)
                1 -> CopyLine.of(one)
                else -> CopyLine.of(many, waiting.toString())
            }
            return IphoneText.of(line).shown()
        }
    }, ;

    /** One of them as its queue keeps it, for [userId] at [origin]. */
    abstract fun kept(origin: String, userId: String): ByteArray

    /** From now on the made-up engine reads them from [store]. */
    abstract fun readFrom(script: FakeScript, store: SaveQueueStore)

    /** What the question of [end] says where [waiting] of them wait; null: the phone cannot tell. */
    abstract fun words(end: PhoneEnd, waiting: Int?): String
}

/** An account at a server, as what autofill left names it. */
internal data class EndAccount(val origin: String, val userId: String)

/** The screens over the made-up engine, on a phone where autofill may have left something. */
internal class EndBed(scene: FakeScene, ready: (FakeAppApi) -> Unit = {}) {
    val crashes = Crashes()
    val engine: FakeAppApi = fake(scene).also(ready)

    /** Every end the engine made, in order. One that it refused is not among them. */
    val made = ArrayList<PhoneEnd>()

    private fun <R : IntentResult> R.noted(end: PhoneEnd): R = also { if (it.done) made += end }

    /** The engine, with every end that it made noted. */
    private val api: AppApi = object : AppApi by engine {
        override val instance: InstanceApi = object : InstanceApi by engine.instance {
            override suspend fun forgetServer(instance: InstanceSnapshot) = engine.instance.forgetServer(instance).noted(PhoneEnd.FORGET_THIS_SERVER)
            override suspend fun forgetServerConfirmed(check: ForgetServerCheck) =
                engine.instance.forgetServerConfirmed(check).noted(PhoneEnd.FORGET_THIS_SERVER)
            override suspend fun forgetServerAtNewAddress(card: InstanceCardState.Moved) =
                engine.instance.forgetServerAtNewAddress(card).noted(PhoneEnd.FORGET_THE_SERVER_THERE)
            override suspend fun forgetServerAtNewAddressConfirmed(check: ForgetServerCheck) =
                engine.instance.forgetServerAtNewAddressConfirmed(check).noted(PhoneEnd.FORGET_THE_SERVER_THERE)
        }
        override val entry: EntryApi = object : EntryApi by engine.entry {
            override suspend fun removeHeldOperatorAccount(account: HeldOperatorAccount) =
                engine.entry.removeHeldOperatorAccount(account).noted(PhoneEnd.REMOVE_OPERATORS_ACCOUNT)
            override suspend fun forgetEarlierAccount(confirmation: EarlierAccountKnown) =
                engine.entry.forgetEarlierAccount(confirmation).noted(PhoneEnd.FORGET_EARLIER_ACCOUNT)
        }
        override val settings: AccountSettingsApi = object : AccountSettingsApi by engine.settings {
            override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?) =
                engine.settings.deleteAccount(screen, typedEmail, password, code).noted(PhoneEnd.DELETE_ACCOUNT)
        }

        override suspend fun signOut() = engine.signOut().noted(PhoneEnd.SIGN_OUT)
        override suspend fun signOutConfirmed(check: SignOutCheck) = engine.signOutConfirmed(check).noted(PhoneEnd.SIGN_OUT)
        override suspend fun forgetAfterUnknownDeletion(check: ForgetUnknownDeletion) =
            engine.forgetAfterUnknownDeletion(check).noted(PhoneEnd.FORGET_AFTER_NO_ANSWER)
    }

    private val queues = LeftByAutofill.entries.associateWith { InMemorySaveQueue() }

    /** The account that [holds] leaves things for: the one the question is about. */
    var whose: () -> EndAccount = { error("the bed: no account is named") }

    /** Autofill leaves [id] for [account]. Nothing is drawn again. */
    fun leaves(left: LeftByAutofill, id: String, account: EndAccount) {
        queues.getValue(left).map[id] = left.kept(OriginCanon.canonicalOrigin(account.origin), account.userId)
    }

    /** From now on [waiting] of [left] wait here for the question's account; null: they cannot be read. Nothing is drawn again. */
    fun holds(left: LeftByAutofill, waiting: Int?) {
        val account = whose()
        val queue = queues.getValue(left)
        queue.map.clear()
        repeat(waiting ?: 0) { leaves(left, "own-$it", account) }
        left.readFrom(
            engine.script,
            if (waiting != null) queue else object : SaveQueueStore by queue, StrictSaveQueueStore {
                override fun entriesOrThrow(): Map<String, ByteArray> = throw IllegalStateException("made up: they cannot be read")
            },
        )
    }

    private var now = 5_000L
    val m = IphoneTrustModel(api, crashes.scope, JOIN_BASE, { now }).also { it.asksQuickByItself = false }
    val screens = IphoneScreens(m, crashes.scope, {})

    init {
        for ((left, queue) in queues) left.readFrom(engine.script, queue)
        seen()
    }

    /** The question on show has stood long enough for its yes to count. */
    fun read() {
        now += IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
    }

    fun seen() = m.onSnapshot(api.snapshot)
    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    /** The presses on show whose ids start with [at]. */
    fun presses(at: String): List<IphoneRow.Press> = all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(at) }

    fun press(id: String): IphoneRow.Press = assertIs(all().single { it.id == id }, id)

    fun tap(id: String) {
        tap(press(id))
    }

    /** A tap on [drawn], a press of a list read now or before. */
    fun tap(drawn: IphoneRow.Press, typed: Map<String, String> = emptyMap()) {
        drawn.tap.press(typed)
        seen()
    }

    /** What a person types to delete the account. */
    fun typedToDelete(): Map<String, String> =
        mapOf(IphoneDeletionRows.ADDRESS to assertNotNull(engine.snapshot.account).email, IphoneDeletionRows.MASTER to FakeScenes.PASSWORD)

    fun rows(at: String): List<IphoneRow.Line> = all().filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith(at) }

    /** What the lines on show say whose ids start with [at], in their order. */
    fun said(at: String): List<String> = rows(at).map { it.text.shown() }

    val signedIn: Boolean get() = engine.snapshot.account != null
}

/**
 * One question that ends an account here or forgets a server ([end]): the bed it comes up in ([make]), how it is [ask]ed,
 * where its lines stand ([lines]), its yes ([yesAt], the start of that press's id, and what is [typed] for it), and the
 * [account] it is about. [beside]: accounts it is not about. [closing]: how many lines of its own come after the ones on
 * what autofill left. [why]: where the page says why nothing was deleted, for a question that is gone at any answer or
 * stands on a page of its own.
 */
internal class EndQuestion(
    val end: PhoneEnd,
    val lines: String,
    private val yesAt: String,
    val account: EndBed.() -> EndAccount,
    private val make: () -> EndBed,
    val ask: EndBed.() -> Unit,
    private val typed: EndBed.() -> Map<String, String> = { emptyMap() },
    val beside: EndBed.() -> List<EndAccount> = { listOf(EndAccount("https://another.example", account(this).userId)) },
    val closing: Int = 0,
    val why: String? = null,
) {
    fun bed(): EndBed = make().also { b -> b.whose = { b.account() } }

    /** Its yes as drawn now; null: the question isn't open. */
    fun drawn(b: EndBed): IphoneRow.Press? = b.presses(yesAt).singleOrNull()

    /** The person taps its yes: [press], as it was drawn now or before. */
    fun yes(b: EndBed, press: IphoneRow.Press? = drawn(b)) {
        b.tap(assertNotNull(press, "$end: the bed: its yes"), b.typed())
    }

    /** Asked again, where the answer closed it. */
    fun askAgain(b: EndBed) {
        if (drawn(b) == null) b.ask()
    }

    fun said(b: EndBed): List<String> = b.said(lines)

    /** What the question says on [b], without the lines on what autofill left. */
    fun others(b: EndBed): List<String> = said(b).filter { "autofill" !in it }

    /** The question stands and says that [waiting] of [left] wait, once, after everything else but its own closing lines. */
    fun assertSays(b: EndBed, left: LeftByAutofill, waiting: Int?, what: String) {
        val said = said(b)
        assertEquals(left.words(end, waiting), said.getOrNull(said.size - 1 - closing), what)
        assertEquals(said.size - 1, others(b).size, "$what: said once")
    }
}

/** Every question on the iPhone that ends an account here or forgets a server. */
internal object EndQuestions {
    private const val EMAIL = "ada@example.com"
    private const val HELD = "https://held.example.com"
    const val OPERATOR = "firstRun.heldOperator"

    val signOut = EndQuestion(
        PhoneEnd.SIGN_OUT, "${LossBed.ASK}.line.", "${LossBed.ASK}.yes.first",
        account = { assertNotNull(engine.signOutCheck(), "the bed: an account to sign out").let { EndAccount(it.origin, it.userId) } },
        make = { EndBed(FakeScene.VAULTS) },
        ask = {
            tap("vault.settings")
            tap("vault.settings.signOut")
        },
    )

    val forgetThisServer = EndQuestion(
        PhoneEnd.FORGET_THIS_SERVER, "${LossBed.FORGET_SERVER}.line.", "${LossBed.FORGET_SERVER}.yes",
        account = { EndAccount(assertNotNull(engine.snapshot.instance, "the bed: a server").label.origin, "one-account") },
        make = { EndBed(FakeScene.SERVER_STOPPED) },
        ask = { tap("${LossBed.FORGET_SERVER}.forget") },
    )

    val forgetTheServerThere = EndQuestion(
        PhoneEnd.FORGET_THE_SERVER_THERE, "${LossBed.FORGET_THERE}.line.", "${LossBed.FORGET_THERE}.yes",
        account = { EndAccount(LossBed.THERE, "one-account") },
        make = { EndBed(FakeScene.SERVER_CHANGED) { LossBed.aServerIsKnownThere(it) } },
        ask = { tap("${LossBed.FORGET_THERE}.forget") },
        // The same account at the server on show, which stays.
        beside = { listOf(EndAccount(assertNotNull(engine.snapshot.instance, "the bed: the server on show").label.origin, "one-account")) },
    )

    val forgetTheAccountWithNoAnswer = EndQuestion(
        PhoneEnd.FORGET_AFTER_NO_ANSWER, "${LossBed.FORGET_UNKNOWN}.line.", "${LossBed.FORGET_UNKNOWN}.yes",
        account = { assertNotNull(engine.forgetAfterUnknownDeletionCheck(), "the bed: the account's check").let { EndAccount(it.origin, it.userId) } },
        make = {
            EndBed(FakeScene.DELETION_OUTCOME_UNKNOWN).apply {
                screens.actions.openSettings()
                seen()
            }
        },
        ask = { tap("${LossBed.FORGET_UNKNOWN}.offer") },
    )

    val forgetTheEarlierAccount = EndQuestion(
        PhoneEnd.FORGET_EARLIER_ACCOUNT, "frame.earlier.second.line.", "frame.earlier.second.confirm",
        account = { assertNotNull(engine.snapshot.earlierAccount, "the bed: an earlier account").let { EndAccount(it.origin, it.earlierUserId) } },
        make = {
            val bed = EndBed(FakeScene.SIGN_IN) {
                it.script.publicInstance.addAccount(EMAIL, FakeScenes.PASSWORD)
                it.script.earlierAccountKnown = true
                it.script.earlierCopyKept = true
                it.script.earlierCopyUnsent = 0
                it.script.identityFault = true
            }
            bed.m.run({ entry.submitSignIn(assertIs(snapshot.entry), EMAIL, FakeScenes.PASSWORD) })
            bed.seen()
            bed
        },
        ask = { tap("frame.earlier.first.forget") },
        // The account at the address now.
        beside = { assertNotNull(engine.snapshot.earlierAccount, "the bed: an earlier account").let { listOf(EndAccount(it.origin, it.servedUserId)) } },
        // The question's own last line: that it can't be undone, and what it means if the account was not made again.
        closing = 1,
    )

    /** The id of its yes ends in a mark of what the question says. */
    val removeTheOperatorsAccount = EndQuestion(
        PhoneEnd.REMOVE_OPERATORS_ACCOUNT, "$OPERATOR.ask.line.", "$OPERATOR.ask.remove.",
        account = { EndAccount(HELD, "held-account") },
        make = {
            EndBed(FakeScene.FIRST_RUN) {
                it.script.heldAsOperator = FakeScript.HeldOperator("held@example.com", "Held", HELD, 0, userId = "held-account")
                it.script.heldCopiesAtForget(1)
            }
        },
        ask = {
            // The first screen's card counts as the engine shows it, so it is shown once more first.
            engine.script.heldCopiesAtForget(1)
            engine.publish()
            seen()
            tap(presses("$OPERATOR.remove.").single())
        },
        why = "frame.said",
    )

    val deleteTheAccount = EndQuestion(
        PhoneEnd.DELETE_ACCOUNT, "${IphoneDeletionRows.LOST}.", IphoneDeletionRows.DELETE,
        account = { assertNotNull(engine.session, "the bed: a session").let { EndAccount(it.server.origin, it.account.userId) } },
        make = {
            EndBed(FakeScene.VAULTS).apply {
                screens.actions.openSettings()
                seen()
                val account = assertNotNull(engine.session, "the bed: a session").account
                // The scene's shared vaults stand in the way; marked as going, they no longer do.
                for (v in account.vaults) v.purgeAtMs = 1L
                account.isOperator = false
            }
        },
        ask = {
            tap(IphoneDeletionRows.OPEN)
            assertTrue(assertNotNull(engine.snapshot.account?.deletion?.plan, "the bed: the plan").canProceed, "the bed: nothing stands in the way")
        },
        typed = { typedToDelete() },
        why = IphoneDeletionRows.SAID,
    )

    val all = listOf(
        forgetThisServer, forgetTheServerThere, forgetTheAccountWithNoAnswer, forgetTheEarlierAccount, removeTheOperatorsAccount, deleteTheAccount,
        signOut,
    )
}
