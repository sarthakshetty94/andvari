package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What a question holds of a change stands for all that would be sent of it. What it writes about itself names no change, account or server. */
class AllOfAChangeIsUnderItsIdTest {

    /** A signed change is its signed entry with all that is sent beside it. How its sending went doesn't make it another one. */
    @Test fun aSignedChangeIsAllThatIsSentOfIt() {
        fun mark(field: String, value: String): String = StoredVaultLogs.heldMark("""{"vaultId":"v","frame":"AAAA","$field":$value}""")
        val first = mark("sends", "1")
        for (sent in listOf("grant", "wrappedVk", "metaBlob")) assertNotEquals(first, mark(sent, "\"B\""), "$sent is sent beside the entry")
        assertNotEquals(first, mark("itemsAtMost", "7"), "itemsAtMost is sent beside the entry")
        for ((noted, value) in listOf("sends" to "2", "notStored" to "true", "acked" to "true", "namedSeq" to "3", "heldAt" to "5")) {
            assertEquals(first, mark(noted, value), "$noted says how the sending went")
        }
    }

    @Test fun whatStandsBehindForgetThisServerIsWrittenInNumbers() = runBlocking<Unit> {
        val e = RestoredStopRig.env(createCryptoProvider())
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Waits"), null), "rig: a login waits")
        val (origin, userId) = e.account()
        val written = e.app.stopForForgetting(origin).toString()
        assertTrue("changes=1," in written, "it says how many changes wait: $written")
        val change = assertNotNull(e.app.vault).queued().pending.single().mutationId
        for (id in listOf(change, userId, origin)) assertFalse(id in written, "it names something: $written")
    }
}
