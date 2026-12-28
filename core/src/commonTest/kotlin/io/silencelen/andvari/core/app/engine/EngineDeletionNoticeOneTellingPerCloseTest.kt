package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Two deletions that owe equal notices (the same address at the same server, made again and deleted again, each with a
 * login caught after its yes) are each told: one close takes one of them, the other is still owed for a later start to
 * say, and its own close takes it.
 */
class EngineDeletionNoticeOneTellingPerCloseTest {
    private val crypto = createCryptoProvider()

    /** A notice owed, as the record of deletions begun keeps one: ten fields, the first the mark that it is owed. */
    private fun owed(origin: String): JsonArray = JsonArray(
        listOf("notice:", "gone@example.com", "Home", origin, "PRIVATE_SERVER", "selfNamed:no", "forgotten:no", "late:1", "passkeysLate:0", "left:no")
            .map { JsonPrimitive(it) },
    )

    /** The notices the record owes, in their order. */
    private fun RestoredStopRig.Env.owedNow(): List<AccountDeletedNotice> =
        EngineAccountSettings.owedEntries(state.get(EngineAccountSettings.DELETION_KEY) ?: "")

    @Test fun oneCloseTakesOneOfTwoEqualNotices() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        val origin = e.server.origin
        e.state.set(EngineAccountSettings.DELETION_KEY, JsonArray(listOf(owed(origin), owed(origin))).toString())
        assertEquals(2, e.owedNow().size, "rig: two equal notices are owed")
        val notice = assertNotNull(e.app.accountSettingsPart.noticeOwed(), "rig: a notice is owed")
        e.app.accountSettingsPart.noticeClosed(notice)
        assertEquals(1, e.owedNow().size, "one close is one telling: the equal notice that another deletion owes is still owed")
        assertNotNull(e.app.accountSettingsPart.noticeOwed(), "so a later start says it")
        e.app.accountSettingsPart.noticeClosed(notice)
        assertEquals(0, e.owedNow().size, "and its own close takes it")
        assertNull(e.app.accountSettingsPart.noticeOwed(), "nothing more is owed")
    }
}
