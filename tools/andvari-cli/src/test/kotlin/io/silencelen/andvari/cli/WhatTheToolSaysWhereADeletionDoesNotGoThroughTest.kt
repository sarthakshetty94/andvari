package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `account delete` after the master password was given, and the deletion doesn't go through. Where the server refused it, or
 * the plan can't be read again before it, the tool says that nothing was deleted. It never says so where the request's answer
 * is lost. Where the server found other vaults than the list named, the tool sends nothing more, and says to run the command
 * again, or what stands in the way by then. Over the real server, with a proxy before it that answers in its place.
 */
class WhatTheToolSaysWhereADeletionDoesNotGoThroughTest {
    private val refusedAsStale = 409 to """{"error":"account_delete_log_stale","message":"m"}"""
    private val otherVaults = 409 to """{"error":"account_delete_vaults_changed","message":"m"}"""
    private val fault = 503 to """{"error":"unavailable","message":"m"}"""

    private class Bed(val p: LyingProxy, val w: CliWorld, val me: File) {
        fun sent(route: WireRoute): Int = p.seen.count { it == "${route.method} ${route.path}" }

        /** The deletion is answered with [deletion]. The plan is the real server's for the first [reads] reads, and [then] makes the later ones of it. */
        fun answers(deletion: Pair<Int, String>, reads: Int = Int.MAX_VALUE, then: (Pair<Int, String>) -> Pair<Int, String> = { it }) {
            p.answer = mapOf(
                WireRoute.ACCOUNT_DELETE to { _, _ -> deletion },
                WireRoute.ACCOUNT_DELETE_PREVIEW to { _, forward ->
                    val (status, body) = forward()
                    (status to String(body)).let { if (sent(WireRoute.ACCOUNT_DELETE_PREVIEW) <= reads) it else then(it) }
                },
            )
        }

        fun delete(): CliRun = w.run(me, "account", "delete", "--confirm-email", "me@example.org", dial = p.address)
    }

    /** An account of the tool's, whose requests go through the proxy. */
    private fun bed(body: (Bed) -> Unit) = TestServer().use { s ->
        LyingProxy(s).use { p ->
            val w = CliWorld(s)
            body(Bed(p, w, w.account("me@example.org")))
        }
    }

    @Test fun thePlanCantBeReadAgainAfterARefusal() = bed { b ->
        b.answers(refusedAsStale, reads = 2) { fault }
        val r = b.delete()
        assertEquals(1, b.sent(WireRoute.ACCOUNT_DELETE), "bed: the server refused one request: ${r.out + r.err}")
        assertFalse("before anything was sent" in r.err, "the tool says that nothing had been sent: ${r.err}")
        assertTrue("nothing was deleted this time" in r.err, r.err)
        assertEquals(1, r.code, r.out + r.err)
    }

    @Test fun thePlanCantBeReadAgainBeforeTheRequest() = bed { b ->
        b.answers(fault, reads = 1) { fault }
        val r = b.delete()
        assertEquals(0, b.sent(WireRoute.ACCOUNT_DELETE), "nothing was sent: ${r.out + r.err}")
        assertTrue("nothing was deleted" in r.err, r.err)
        assertEquals(1, r.code, r.out + r.err)
    }

    @Test fun theServerFindsOtherVaultsThanTheListNamed() = bed { b ->
        b.answers(otherVaults)
        val r = b.delete()
        assertTrue("your vaults changed after the list above was made: nothing was deleted. Run the command again" in r.err, "the tool doesn't say why: ${r.err}")
        assertEquals(1, b.sent(WireRoute.ACCOUNT_DELETE), "the tool sends nothing again by itself")
        assertEquals(1, r.code, r.out + r.err)
    }

    @Test fun whatStandsInTheWayByThenIsSaid() = bed { b ->
        val operator = buildJsonObject { put("kind", "operator"); put("others", 0) }
        b.answers(otherVaults, reads = 2) { (status, plan) ->
            status to JsonObject(Json.parseToJsonElement(plan).jsonObject + ("blockers" to buildJsonArray { add(operator) })).toString()
        }
        val r = b.delete()
        assertTrue("the account cannot be deleted yet" in r.err, "the tool doesn't say what stands in the way: ${r.err}")
        assertEquals(1, b.sent(WireRoute.ACCOUNT_DELETE), "the tool sends nothing again by itself")
        assertEquals(1, r.code, r.out + r.err)
    }

    @Test fun aLostAnswerIsNeverSaidToHaveDeletedNothing() = bed { b ->
        b.answers(502 to "")
        val r = b.delete()
        assertEquals(1, b.sent(WireRoute.ACCOUNT_DELETE), "bed: one request went: ${r.out + r.err}")
        assertTrue("cannot tell yet" in r.err, r.err)
        assertFalse("nothing was deleted" in r.out + r.err, r.out + r.err)
        assertEquals(1, r.code, r.out + r.err)
    }
}
