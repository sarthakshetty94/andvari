package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * The person says yes to forgetting an earlier account, and just then the phone can't read its record of the session. So it
 * can't compare what would go with what the question counted. Nothing is forgotten, and the phone notes nothing. The answer
 * says that it couldn't read, or, where a forgetting had begun before, that it couldn't remove everything.
 */
class AYesWithNothingToCompareForgetsNothingTest {
    private val k = SweepSteps(createCryptoProvider())

    /** The phone's secure store. Of the reads of the session's record, the next [misses] fail. */
    private class SecureStore(private val inner: DeviceState) : DeviceState by inner {
        var misses = 0
        override fun get(key: String): String? {
            if (key == SessionKeeper.KEY && misses > 0) {
                misses--
                throw IllegalStateException("the record can't be read now")
            }
            return inner.get(key)
        }
    }

    private class Asked(val w: SweepWorld, val secure: SecureStore, val question: EarlierAccountKnown)

    /** Alice signed out here, and the address has another account at the server by now: the phone asks whether to forget the first. */
    private suspend fun asked(): Asked {
        val w = k.world()
        w.u = k.register(w.app, "h.example", k.alice)
        k.signOut(w.app)
        w.app.close()
        val secure = SecureStore(w.secure)
        w.app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(w.wires), w.state, secure, k.crypto, { w.home.now }, baked = null,
                storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = w.files,
                keepsAtRest = { true }),
        ).also { it.start() }
        w.home.accounts.remove(k.alice)
        k.register(k.otherDevice(w.home), "h.example", k.alice)
        assertEquals(SignInAnswer.IDENTITY_FAULT, k.signInAt(w.app, w.home.origin, k.alice), "rig: the address has another account")
        assertTrue(w.app.entry.askToForgetEarlierAccount(assertNotNull(w.app.snapshot.earlierAccount, "rig: the offer stands")), "rig: the question is put")
        return Asked(w, secure, assertNotNull(w.app.snapshot.earlierAccount))
    }

    /** The yes to [question], while the phone can't read the session's record at first. */
    private suspend fun Asked.yesUnread(question: EarlierAccountKnown = this.question): ForgetEarlierResult {
        secure.misses = 1
        val answer = w.app.entry.forgetEarlierAccount(question)
        assertEquals(0, secure.misses, "rig: the record was read")
        assertFalse(answer.done, "the yes was taken, though the phone couldn't read what would go")
        return answer
    }

    /** [answer] is [reason] and shows the line [says]. The offer stands anew at its first step, and the next yes is taken. */
    private suspend fun Asked.saysWhy(answer: ForgetEarlierResult, reason: String, says: String) {
        assertEquals(reason, answer.name, "the answer gives another reason")
        assertEquals(says, question.lineFor(answer)?.key?.name)
        val offer = assertNotNull(w.app.snapshot.earlierAccount, "the offer to forget the account stands")
        assertNotSame(question, offer, "the question is on show again as it was")
        assertFalse(offer.confirming, "the offer is at its first step")
        assertEquals(ForgetEarlierResult.FORGOTTEN, k.forgetEarlier(w), "the next yes is taken")
    }

    @Test fun nothingGoes_andThePhoneNotesNothing() = runBlocking<Unit> {
        val a = asked()
        val before = a.w.state.snapshot()
        var noted = 0
        a.w.state.beforeSet = { key, _ -> if (key == EngineAppApi.FORGETTING_KEY) noted++ }
        a.yesUnread()
        assertEquals(before, a.w.state.snapshot(), "something went")
        assertEquals(0, noted, "how often the phone noted a forgetting that it didn't make")
    }

    @Test fun theAnswerSaysThatThePhoneCouldntRead() = runBlocking<Unit> {
        val a = asked()
        a.saysWhy(a.yesUnread(), "NOT_READ", "REMADE_ACCOUNT_FORGET_NOT_READ")
    }

    /** The forgetting had begun when the phone refused a step, so some may be gone already. The next yes can't be compared. */
    @Test fun aForgettingThatHadBegunIsNotFinished() = runBlocking<Unit> {
        val a = asked()
        val record = "ovh.rmirror|${a.w.u}"
        a.w.state.set(record, "private|fp|1")
        a.w.state.beforeSet = { key, value -> if (key == record && value == null) throw IllegalStateException("the phone refused to change $key") }
        assertIs<IllegalStateException>(runCatching { a.w.app.entry.forgetEarlierAccount(a.question) }.exceptionOrNull(), "rig: the phone refused a step")
        a.w.state.beforeSet = null
        val mark = assertNotNull(a.w.state.get(EngineAppApi.FORGETTING_KEY), "rig: the forgetting has begun")
        val answer = a.yesUnread(assertNotNull(a.w.app.snapshot.earlierAccount, "rig: the question is on show"))
        assertEquals(mark, a.w.state.get(EngineAppApi.FORGETTING_KEY), "the forgetting still waits to be finished")
        assertNotNull(a.w.state.get(record), "the record stays")
        a.saysWhy(answer, "NOT_ALL_REMOVED", "FORGET_NOT_ALL_REMOVED")
    }
}
