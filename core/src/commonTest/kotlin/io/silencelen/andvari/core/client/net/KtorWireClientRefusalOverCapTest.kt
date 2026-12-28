package io.silencelen.andvari.core.client.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A refusal of a file's download whose body is bigger than a refusal is ever read to ([ResponseCaps.ofRefusal]), as a page
 * from something in front of the server can be: no answer (a 429 still a wait), never a body over the size asked for,
 * which the download reads as the file's own size. So a file whole on the server is never taken for a damaged one.
 */
class KtorWireClientRefusalOverCapTest {
    private val o = "https://h.example"
    private val fileId = "0f0e0d0c-0b0a-4908-8706-050403020100"
    private val page = "<!DOCTYPE html><html><body>" + "x".repeat(70 * 1024) + "</body></html>"

    private fun client(status: HttpStatusCode, vararg headers: Pair<String, String>) =
        KtorWireClient(o, HttpClient(MockEngine { respond(page, status, headersOf(*headers.map { it.first to listOf(it.second) }.toTypedArray())) }), "ios")

    private suspend fun KtorWireClient.download(): WireResult<ByteArray> =
        fetchBytes(WireRoute.ATTACHMENT_GET, mapOf("attachmentId" to fileId), null, true, 4096L)

    @Test fun a403PageOverTheRefusalCap_isNoAnswer() = runBlocking<Unit> {
        val r = client(HttpStatusCode.Forbidden).download()
        val none = assertIs<WireResult.NoAnswer>(r, "a 403 page of 70 KiB is no answer, never the size of a body: $r")
        assertEquals(NoAnswerKind.UNDECODABLE, none.kind)
    }

    @Test fun a503PageOverTheRefusalCap_isNoAnswerFromTheServer() = runBlocking<Unit> {
        val r = client(HttpStatusCode.ServiceUnavailable).download()
        val none = assertIs<WireResult.NoAnswer>(r, "a 503 page of 70 KiB is no answer, never the size of a body: $r")
        assertEquals(NoAnswerKind.SERVER_ERROR, none.kind)
    }

    @Test fun a429PageOverTheRefusalCap_isStillAWait() = runBlocking<Unit> {
        val r = assertIs<WireResult.Refused>(client(HttpStatusCode.TooManyRequests, "Retry-After" to "30").download())
        assertEquals(WireErrors.RATE_LIMITED, r.code, "a 429 page of 70 KiB is still the server's wait: $r")
        assertEquals(30, r.retryAfterSeconds)
    }
}
