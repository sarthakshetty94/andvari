package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.Application
import io.ktor.server.request.ApplicationReceivePipeline
import io.ktor.util.pipeline.PipelinePhase
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout

/** How long the rig waits for the route to reach the body, and for the answer once the body is sent. */
private const val HELD_WAIT_MS = 10_000L

/**
 * A request whose body arrives only when the test lets it go. [install] puts a phase of its own in front of the
 * server's first read of any body (the body cap's reader in andvariModule), so [start] returns once the route has
 * passed the start of the request, its session check included, and waits for the body. The test then changes what it
 * means to change, and [Held.finish] sends the body and returns the answer.
 */
class HeldBodyRig {
    @Volatile private var waiting: CompletableDeferred<Unit>? = null

    /** Call in the test's application block, before andvariModule. */
    fun install(app: Application) {
        val phase = PipelinePhase("heldBodyReached")
        app.receivePipeline.insertPhaseBefore(ApplicationReceivePipeline.Before, phase)
        app.receivePipeline.intercept(phase) { waiting?.complete(Unit) }
    }

    /** A request that waits for its body. */
    class Held(private val channel: ByteChannel, private val bytes: ByteArray, private val answer: Deferred<HttpResponse>) {
        /** Sends the whole body, then waits for the answer. */
        suspend fun finish(): HttpResponse {
            channel.writeFully(bytes)
            channel.flushAndClose()
            return withTimeout(HELD_WAIT_MS) { answer.await() }
        }
    }

    /** Starts [method] [path] on [token], and returns once the route waits for the body, which will be [bytes] of [type]. */
    suspend fun start(scope: CoroutineScope, c: HttpClient, method: HttpMethod, path: String, token: String, type: ContentType, bytes: ByteArray): Held {
        val reached = CompletableDeferred<Unit>()
        waiting = reached
        val channel = ByteChannel()
        val answer = scope.async { c.call(method, path, token = token) { setBody(Body(channel, type, bytes.size.toLong())) } }
        withTimeout(HELD_WAIT_MS) { reached.await() }
        waiting = null
        return Held(channel, bytes, answer)
    }

    /** The body as it goes: its declared type and length, and its bytes only as the test writes them. */
    private class Body(private val channel: ByteChannel, override val contentType: ContentType, override val contentLength: Long) :
        OutgoingContent.ReadChannelContent() {
        override fun readFrom(): ByteReadChannel = channel
    }
}
