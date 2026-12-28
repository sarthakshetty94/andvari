package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The iPhone's sign-out over the real engine, with logins that autofill caught. The engine counts them itself right
 * before it deletes them, and takes no sign-out over them without a yes to the check that counted them. So the one yes of
 * a question that says nothing but them signs out, a login caught after a yes brings the question back with its count,
 * and over a stopped copy, whose sign-out keeps them, the question says how many stay. Otherwise the number it says is the
 * number that goes: nothing of another account or another server.
 */
class IphoneSignOutOverTheEngineTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))
    private val one = "1 login from autofill for this account hasn't been saved yet. If you continue, it's lost."
    private val two = "2 logins from autofill for this account haven't been saved yet. If you continue, they're lost."
    private val vaults = "andvari can't tell whether vaults are kept here under Recently removed. Signing out also removes any that are, " +
        "with any changes in them that aren't saved anywhere else."

    /** The line of the [waiting] logins that a stopped copy's sign-out keeps. */
    private fun stays(waiting: Int): String =
        IphoneText.of(if (waiting == 1) CopyLine.of(CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_ONE) else CopyLine.of(CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_MANY, waiting.toString())).shown()

    /** Where a login may wait besides the signed-in account's own at its server, and whether the sign-out [takes] it. */
    private enum class Elsewhere(val takes: Boolean) {
        ANOTHER_ACCOUNT_HERE(false),
        THIS_ACCOUNT_AT_ANOTHER_SERVER(false),
        THIS_ACCOUNT_AT_ITS_OLD_ADDRESS(true),
    }

    /** The iPhone's model over the engine of [env], on a phone that holds what autofill caught. */
    private inner class Phone(val env: RestoredStopRig.Env) {
        val crashes = Crashes()
        val model = IphoneTrustModel(env.app, crashes.scope, JOIN_BASE, { 0L }).also { it.asksQuickByItself = false }
        val step: SignOutStep get() = model.signOutAskShown.value.step
        val waiting: Int get() = env.queue.entries().size
        val signedIn: Boolean get() = env.app.snapshot.phase != AppPhase.ENTRY

        /** What the question on show says would be lost, and what it says besides. */
        val lines: List<String> get() = IphoneSentences.signOutAsk(model.signOutAskShown.value)?.lines.orEmpty().map { it.shown() }

        /** Autofill catches a login of the account that is signed in. Nothing is drawn again. */
        fun catches(password: String) =
            assertEquals(SaveQueued.QUEUED, ContentCapture.queue(env.queue, crypto, site, "caught@example.com", password, env.instance.now), "the bed: a login is caught")

        /** A login of [account] waits here, for the server at [origin]. Nothing is drawn again. */
        fun holds(origin: String, account: String) {
            val login = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = account, sealed = "AAAA"))
            assertTrue(env.queue.add(SaveQueue.newId(crypto), login), "the bed: a login waits")
        }

        fun ask(): SignOutAsk = model.signOutAsk().also {
            model.onSnapshot(env.app.snapshot)
            it.open()
            assertEquals(SignOutStep.FIRST, step, "the bed: the question stands")
        }
    }

    @Test
    fun theOneYesOfAQuestionOfCaughtLoginsAloneSignsOut() = runBlocking<Unit> {
        val phone = Phone(RestoredStopRig.env(crypto).also { it.copyAtRest() })
        phone.catches("caught")
        val ask = phone.ask()
        val said = phone.lines
        ask.confirm()
        assertEquals(SignOutStep.CLOSED, phone.step, "it isn't asked a second time")
        assertTrue(!phone.signedIn, "signed out")
        assertEquals(listOf(one), said, "the question said that the login would be lost, and nothing else")
        assertEquals(0, phone.waiting, "the login went, as the question said")
        phone.crashes.none()
    }

    @Test
    fun aLoginCaughtAfterTheYesBringsTheQuestionBackWithItsCount() = runBlocking<Unit> {
        val env = RestoredStopRig.env(crypto)
        env.copyAtRest()
        val phone = Phone(env)
        // The yes waits in the engine for a run of the policy's wipe, and a login is caught meanwhile.
        val gate = CompletableDeferred<Unit>()
        val run = launch { env.app.policyWipe.lock.hold { gate.await() } }
        yield()
        assertTrue(env.app.policyWipe.lock.held, "the bed: the run holds its lock")
        val ask = phone.ask()
        assertEquals(emptyList(), phone.lines, "nothing would be lost as the question is put")
        ask.confirm()
        assertTrue(phone.model.endUnderWay, "the bed: the yes waits")
        phone.catches("caught in the wait")
        gate.complete(Unit)
        run.join()
        yield()
        assertEquals(1, phone.waiting, "nothing is deleted")
        assertTrue(phone.signedIn, "still signed in")
        assertEquals(SignOutStep.FIRST, phone.step, "the question stands again")
        assertEquals(listOf(one), phone.lines, "and says the login")
        assertNotNull(phone.model.signOutAskOpenNow, "the question open now").confirm()
        assertTrue(!phone.signedIn, "the yes to that question signs out")
        assertEquals(0, phone.waiting, "and the login goes with it")
        phone.crashes.none()
    }

    @Test
    fun overAStoppedCopyTheQuestionSaysHowManyLoginsStay() = runBlocking<Unit> {
        val phone = Phone(RestoredStopRig.env(crypto).also { it.stoppedByMark() })
        phone.catches("caught before the question")
        val ask = phone.ask()
        val first = phone.lines.filter { "autofill" in it }
        ask.confirm()
        assertEquals(SignOutStep.SECOND, phone.step, "the bed: a stopped copy is asked about twice")
        phone.catches("caught before the yes")
        ask.confirm()
        val second = phone.lines.filter { "autofill" in it }
        assertEquals(listOf(stays(1)) to listOf(stays(2)), first to second, "what the question says, before and after another login is caught")
        assertTrue(phone.signedIn, "the yes to another number signs nobody out")
        assertEquals(SignOutStep.FIRST, phone.step, "the question stands again")
        repeat(2) { ask.confirm() }
        assertTrue(!phone.signedIn, "the yes to what it says signs out")
        assertEquals(2, phone.waiting, "both logins wait for the account's next sign-in")
        phone.crashes.none()
    }

    /**
     * The question counts the logins that the sign-out deletes: the account's own, and those still kept under an address
     * that its server had before. A login of another account here, or of this account at another server, isn't counted and
     * stays. As long as this phone also knows the account at its old address, it can't tell whether vaults are kept there.
     * So the question says that first, and asks twice.
     */
    @Test
    fun theQuestionCountsExactlyWhatTheSignOutDeletes() = runBlocking<Unit> {
        val old = OriginCanon.canonicalOrigin("https://former.example")
        for (itsOwnToo in listOf(true, false)) for (elsewhere in Elsewhere.entries) {
            val what = "$elsewhere, one of its own too: $itsOwnToo"
            val env = RestoredStopRig.env(crypto).also { it.copyAtRest() }
            val (here, account) = env.account()
            // As after a move that couldn't take every login along: this phone still knows the account at the old address.
            env.app.noteHeld(old, account)
            val phone = Phone(env)
            if (itsOwnToo) phone.catches("caught")
            when (elsewhere) {
                Elsewhere.ANOTHER_ACCOUNT_HERE -> phone.holds(here, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee")
                Elsewhere.THIS_ACCOUNT_AT_ANOTHER_SERVER -> phone.holds("https://another.example", account)
                Elsewhere.THIS_ACCOUNT_AT_ITS_OLD_ADDRESS -> phone.holds(old, account)
            }
            val ask = phone.ask()
            val goes = listOf(itsOwnToo, elsewhere.takes).count { it }
            assertEquals(listOf(vaults) + listOf(emptyList<String>(), listOf(one), listOf(two))[goes], phone.lines, "$what: the question")
            ask.confirm()
            assertEquals(SignOutStep.SECOND, phone.step, "$what: vaults may go too, so it asks a second time")
            ask.confirm()
            assertTrue(!phone.signedIn, "$what: signed out")
            assertEquals(if (elsewhere.takes) 0 else 1, phone.waiting, "$what: what the question counted is gone, and nothing else")
            phone.crashes.none()
        }
    }

    @Test
    fun twin_withNothingCaughtTheOneYesSignsOut() = runBlocking<Unit> {
        val phone = Phone(RestoredStopRig.env(crypto).also { it.copyAtRest() })
        val ask = phone.ask()
        assertEquals(emptyList(), phone.lines, "nothing would be lost")
        ask.confirm()
        assertTrue(!phone.signedIn, "signed out")
        phone.crashes.none()
    }
}
