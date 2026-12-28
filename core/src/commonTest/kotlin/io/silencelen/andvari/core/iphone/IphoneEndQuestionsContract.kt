package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What autofill left on this phone for an account waits here until the account's vault opens ([LeftByAutofill]). Each
 * question on the iPhone that ends an account here or forgets a server says how much of it waits, after the rest of what
 * its yes does. That yes stands for the number the question said: if another one came meanwhile, the yes does nothing and
 * the new number is said first.
 */
abstract class IphoneEndQuestionsContract internal constructor(private val left: LeftByAutofill) {
    /**
     * [q] says the one that waits. Then a second one comes, and then the phone can no longer tell: each time the yes to
     * what the question said before does nothing, the page says why where it has a place for that, and the question says
     * what is true now. The yes to that is taken.
     */
    private fun assertTakesOnlyTheYesToWhatItSays(q: EndQuestion) {
        val b = q.bed()
        b.holds(left, 1)
        q.ask(b)
        q.assertSays(b, left, 1, "one waits")
        for (waiting in listOf<Int?>(2, null)) {
            b.read()
            val drawn = q.drawn(b)
            b.holds(left, waiting)
            q.yes(b, drawn)
            assertEquals(emptyList(), b.made, "waiting: $waiting: the yes to another number does nothing")
            if (q.why != null) assertEquals(changed(q), b.said(q.why).singleOrNull(), "waiting: $waiting: why nothing was done")
            q.askAgain(b)
            q.assertSays(b, left, waiting, "waiting: $waiting")
        }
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

    /** Its question is the system's own alert, gone at any answer: the first screen says why, and it is asked again. */
    @Test
    fun removingAnOperatorsAccount() = assertTakesOnlyTheYesToWhatItSays(EndQuestions.removeTheOperatorsAccount)

    @Test
    fun deletingTheAccount() = assertTakesOnlyTheYesToWhatItSays(EndQuestions.deleteTheAccount)

    /**
     * The engine shows a new deletion screen at every change of what goes, such as a change that now waits to be sent. A
     * press of the row drawn before that deletes nothing, whether or not the page was read again since: the page says
     * why, and what goes now. The press of the row drawn with that is taken.
     */
    @Test
    fun theDeletePressStandsForWhatThePageSaidAsItWasDrawn() {
        val q = EndQuestions.deleteTheAccount
        for (waiting in listOf(2, 1)) for (readAgain in listOf(false, true)) {
            val what = "waiting: $waiting, the page read again: $readAgain"
            val b = q.bed()
            b.holds(left, 1)
            q.ask(b)
            q.assertSays(b, left, 1, what)
            assertEquals(emptyList(), q.others(b), "the bed: nothing else goes")
            val drawn = b.press(IphoneDeletionRows.DELETE)
            b.engine.script.deletionTakes(1, 0)
            b.holds(left, waiting)
            b.engine.publish()
            b.seen()
            if (readAgain) b.all()
            b.tap(drawn, b.typedToDelete())
            assertEquals(emptyList(), b.made, "$what: nothing is deleted")
            assertEquals(changed(q), b.said(IphoneDeletionRows.SAID).singleOrNull(), "$what: why")
            q.assertSays(b, left, waiting, "$what: what waits now")
            assertTrue(q.others(b).isNotEmpty(), "$what: the change that goes too")
            b.read()
            q.yes(b)
            assertEquals(listOf(PhoneEnd.DELETE_ACCOUNT), b.made, "$what: the press of the row drawn with that is taken")
            b.crashes.none()
        }
    }

    /**
     * A person types before they can press Delete account, so the page holds that press only where a number changed while
     * the page stood. A tap right after that may have been meant for the number before: it deletes nothing, and the page
     * says why. Drawn again with the same number, the page takes a tap at once.
     */
    @Test
    fun aTapOnDeleteRightAfterANewNumberDeletesNothing() {
        val q = EndQuestions.deleteTheAccount
        for (waiting in listOf(2, 1)) {
            val b = q.bed()
            b.holds(left, 1)
            q.ask(b)
            b.holds(left, waiting)
            b.engine.publish()
            b.seen()
            q.assertSays(b, left, waiting, "waiting: $waiting: the page drawn again")
            q.yes(b)
            if (waiting != 1) {
                assertEquals(emptyList(), b.made, "the tap right after a new number deletes nothing")
                assertEquals(changed(q), b.said(IphoneDeletionRows.SAID).singleOrNull(), "why nothing was done")
                b.read()
                q.yes(b)
            }
            assertEquals(listOf(q.end), b.made, "waiting: $waiting: the press is taken")
            b.crashes.none()
        }
    }

    /**
     * The engine may show an old account's second step again by itself, and the page may draw it before the model has
     * followed. Its yes stands for the number that was drawn.
     */
    @Test
    fun theYesForAnEarlierAccountStandsForTheNumberFirstDrawn() {
        val q = EndQuestions.forgetTheEarlierAccount
        val b = q.bed()
        b.holds(left, 1)
        q.ask(b)
        val entry = b.engine.entry
        entry.keepEarlierAccount(assertNotNull(b.engine.snapshot.earlierAccount, "the bed: the second step"))
        assertTrue(entry.askToForgetEarlierAccount(assertNotNull(b.engine.snapshot.earlierAccount, "the bed: the offer")), "the bed: the second step again")
        q.assertSays(b, left, 1, "as first drawn")
        val drawn = b.press("frame.earlier.second.confirm")
        b.holds(left, 2)
        b.seen()
        b.read()
        b.tap(drawn)
        assertEquals(emptyList(), b.made, "the yes to the number that was drawn forgets nothing")
        q.assertSays(b, left, 2, "the number now")
        b.read()
        q.yes(b)
        assertEquals(listOf(q.end), b.made, "the yes to that is taken")
        b.crashes.none()
    }

    /** They cannot be read as the question opens: each says that the phone can't tell, and none says that nothing waits. */
    @Test
    fun aNumberThatCannotBeReadIsSaidAsNotKnown() {
        for (q in EndQuestions.all) {
            val b = q.bed()
            b.holds(left, null)
            q.ask(b)
            q.assertSays(b, left, null, "${q.end}")
            b.crashes.none()
        }
    }

    /**
     * The questions about a server and the sign-out read the number again at each change on the screen: a new one is said
     * without a yes, and the hold starts anew. Where nothing new was said, the hold goes on.
     */
    @Test
    fun aNewNumberIsSaidByItself() {
        for (q in listOf(EndQuestions.forgetThisServer, EndQuestions.forgetTheServerThere, EndQuestions.signOut)) for (waiting in listOf(1, 2)) {
            val b = q.bed()
            b.holds(left, 1)
            q.ask(b)
            b.read()
            b.holds(left, waiting)
            b.seen()
            q.assertSays(b, left, waiting, "${q.end}, waiting: $waiting")
            q.yes(b)
            assertEquals(if (waiting == 1) listOf(q.end) else emptyList(), b.made, "${q.end}, waiting: $waiting: the yes given at once")
            b.crashes.none()
        }
    }

    /**
     * A yes right after the question opened, or right after its number changed, may be the second touch of a double tap:
     * the line is still unread. The deletion's page holds its press only after a new number
     * ([aTapOnDeleteRightAfterANewNumberDeletesNothing]). The operator's question is an alert, gone at any answer.
     */
    @Test
    fun theYesCountsOnlyOnceTheNumberHasStoodLongEnough() {
        val held = listOf(
            EndQuestions.forgetThisServer, EndQuestions.forgetTheServerThere, EndQuestions.forgetTheAccountWithNoAnswer, EndQuestions.forgetTheEarlierAccount,
            EndQuestions.signOut,
        )
        for (q in held) {
            val b = q.bed()
            b.holds(left, 1)
            q.ask(b)
            q.yes(b)
            assertEquals(emptyList(), b.made, "${q.end}: the yes given as the question opens does nothing")
            b.read()
            val drawn = q.drawn(b)
            b.holds(left, 2)
            q.yes(b, drawn)
            assertEquals(emptyList(), b.made, "${q.end}: the yes to another number does nothing")
            q.askAgain(b)
            q.assertSays(b, left, 2, "${q.end}: the new number")
            q.yes(b)
            assertEquals(emptyList(), b.made, "${q.end}: the yes given at once does nothing")
            b.read()
            q.yes(b)
            assertEquals(listOf(q.end), b.made, "${q.end}: once the new number has stood long enough, the yes is taken")
            b.crashes.none()
        }
    }

    /** A question about a server counts what waits for every account there; one about an account, only what waits for that account at its server. */
    @Test
    fun onlyWhatTheQuestionIsAboutIsCounted() {
        for (q in EndQuestions.all) {
            val b = q.bed()
            val own = b.whose()
            b.leaves(left, "own", own)
            b.leaves(left, "another", EndAccount(own.origin, "another-account"))
            q.beside(b).forEachIndexed { i, account -> b.leaves(left, "beside-$i", account) }
            q.ask(b)
            val everyAccount = q.end == PhoneEnd.FORGET_THIS_SERVER || q.end == PhoneEnd.FORGET_THE_SERVER_THERE
            q.assertSays(b, left, if (everyAccount) 2 else 1, "${q.end}")
            b.crashes.none()
        }
    }

    /** Where the question has nothing else to say, the line is its only one, and a screen reader is sent to it. */
    @Test
    fun aScreenReaderIsSentToTheLineWhereItStandsAlone() {
        for (q in listOf(EndQuestions.forgetThisServer, EndQuestions.forgetTheServerThere, EndQuestions.signOut)) {
            val b = q.bed()
            b.holds(left, 1)
            q.ask(b)
            val line = b.rows(q.lines).singleOrNull()
            assertEquals(left.words(q.end, 1), line?.text?.shown(), "${q.end}: the only line")
            assertNotNull(line?.focusKey, "${q.end}: the focus goes to it")
            b.crashes.none()
        }
    }

    /** No question says that every change was synced while something from autofill waits, or while the phone cannot tell. */
    @Test
    fun noQuestionSaysThatEverythingWasSyncedBesideThem() {
        for (q in listOf(EndQuestions.forgetTheAccountWithNoAnswer, EndQuestions.forgetTheEarlierAccount, EndQuestions.removeTheOperatorsAccount)) {
            val none = q.bed()
            q.ask(none)
            assertEquals(1, q.said(none).count { SYNCED in it }, "the bed: ${q.end} says so where nothing waits")
            for (waiting in listOf<Int?>(1, null)) {
                val b = q.bed()
                b.holds(left, waiting)
                q.ask(b)
                q.assertSays(b, left, waiting, "${q.end}, waiting: $waiting")
                assertEquals(emptyList(), q.others(b).filter { SYNCED in it }, "${q.end}, waiting: $waiting")
                b.crashes.none()
            }
        }
    }

    /** A yes kept from a question that said another number finds no press of its id. */
    @Test
    fun theYesOfAnOperatorsAccountStandsForTheNumberItsQuestionSaid() {
        fun yes(waiting: Int): String {
            val b = EndQuestions.removeTheOperatorsAccount.bed()
            b.holds(left, waiting)
            EndQuestions.removeTheOperatorsAccount.ask(b)
            return assertNotNull(EndQuestions.removeTheOperatorsAccount.drawn(b), "the bed: the question").id.also { b.crashes.none() }
        }
        assertEquals(yes(1), yes(1), "the bed: the same words, the same mark")
        assertNotEquals(yes(1), yes(2))
    }

    @Test
    fun twin_whereNothingWaitsNoLineIsAddedAndTheYesIsTaken() {
        for (q in EndQuestions.all) {
            val b = q.bed()
            q.ask(b)
            assertEquals(q.others(b), q.said(b), "${q.end}: no line about autofill")
            b.read()
            q.yes(b)
            assertEquals(listOf(q.end), b.made, "${q.end}: the yes is taken")
            b.crashes.none()
        }
    }

    private companion object {
        const val SYNCED = "Every change"

        /** Why the yes to [q] did nothing, as the page says it. The deletion of the account has a line of its own for that. */
        fun changed(q: EndQuestion): String =
            (if (q === EndQuestions.deleteTheAccount) IphoneText.of(CopyKey.DELETION_PAGE_CHANGED) else IphoneText.ph(IphonePlaceholder.TROUBLE_STALE)).shown()
    }
}
