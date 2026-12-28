package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.client.onboard.EstablishedSession
import io.silencelen.andvari.core.client.onboard.SessionSink
import io.silencelen.andvari.core.client.session.SessionKeeper

/**
 * The session keeper as the recoveries' sink, unchanged in everything it answers, counting [notTaken]: a recovery's
 * engine ends a session unkept only after the server answered its commit with that session (the account could not be
 * opened from it: a fault while opening). So a stop that comes after such a call is a stop AFTER the commit, where the
 * new master password is in force and the old kit no longer works, and is never said as "nothing was committed".
 * [answered] is told the server and the account of each commit whose session the keeper was handed ([take]).
 */
internal class CommitWatch(
    private val keeper: SessionKeeper,
    private val answered: (origin: String, userId: String) -> Unit = { _, _ -> },
) : SessionSink by keeper {
    /** How many sessions a commit's answer opened that this device did not take. */
    var notTaken: Long = 0L
        private set

    /**
     * The server took a recovery's commit, made with the recovery kit or with the operator's help, and answered it with
     * [session]. The keeper takes the session or refuses it, and its answer is handed on. With the commit, the server ended
     * every earlier sign-in of that account and made a new device entry, so [answered] is called whether the keeper took the
     * session or not. If the keeper's take throws, [answered] isn't called.
     *
     * Two kinds of answer never get here, so [answered] isn't called for them:
     * - One that comes after the person left the recovery. It isn't opened ([EngineEntry.lateOutcome]).
     * - One that this device refuses before there is a session: the new recovery piece's id is missing or malformed, or the
     *   session's opening refuses it ([io.silencelen.andvari.core.client.onboard.SessionOpener]). It isn't trusted, so
     *   nothing is taken as ended.
     */
    override suspend fun take(session: EstablishedSession): String? {
        val refused = keeper.take(session)
        answered(session.origin, session.userId)
        return refused
    }

    override suspend fun notTaken(origin: String, accessToken: String, refreshToken: String) {
        notTaken++
        keeper.notTaken(origin, accessToken, refreshToken)
    }
}
