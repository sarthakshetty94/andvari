package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.crypto
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.filedFor
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.client.session.SessionKeeper
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The mark an end keeps at rest names, by their ids, the caught logins that its question counted. The start that finishes
 * the end takes those and no others, and it finishes it wherever the app stopped, also after the list of the copies held
 * let go of the account. So it is for the mark of a sign-out, of a forgotten server, of a forgotten account, of a wipe that
 * waited behind a run of the server's rule, and of a forgotten earlier account. A mark that names none takes none, and so
 * does one whose field doesn't read. (A mark with no such field, as an earlier build wrote it, takes every login of the
 * account, as before: [EngineCaughtLoginsAfterACutEndTest].)
 */
class AMarkAtRestNamesTheLoginsThatGoTest {

    /** The account whose end was cut, on this device beside the account signed in. */
    private val going = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"

    /** A mark at rest: which end's, where it lies, and how it is written for the end of [going] at an address, with a field. */
    private class Mark(val of: String, val key: String, val written: (origin: String, field: String) -> String)

    private val marks = listOf(
        Mark("a sign-out", SessionKeeper.OWN_ENDS_KEY) { origin, field -> "$origin|$going|${SessionKeeper.OWN_END_SIGNING_OUT}|$field" },
        Mark("a forgotten server", SessionKeeper.OWN_ENDS_KEY) { origin, field -> "$origin|$going|${SessionKeeper.OWN_END_FORGOTTEN}|$field" },
        Mark("a forgotten account", SessionKeeper.OWN_ENDS_KEY) { origin, field -> "$origin|$going|${SessionKeeper.OWN_END_FORGOTTEN_ACCOUNT}|$field" },
        Mark("a wipe that waited", PolicyWipeMarks.OWN_KEY) { origin, field -> "$origin|$going|${CopyDeletion.SIGNED_OUT.name}|$field" },
        Mark("a forgotten earlier account", EngineAppApi.FORGETTING_KEY) { origin, field -> """[["$origin","dora@example.com","$going","tie:no","$field","$origin"]]""" },
    )

    /** What is left after the start, for each of the marks. */
    private fun each(left: List<String>): Map<String, List<String>> = marks.associate { it.of to left }

    /**
     * Two logins wait for [going], whose copy lies here at rest and is no longer in the list of the copies held; the app
     * stops with one of the marks at rest, whose field [field] makes from the first one's id, and starts again. What is left
     * of it, for each of the marks: which of the two logins, and the copy or the mark itself, where the start left the end
     * unfinished.
     */
    private suspend fun leftAfterTheStart(field: (firstId: String) -> String): Map<String, List<String>> = marks.associate { mark ->
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val origin = e.account().first
        val two = mapOf(e.queue.filedFor(origin, going) to "the first", e.queue.filedFor(origin, going) to "the second")
        val copy = EngineVault.cacheName(e.app, origin, going)
        e.files.open(copy, going).close()
        e.state.set(mark.key, mark.written(origin, field(two.keys.first())))
        e.app.close()
        RestoredStopRig.env(crypto, from = e)
        val unfinished = listOfNotNull("the copy".takeIf { copy in e.files.caches }, "the mark".takeIf { e.state.get(mark.key) != null })
        mark.of to two.filterKeys { it in e.queue.entries() }.values.toList() + unfinished
    }

    @Test fun theStartTakesTheLoginsTheMarkNames() = runBlocking<Unit> {
        assertEquals(each(listOf("the second")), leftAfterTheStart { "caught:$it" })
    }

    @Test fun aMarkThatNamesNoneTakesNone() = runBlocking<Unit> {
        assertEquals(each(listOf("the first", "the second")), leftAfterTheStart { "caught:" })
    }

    @Test fun aFieldThatDoesNotReadTakesNone() = runBlocking<Unit> {
        assertEquals(each(listOf("the first", "the second")), leftAfterTheStart { "caught:not an id" })
    }

    /**
     * A sign-out stopped on the way, and its mark stands. Another login waits by the time the person signs out again, and the
     * app stops right after that yes: the start takes every login that the later question counted.
     */
    @Test fun theStartTakesWhatTheLaterYesCovered() = runBlocking<Unit> {
        val q = TheVeryEntriesRig.signingOut()
        q.e.app.keeper.signOutUnderWay(setOf(q.counted))
        q.file()
        val asked = q.ask()
        q.e.stop.at = { key, _ -> key != SessionKeeper.OWN_ENDS_KEY }
        runCatching { q.yes(asked) }
        assertEquals(true, q.e.stop.stopped, "rig: the app stopped at the first write after the mark")
        q.e.app.close()
        RestoredStopRig.env(crypto, from = q.e)
        assertEquals(emptySet(), q.waiting(), "a login that the later question counted still waits")
    }
}
