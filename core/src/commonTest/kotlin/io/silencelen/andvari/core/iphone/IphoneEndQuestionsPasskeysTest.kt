package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The passkeys that autofill made while the vault was closed. The site already relies on such a passkey, and this phone
 * holds the only copy until the vault opens. The deletion of the account removes it. Every other end leaves it here, and
 * says so: it is no loss, so nothing on the page turns red for it.
 */
class IphoneEndQuestionsPasskeysTest : IphoneEndQuestionsContract(LeftByAutofill.PASSKEYS) {
    private val one = LeftByAutofill.PASSKEYS.words(PhoneEnd.SIGN_OUT, 1)

    private fun words(key: CopyKey): String = IphoneText.of(key).shown()

    /** The phone of [scene], holding one passkey that autofill made for its account. */
    private fun signedIn(scene: FakeScene, ready: (FakeAppApi) -> Unit = {}): EndBed {
        val b = EndBed(scene, ready)
        val own = EndQuestions.signOut.account(b)
        b.whose = { own }
        b.holds(LeftByAutofill.PASSKEYS, 1)
        b.seen()
        return b
    }

    @Test
    fun whatIsLostIsSaidFirstAndThePasskeysLast() {
        for (q in EndQuestions.all) {
            val b = q.bed()
            b.holds(LeftByAutofill.LOGINS, 1)
            b.holds(LeftByAutofill.PASSKEYS, 2)
            q.ask(b)
            val both = listOf(LeftByAutofill.LOGINS.words(q.end, 1), LeftByAutofill.PASSKEYS.words(q.end, 2))
            assertEquals(both, q.said(b).dropLast(q.closing).takeLast(2), "${q.end}")
            b.crashes.none()
        }
    }

    @Test
    fun theLockScreenSaysThemAtBothSteps() {
        val b = signedIn(FakeScene.VAULTS)
        b.screens.actions.lock()
        b.seen()
        b.tap("lock.signOut")
        val said = listOf(words(CopyKey.SIGN_OUT_UNSENT_UNKNOWN), one)
        assertEquals(said, b.said("${LossBed.LOCK_ASK}.line."), "the first step")
        b.tap("${LossBed.LOCK_ASK}.yes.first")
        assertEquals(1, b.presses("${LossBed.LOCK_ASK}.yes.second").size, "the bed: a second step follows")
        assertEquals(said, b.said("${LossBed.LOCK_ASK}.line."), "the second step")
        b.crashes.none()
    }

    @Test
    fun overACopyThatCannotBeOpenedTheyAreSaidAfterItsOwnLine() {
        val b = signedIn(FakeScene.VAULTS)
        b.engine.script.openingFails(true)
        b.screens.actions.lock()
        b.seen()
        b.tap("lock.signOut")
        assertEquals(listOf(words(CopyKey.SIGN_OUT_COPY_UNOPENABLE), one), b.said("${LossBed.LOCK_ASK}.line."))
        b.crashes.none()
    }

    @Test
    fun theSignOutOfAKeptAccountSaysThem() {
        val b = signedIn(FakeScene.VAULTS) { LossBed.endedLink(it) }
        b.tap("${LossBed.WAY_OUT}.signOut")
        assertEquals(one, b.said("${LossBed.WAY_OUT}.ask.line.").lastOrNull())
        b.crashes.none()
    }

    /** Over a copy stopped at a jump of the server's counter, it says them too, right after the caught logins, which also stay. */
    @Test
    fun theSignOutOfAStoppedCopySaysThemToo() {
        val b = signedIn(FakeScene.VAULTS) { it.script.jumpStopsTheCopy() }
        b.holds(LeftByAutofill.LOGINS, 1)
        EndQuestions.signOut.ask(b)
        val said = EndQuestions.signOut.said(b)
        assertEquals(words(CopyKey.RESTORED_KEEP_SAVES), said.firstOrNull(), "the bed: a stopped copy")
        assertEquals(listOf(words(CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_ONE), one), said.filter { "autofill" in it })
        b.crashes.none()
    }

    /** With the switch's question not yet open, a first tap shows the line and goes no further. */
    @Test
    fun aSwitchSaysThemBeforeItGoesOnAndItsPressStaysNeutral() {
        val b = signedIn(FakeScene.OPENED_OTHER_INSTANCE)
        val unsent = "${IphoneOpenedRows.UNSENT}.line."
        assertEquals(listOf(one), b.said(unsent), "before any tap")
        assertEquals(IphonePressStyle.SECOND, b.press(IphoneOpenedRows.SWITCH).style, "nothing is lost")
        b.m.signOutAskOpenNow?.close()
        b.m.signOutAsk().open()
        b.seen()
        assertEquals(emptyList(), b.said(unsent), "the bed: the switch's question is not open")
        // The other question has stood long enough for a yes. The hold of the switch's own starts when it opens.
        b.read()
        b.tap(IphoneOpenedRows.SWITCH)
        assertTrue(b.signedIn, "the first tap signs nobody out")
        assertEquals(listOf(one), b.said(unsent), "after the first tap")
        b.tap(IphoneOpenedRows.SWITCH)
        assertTrue(b.signedIn, "nor does the second touch of a double tap: the line is still unread")
        b.read()
        b.tap(IphoneOpenedRows.SWITCH)
        assertFalse(b.signedIn, "once the line has stood long enough, a tap switches, with no second question")
        b.crashes.none()
    }
}
