package io.silencelen.andvari.core.client.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A file's download answered 200 with a body that names another type than raw bytes, as a page from something in front
 * of the server can (a proxy's, or a managed device's "blocked" page), or that names a blank type: no answer, whatever
 * its size, never a body the download reads as the file. A body sent as raw bytes, with parameters or in capitals too,
 * or with no type named, is read as the file.
 */
class KtorWireClientDownloadPageTest {
    private val o = "https://h.example"
    private val fileId = "0f0e0d0c-0b0a-4908-8706-050403020100"
    private val size = 64

    private fun client(body: ByteArray, contentType: String?) =
        KtorWireClient(o, HttpClient(MockEngine { respond(body, HttpStatusCode.OK, if (contentType == null) headersOf() else headersOf("Content-Type", contentType)) }), "ios")

    private suspend fun KtorWireClient.download(): WireResult<ByteArray> =
        fetchBytes(WireRoute.ATTACHMENT_GET, mapOf("attachmentId" to fileId), null, true, size.toLong())

    @Test fun anHtmlPageShorterThanTheFile_isNoAnswer() = runBlocking<Unit> {
        val r = client("<html><body>blocked</body></html>".encodeToByteArray(), "text/html; charset=utf-8").download()
        val none = assertIs<WireResult.NoAnswer>(r, "a 200 HTML page is no answer, never the file: $r")
        assertEquals(NoAnswerKind.UNDECODABLE, none.kind)
    }

    @Test fun aJsonPageOfTheFilesOwnSize_isNoAnswer() = runBlocking<Unit> {
        val json = ("{\"a\":\"" + "x".repeat(size - 8) + "\"}").encodeToByteArray()
        assertEquals(size, json.size, "bed: the page is the file's own size")
        val r = client(json, "application/json").download()
        val none = assertIs<WireResult.NoAnswer>(r, "a 200 JSON page of the file's own size is no answer, never the file: $r")
        assertEquals(NoAnswerKind.UNDECODABLE, none.kind)
    }

    @Test fun aTextPageLongerThanTheFile_isNoAnswer_neverTooLarge() = runBlocking<Unit> {
        val r = client("blocked ".repeat(size).encodeToByteArray(), "text/plain").download()
        val none = assertIs<WireResult.NoAnswer>(r, "a 200 text page longer than the file is no answer, never a body over its size: $r")
        assertEquals(NoAnswerKind.UNDECODABLE, none.kind)
    }

    @Test fun aBodyWhoseTypeIsBlank_isNoAnswer() = runBlocking<Unit> {
        val r = client(ByteArray(size) { it.toByte() }, "").download()
        val none = assertIs<WireResult.NoAnswer>(r, "a 200 body whose type is blank is no answer, never the file: $r")
        assertEquals(NoAnswerKind.UNDECODABLE, none.kind)
    }

    @Test fun rawBytesOfTheFilesSize_areTheFile_withTheTypeNamedOrNone() = runBlocking<Unit> {
        val file = ByteArray(size) { it.toByte() }
        val named = assertIs<WireResult.Ok<ByteArray>>(client(file.copyOf(), "application/octet-stream").download(), "raw bytes are the file")
        assertTrue(named.value.contentEquals(file), "the file's own bytes")
        val none = assertIs<WireResult.Ok<ByteArray>>(client(file.copyOf(), null).download(), "a body with no type named is the file")
        assertTrue(none.value.contentEquals(file), "the file's own bytes, with no type named")
    }

    @Test fun rawBytesNamedWithAParameterOrInCapitals_areTheFile() = runBlocking<Unit> {
        val file = ByteArray(size) { it.toByte() }
        for (type in listOf("application/octet-stream; charset=binary", "Application/Octet-Stream")) {
            val r = assertIs<WireResult.Ok<ByteArray>>(client(file.copyOf(), type).download(), "raw bytes named $type are the file")
            assertTrue(r.value.contentEquals(file), "the file's own bytes, named $type")
        }
    }
}
