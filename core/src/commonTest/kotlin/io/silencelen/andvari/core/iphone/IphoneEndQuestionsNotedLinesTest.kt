package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScript
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * andvari may still have something to tell about an account: a change that wasn't saved, a move that a lock cut short, or
 * messages that the person may not have seen. The account's vault tells it when it opens. A question whose yes deletes that
 * from this phone says it last, by kind only, with no name and no number, and its yes stands for what the question said.
 */
class IphoneEndQuestionsNotedLinesTest {
    private fun words(key: CopyKey): String = IphoneText.of(key).shown()


    /** From now on andvari still has [kinds] to tell about what the yes of [end] deletes. Nothing is drawn again. */
    private fun EndBed.notes(end: PhoneEnd, kinds: List<CopyKey>) {
        val script = engine.script
        when (end) {
            PhoneEnd.FORGET_THIS_SERVER, PhoneEnd.FORGET_THE_SERVER_THERE -> script.untoldAtForgetServer = kinds.toSet()
            PhoneEnd.FORGET_AFTER_NO_ANSWER -> script.untoldAtForgetAfterDeletion = kinds.toSet()
            PhoneEnd.FORGET_EARLIER_ACCOUNT -> script.untoldOfEarlierAccount = kinds.toSet()
            PhoneEnd.DELETE_ACCOUNT -> script.untoldAtDeletion = kinds.toSet()
            PhoneEnd.REMOVE_OPERATORS_ACCOUNT -> script.heldAsOperator = held(untold = kinds.toSet())
            PhoneEnd.SIGN_OUT -> script.untoldAtSignOut = kinds.toSet()
        }
    }

    /** The operator's account as this bed holds it, with [notStored] and [untold] as given, and [unsent] changes (null: the phone can't tell). */
    private fun EndBed.held(notStored: Boolean = false, untold: Set<CopyKey> = emptySet(), unsent: Int? = 0): FakeScript.HeldOperator {
        val h = assertNotNull(engine.script.heldAsOperator, "the bed: an operator's account is held")
        return FakeScript.HeldOperator(h.email, h.serverName, h.origin, unsent, h.keptNoCopy, h.userId, notStored, untold)
    }

    /** What the question of [end] says of [kinds]: a line for each, then what a person can do. */
    private fun lines(end: PhoneEnd, kinds: List<CopyKey>): List<String> =
        (kinds + if (end == PhoneEnd.REMOVE_OPERATORS_ACCOUNT) CopyKey.UNTOLD_OPERATOR_HELD else CopyKey.UNTOLD_GOES).map { words(it) }

    /** [q] on [b] says [kinds], once, after everything else. */
    private fun assertSays(q: EndQuestion, b: EndBed, kinds: List<CopyKey>, what: String) {
        val said = q.said(b)
        val expected = lines(q.end, kinds)
        assertEquals(expected, said.takeLast(expected.size), "${q.end}: $what")
        val any = (CopyKey.entries.filter { it.name.startsWith("UNTOLD_") }).map { words(it) }
        assertEquals(expected.size, said.count { it in any }, "${q.end}: $what: said once")
    }

    /**
     * [q] says one thing. Then there is more to tell: the yes to what the question said before does nothing, the page says
     * why where it has a place for that, and the question says all of it. The yes to that is taken.
     */
    private fun assertTakesOnlyTheYesToWhatItSays(q: EndQuestion) {
        val b = q.bed()
        b.notes(q.end, listOf(CopyKey.UNTOLD_NOT_SAVED))
        q.ask(b)
        assertSays(q, b, listOf(CopyKey.UNTOLD_NOT_SAVED), "one thing to tell")
        b.read()
        val drawn = q.drawn(b)
        val more = listOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_MESSAGES)
        b.notes(q.end, more)
        q.yes(b, drawn)
        assertEquals(emptyList(), b.made, "the yes to less than there is to tell does nothing")
        // The sign-out's question and the two that forget a server stay open after that yes, and say the rest at once.
        if (q in listOf(EndQuestions.signOut, EndQuestions.forgetThisServer, EndQuestions.forgetTheServerThere)) assertSays(q, b, more, "right after that yes")
        // Why nothing was done: the deletion of the account has a line of its own for that.
        val why = if (q === EndQuestions.deleteTheAccount) words(CopyKey.DELETION_PAGE_CHANGED) else IphoneText.ph(IphonePlaceholder.TROUBLE_STALE).shown()
        if (q.why != null) assertEquals(why, b.said(q.why).singleOrNull(), "why nothing was done")
        q.askAgain(b)
        assertSays(q, b, more, "more to tell")
        b.read()
        q.yes(b)
        assertEquals(listOf(q.end), b.made, "the yes to what the question says is taken")
        b.crashes.none()
    }

    @Test
    fun signingOut() = assertTakesOnlyTheYesToWhatItSays(EndQuestions.signOut)

    @Test
    fun forgettingThisServer() = assertTakesOnlyTheYesToWhatItSays(EndQuestions.forgetThisServer)

    @Test
    fun forgettingTheServerAtTheNewAddress() = assertTakesOnlyTheYesToWhatItSays(EndQuestions.forgetTheServerThere)

    @Test
    fun forgettingAnAccountWhoseDeletionGotNoAnswer() = assertTakesOnlyTheYesToWhatItSays(EndQuestions.forgetTheAccountWithNoAnswer)

    @Test
    fun forgettingAnEarlierAccount() = assertTakesOnlyTheYesToWhatItSays(EndQuestions.forgetTheEarlierAccount)

    @Test
    fun removingAnOperatorsAccount() = assertTakesOnlyTheYesToWhatItSays(EndQuestions.removeTheOperatorsAccount)

    @Test
    fun deletingTheAccount() = assertTakesOnlyTheYesToWhatItSays(EndQuestions.deleteTheAccount)

    /** Every kind has its own line, and the lines come after what autofill left. */
    @Test
    fun everyKindIsSaidAfterWhatAutofillLeft() {
        val kinds = CopyKey.entries.filter { it.name.startsWith("UNTOLD_") } - CopyKey.UNTOLD_GOES - CopyKey.UNTOLD_OPERATOR_HELD
        for (q in EndQuestions.all) {
            val b = q.bed()
            b.notes(q.end, kinds)
            b.holds(LeftByAutofill.LOGINS, 1)
            b.holds(LeftByAutofill.PASSKEYS, 2)
            q.ask(b)
            assertSays(q, b, kinds, "every kind")
            val left = listOf(LeftByAutofill.LOGINS.words(q.end, 1), LeftByAutofill.PASSKEYS.words(q.end, 2))
            assertEquals(left, q.said(b).dropLast(kinds.size + 1 + q.closing).takeLast(2), "${q.end}: what autofill left comes before them")
            b.crashes.none()
        }
    }

    /** Each of them is announced. Where they stand alone in a question that a press opened, the focus goes to the first. */
    @Test
    fun eachIsAnnouncedAndTheFocusGoesToTheFirst() {
        for (q in EndQuestions.all) {
            val b = q.bed()
            b.notes(q.end, listOf(CopyKey.UNTOLD_UNFINISHED))
            q.ask(b)
            val rows = b.rows(q.lines).takeLast(2)
            assertEquals(lines(q.end, listOf(CopyKey.UNTOLD_UNFINISHED)), rows.map { it.text.shown() }, "${q.end}")
            // The operator's question is the system's own alert, which needs no announcement from the app.
            if (q.end != PhoneEnd.REMOVE_OPERATORS_ACCOUNT) assertTrue(rows.all { it.announceKey != null }, "${q.end}: announced")
            if (q.end != PhoneEnd.DELETE_ACCOUNT && q.said(b).size == 2) assertNotNull(rows.first().focusKey, "${q.end}: the focus goes to the first")
            b.crashes.none()
        }
    }

    /** No question says that every change was synced while there is something to tell. */
    @Test
    fun noQuestionSaysThatEverythingWasSyncedBesideThem() {
        for (q in listOf(EndQuestions.forgetTheAccountWithNoAnswer, EndQuestions.forgetTheEarlierAccount, EndQuestions.removeTheOperatorsAccount)) {
            val none = q.bed()
            q.ask(none)
            assertEquals(1, q.said(none).count { SYNCED in it }, "the bed: ${q.end} says so where there is nothing to tell")
            val b = q.bed()
            b.notes(q.end, listOf(CopyKey.UNTOLD_MESSAGES))
            q.ask(b)
            assertSays(q, b, listOf(CopyKey.UNTOLD_MESSAGES), "messages")
            assertEquals(emptyList(), q.said(b).filter { SYNCED in it }, "${q.end}")
            b.crashes.none()
        }
    }

    /** The ids of the press that opens the operator's question and of its yes, over the [account] held here. */
    private fun operatorsPresses(account: EndBed.() -> FakeScript.HeldOperator): List<String> {
        val q = EndQuestions.removeTheOperatorsAccount
        val b = q.bed()
        b.engine.script.heldAsOperator = b.account()
        q.ask(b)
        return listOf(b.presses("${EndQuestions.OPERATOR}.remove.").single().id, assertNotNull(q.drawn(b), "the bed: the question").id)
    }

    /** A press kept from a card that had something else to tell, the yes or the one before it, finds no press of its id. */
    @Test
    fun theOperatorsPressesStandForWhatThereIsToTell() {
        val messages = operatorsPresses { held(untold = setOf(CopyKey.UNTOLD_MESSAGES)) }
        assertEquals(messages, operatorsPresses { held(untold = setOf(CopyKey.UNTOLD_MESSAGES)) }, "the bed: the same words, the same ids")
        for ((one, two) in messages.zip(operatorsPresses { held(untold = setOf(CopyKey.UNTOLD_NOT_SAVED)) })) {
            assertNotEquals(one, two, "something else to tell, so another id")
        }
    }

    /** The same for a press kept from a card that didn't say yet that changes may not be stored here. */
    @Test
    fun theOperatorsPressesStandForWhatTheCardSays() {
        val before = operatorsPresses { held(unsent = null) }
        assertEquals(before, operatorsPresses { held(unsent = null) }, "the bed: the same words, the same ids")
        for ((one, two) in before.zip(operatorsPresses { held(notStored = true, unsent = null) })) {
            assertNotEquals(one, two, "changes that may not be stored here, so another id")
        }
    }

    /** The question says it too, right after the line about this phone's copy: the card may be out of sight by then. */
    @Test
    fun theOperatorsQuestionSaysThatChangesMayNotBeStoredHere() {
        fun question(notStored: Boolean): List<String> {
            val q = EndQuestions.removeTheOperatorsAccount
            val b = q.bed()
            b.engine.script.heldAsOperator = b.held(notStored, setOf(CopyKey.UNTOLD_MESSAGES), unsent = null)
            q.ask(b)
            b.crashes.none()
            return q.said(b)
        }
        val without = question(false)
        val expected = listOf(without.first(), words(CopyKey.OPERATOR_HELD_NOT_STORED_UNKNOWN)) + without.drop(1)
        assertEquals(expected, question(true), "the question, line by line")
    }

    /** The card of the operator's account says in a paragraph of its own that this phone may not have stored every change. */
    @Test
    fun theOperatorsCardSaysThatChangesMayNotBeStoredHere() {
        fun card(notStored: Boolean): String {
            val b = EndQuestions.removeTheOperatorsAccount.bed()
            b.engine.script.heldAsOperator = b.held(notStored)
            // The stand-in makes the card on show anew when a count is set, so one is set first.
            b.engine.script.heldCopiesAtForget(1)
            b.engine.publish()
            b.seen()
            val card = b.all().filterIsInstance<IphoneRow.Notice>().single { it.id == EndQuestions.OPERATOR }
            b.crashes.none()
            return card.text.shown()
        }
        assertEquals(card(false) + "\n\n" + words(CopyKey.OPERATOR_HELD_NOT_STORED_UNKNOWN), card(true), "the card, paragraph by paragraph")
    }

    // ---- the sign-out ----

    /** The sign-out's question at both of its steps, over a change that was not sent. */
    @Test
    fun theSignOutSaysThemAtBothSteps() {
        val b = EndQuestions.signOut.bed()
        b.engine.offlineSave("Bank")
        b.notes(PhoneEnd.SIGN_OUT, listOf(CopyKey.UNTOLD_NOT_SAVED))
        val expected = listOf(IphoneText.of(CopyLine.of(CopyKey.SIGN_OUT_UNSENT_LOST_ONE, "1")).shown()) + lines(PhoneEnd.SIGN_OUT, listOf(CopyKey.UNTOLD_NOT_SAVED))
        EndQuestions.signOut.ask(b)
        assertEquals(expected, EndQuestions.signOut.said(b), "the first step")
        EndQuestions.signOut.yes(b)
        assertEquals(1, b.presses("${LossBed.ASK}.yes.second").size, "the bed: a second step follows")
        assertEquals(expected, EndQuestions.signOut.said(b), "the second step")
        b.crashes.none()
    }

    /** Where they are all the question says, its one yes signs out, once they have been on show for the hold. */
    @Test
    fun whereTheyStandAloneTheYesOfTheSignOutWaitsForThem() {
        val b = EndQuestions.signOut.bed()
        b.notes(PhoneEnd.SIGN_OUT, listOf(CopyKey.UNTOLD_MESSAGES))
        EndQuestions.signOut.ask(b)
        EndQuestions.signOut.yes(b)
        assertEquals(emptyList(), b.made, "the yes given as the question opens does nothing")
        b.read()
        EndQuestions.signOut.yes(b)
        assertEquals(listOf(PhoneEnd.SIGN_OUT), b.made, "once the lines have stood long enough, it is taken")
        b.crashes.none()
    }

    /** The made-up engine, whose send before a sign-out leaves changes behind. */
    private class SendsNotAll(fake: FakeAppApi) : AppApi by fake {
        override suspend fun sendBeforeSignOut(check: SignOutCheck): SendFirstResult = SendFirstResult.NOT_ALL_SENT
    }

    /** What sending first answered comes after them. */
    @Test
    fun whatSendingFirstAnsweredComesAfterThem() {
        val b = LossBed(wrap = { SendsNotAll(it) }) {
            it.offlineSave("Bank")
            it.script.untoldAtSignOut = setOf(CopyKey.UNTOLD_NOT_SAVED)
        }
        fun said() = b.all().filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith("${LossBed.ASK}.line.") }.map { it.text.shown() }
        b.askToSignOut()
        val before = said()
        assertEquals(lines(PhoneEnd.SIGN_OUT, listOf(CopyKey.UNTOLD_NOT_SAVED)), before.takeLast(2), "last, before any send")
        b.tap("${LossBed.ASK}.sendFirst")
        assertEquals(before, said().dropLast(1), "the answer comes after them")
        b.crashes.none()
    }

    /** The lock screen says them, and so does its question over a copy that can't be opened, after that question's own lines. */
    @Test
    fun theLockScreensSignOutSaysThem() {
        for (opens in listOf(true, false)) {
            val b = EndQuestions.signOut.bed()
            b.notes(PhoneEnd.SIGN_OUT, listOf(CopyKey.UNTOLD_NOT_SAVED))
            if (!opens) b.engine.script.openingFails(true)
            b.screens.actions.lock()
            b.seen()
            b.tap("lock.signOut")
            val first = words(if (opens) CopyKey.SIGN_OUT_UNSENT_UNKNOWN else CopyKey.SIGN_OUT_COPY_UNOPENABLE)
            assertEquals(listOf(first) + lines(PhoneEnd.SIGN_OUT, listOf(CopyKey.UNTOLD_NOT_SAVED)), b.said("${LossBed.LOCK_ASK}.line."), "the copy opens: $opens")
            b.crashes.none()
        }
    }

    /** A switch to another server signs out here too. Its page says them, and its press is red and counts only after a second. */
    @Test
    fun aSwitchSaysThemBeforeItGoesOn() {
        val b = EndBed(FakeScene.OPENED_OTHER_INSTANCE)
        b.notes(PhoneEnd.SIGN_OUT, listOf(CopyKey.UNTOLD_MESSAGES))
        b.seen()
        assertEquals(lines(PhoneEnd.SIGN_OUT, listOf(CopyKey.UNTOLD_MESSAGES)), b.said("${IphoneOpenedRows.UNSENT}.line."), "before any tap")
        assertEquals(IphonePressStyle.DANGER, b.press(IphoneOpenedRows.SWITCH).style, "its own tap gives them up")
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(true, b.signedIn, "a tap as they come up signs nobody out")
        b.read()
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(false, b.signedIn, "once they have stood long enough, it goes on")
        b.crashes.none()
    }

    // ---- a stopped copy: the sign-out, and the forgetting after no answer, leave the caught logins here ----

    /** What the question says of the logins that stay: [waiting] of them; null: the phone cannot tell. */
    private fun kept(waiting: Int?, one: CopyKey, many: CopyKey, unknown: CopyKey): String = IphoneText.of(
        when (waiting) {
            null -> CopyLine.of(unknown)
            1 -> CopyLine.of(one)
            else -> CopyLine.of(many, waiting.toString())
        },
    ).shown()

    private fun keptAtSignOut(waiting: Int?): String =
        kept(waiting, CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_ONE, CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_MANY, CopyKey.SIGN_OUT_CAUGHT_LOGINS_KEPT_UNKNOWN)

    /** The sign-out of a stopped copy keeps the caught logins: at both steps it says so, before the passkeys, and calls none of them lost. */
    @Test
    fun theSignOutOfAStoppedCopySaysThatTheLoginsStay() {
        for (waiting in listOf<Int?>(1, 2, null)) {
            val q = EndQuestions.signOut
            val b = q.bed()
            b.engine.script.jumpStopsTheCopy()
            b.seen()
            b.holds(LeftByAutofill.LOGINS, waiting)
            b.holds(LeftByAutofill.PASSKEYS, 1)
            q.ask(b)
            val expected = listOf(keptAtSignOut(waiting), LeftByAutofill.PASSKEYS.words(PhoneEnd.SIGN_OUT, 1))
            assertEquals(expected, q.said(b).filter { "autofill" in it }, "waiting: $waiting: the first step")
            q.yes(b)
            assertEquals(1, b.presses("${LossBed.ASK}.yes.second").size, "the bed: a second step follows")
            assertEquals(expected, q.said(b).filter { "autofill" in it }, "waiting: $waiting: the second step")
            b.crashes.none()
        }
    }

    /** The lock screen's question over a copy that stopped and can't be opened, with one login from autofill. It has one step. */
    private fun oneAnswerOverAStoppedCopy(): EndBed {
        val b = EndQuestions.signOut.bed()
        b.engine.script.jumpStopsTheCopy()
        b.seen()
        b.holds(LeftByAutofill.LOGINS, 1)
        b.engine.script.openingFails(true)
        b.screens.actions.lock()
        b.seen()
        b.tap("lock.signOut")
        return b
    }

    @Test
    fun overAStoppedCopyThatCannotBeOpenedTheLoginsThatStayAreSaid() {
        val b = oneAnswerOverAStoppedCopy()
        assertEquals(listOf(words(CopyKey.SIGN_OUT_COPY_UNOPENABLE), keptAtSignOut(1)), b.said("${LossBed.LOCK_ASK}.line."), "the one step, line by line")
        b.crashes.none()
    }

    /** Its yes counts only once the line about those logins has been on show for the hold. */
    @Test
    fun overAStoppedCopyThatCannotBeOpenedTheYesWaitsForThatLine() {
        val b = oneAnswerOverAStoppedCopy()
        b.tap("${LossBed.LOCK_ASK}.yes.delete")
        assertEquals(emptyList(), b.made, "the yes given as the question opens does nothing")
        b.read()
        b.tap("${LossBed.LOCK_ASK}.yes.delete")
        assertEquals(listOf(PhoneEnd.SIGN_OUT), b.made, "once the lines have stood long enough, it is taken")
        b.crashes.none()
    }

    /** The same for the forgetting after no answer, on the lock screen: Settings doesn't offer it over a stopped copy. */
    @Test
    fun theForgettingOverAStoppedCopySaysThatTheLoginsStay() {
        for (waiting in listOf<Int?>(1, 2, null)) {
            val b = EndQuestions.forgetTheAccountWithNoAnswer.bed()
            b.engine.script.jumpStopsTheCopy()
            b.seen()
            b.holds(LeftByAutofill.LOGINS, waiting)
            b.holds(LeftByAutofill.PASSKEYS, 1)
            b.screens.actions.lock()
            b.seen()
            b.tap("lock.deletionForget.offer")
            val stay = kept(
                waiting, CopyKey.DELETION_UNKNOWN_FORGET_CAUGHT_LOGINS_KEPT_ONE, CopyKey.DELETION_UNKNOWN_FORGET_CAUGHT_LOGINS_KEPT_MANY,
                CopyKey.DELETION_UNKNOWN_FORGET_CAUGHT_LOGINS_KEPT_UNKNOWN,
            )
            val expected = listOf(stay, LeftByAutofill.PASSKEYS.words(PhoneEnd.FORGET_AFTER_NO_ANSWER, 1))
            assertEquals(expected, b.said("lock.deletionForget.line.").filter { "autofill" in it }, "waiting: $waiting")
            b.crashes.none()
        }
    }

    @Test
    fun twin_withNothingToTellNoLineIsAdded() {
        val any = CopyKey.entries.filter { it.name.startsWith("UNTOLD_") }.map { words(it) }
        for (q in EndQuestions.all) {
            val b = q.bed()
            q.ask(b)
            assertEquals(emptyList(), q.said(b).filter { it in any }, "${q.end}")
            b.crashes.none()
        }
    }

    private companion object {
        const val SYNCED = "Every change"
    }
}
