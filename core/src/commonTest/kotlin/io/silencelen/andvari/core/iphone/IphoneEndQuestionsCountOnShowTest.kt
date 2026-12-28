package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.client.OriginCanon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The number that a question says is the number that its yes stands for. The engine counts what autofill left as it hands
 * the question over, and the iPhone says that count and never one of its own: read again a moment later, the queue may
 * hold more. Two questions aren't tested here, because neither says another number while it stands: the one after a
 * deletion that got no answer closes at a new count, and the operator's card is counted only when it's made.
 */
class IphoneEndQuestionsCountOnShowTest {
    /** A queue that holds one more at every reading, until [stopAt] is set: from then on it holds that many. */
    private class Growing(private val one: (Int) -> ByteArray, private val inner: InMemorySaveQueue = InMemorySaveQueue()) : SaveQueueStore by inner {
        var stopAt: Int? = null
        private var readings = 0

        override fun entries(): Map<String, ByteArray> {
            val now = stopAt ?: ++readings
            return (0 until now).associate { "own-$it" to one(it) }
        }
    }

    /**
     * Whatever number [q] says while the queue grows, the yes to it is taken as soon as the queue holds exactly that many:
     * the number on show is the one the engine counted for this question.
     */
    private fun assertTheYesStandsForTheNumberOnShow(q: EndQuestion, left: LeftByAutofill) {
        val b = q.bed()
        val account = b.whose()
        val queue = Growing({ left.kept(OriginCanon.canonicalOrigin(account.origin), account.userId) })
        left.readFrom(b.engine.script, queue)
        q.ask(b)
        val said = q.said(b)
        val shown = assertNotNull((1..MOST).firstOrNull { left.words(q.end, it) in said }, "${q.end}, $left: the question says how many wait: $said")
        queue.stopAt = shown
        b.read()
        q.yes(b)
        assertEquals(listOf(q.end), b.made, "${q.end}, $left: the yes to $shown is taken")
        b.crashes.none()
    }

    private val asked = EndQuestions.all - EndQuestions.forgetTheAccountWithNoAnswer - EndQuestions.removeTheOperatorsAccount

    @Test
    fun forLoginsThatAutofillCaught() = asked.forEach { assertTheYesStandsForTheNumberOnShow(it, LeftByAutofill.LOGINS) }

    @Test
    fun forPasskeysThatAutofillMade() = asked.forEach { assertTheYesStandsForTheNumberOnShow(it, LeftByAutofill.PASSKEYS) }

    private companion object {
        /** More readings than any of these questions needs to come up. */
        const val MOST = 200
    }
}
