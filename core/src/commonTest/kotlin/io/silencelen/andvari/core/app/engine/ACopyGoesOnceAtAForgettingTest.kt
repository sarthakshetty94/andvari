package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.Question
import io.silencelen.andvari.core.client.session.SessionKeeper
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The account's copy goes with the first step of a forgetting, before the end itself. Where the platform says that no copy
 * lies there any more, the end doesn't delete it a second time. One that lies there again goes too, also where the platform
 * can't tell. A copy that the device wouldn't delete isn't taken for gone.
 */
class ACopyGoesOnceAtAForgettingTest {
    private val questions = linkedMapOf<String, suspend () -> Question>(
        "forgetting the server" to { TheVeryEntriesRig.forgettingTheServer() },
        "forgetting the account after a deletion with no answer" to { TheVeryEntriesRig.forgettingAfterAnUnansweredDeletion() },
    )

    @Test fun aRefusedDeletionStopsTheYes_andTheNextYesDeletesTheCopyOnce() = runBlocking<Unit> {
        for ((end, question) in questions) {
            val q = question()
            val files = q.e.files
            files.failDelete = true
            assertEquals<Any?>(PlainResult.NOT_ALL_REMOVED, q.yes(q.ask()), "$end: the device couldn't remove everything")
            assertTrue(q.copy in files.caches, "$end: the copy stays")
            files.failDelete = false
            files.deleted.clear()
            assertEquals(q.done, q.yes(q.ask()), "$end: the next yes is taken")
            assertFalse(q.copy in files.caches, "$end: the copy goes")
            assertEquals(1, files.deleted.count { it == q.copy }, "$end: how often the device was asked to delete the copy")
        }
    }

    /** [told]: the platform can tell whether a copy lies there. */
    @Test fun aCopyThatLiesThereAgainGoesWithTheEnd() = runBlocking<Unit> {
        for (told in listOf(true, false)) for ((end, question) in questions) {
            val q = question()
            val files = q.e.files
            files.noAtRestCheck = !told
            val asked = q.ask()
            var hadGone: Boolean? = null
            q.e.stop.at = { key, _ ->
                if (key == SessionKeeper.OWN_ENDS_KEY && hadGone == null) {
                    hadGone = q.copy !in files.caches
                    files.open(q.copy, q.of.second)
                }
                false
            }
            assertEquals(q.done, q.yes(asked), "$end: the yes is taken")
            assertEquals(true, hadGone, "rig: $end: the copy had gone, and lay there again before the end")
            assertFalse(q.copy in files.caches, "$end, where the platform ${if (told) "can" else "can't"} tell whether a copy lies there: one stays")
        }
    }
}
