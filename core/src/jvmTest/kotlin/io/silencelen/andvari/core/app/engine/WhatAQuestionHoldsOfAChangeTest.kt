package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.TheVeryEntriesRig.crypto
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * What a question holds of each change that it counts: the change's kind and id, and a digest of the ids and sealed bytes
 * under it. Nothing that the person typed is in it.
 */
class WhatAQuestionHoldsOfAChangeTest {
    private fun open(): RestoredStopRig.Env = runBlocking {
        val e = RestoredStopRig.env(crypto)
        e.server.fileMaxBytes = 1_000_000
        e.copyAtRest()
        e.server.down = true
        e
    }

    @Test fun itIsTheKindTheIdAndADigest() = runBlocking<Unit> {
        val e = open()
        val (origin, userId) = e.account()
        val c = assertNotNull(e.app.content, "rig: the vault is open")
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Waits"), null), "rig: a login waits")
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("Photo.bin", ByteArray(16) { it.toByte() }), "rig: the file is added")
        assertIs<ActionResult.Failed>(c.saveLogin(null, login("Kept"), null), "rig: a save is kept to be finished")
        val change = assertNotNull(e.app.vault).queued().pending.single()
        val entries = assertNotNull(e.app.waitingEntries(origin, userId), "it can tell")
        assertEquals(2, entries.size)
        assertEquals(e.app.unsentForForgetting(origin, userId), entries.size, "the number a question says is how many entries it holds")
        assertEquals(setOf("change|${change.mutationId}"), entries.keys.filter { it.startsWith("change|") }.toSet(), "the change that waits, by its id")
        assertEquals(1, entries.keys.count { it.startsWith("save|") }, "and the kept save by its own")
        for ((name, digest) in entries) {
            assertEquals(32, Bytes.fromB64(digest).size, "$name holds a digest")
            for (typed in listOf("Waits", "Kept", "pw-", ".test", "Photo")) assertFalse(typed in name, "$name holds something that was typed")
        }
        assertEquals(entries, e.app.waitingEntries(origin, userId), "read again, it is the same")
    }

    /** A signed change is named by its signed entry: what its record notes of its sends doesn't make it another change. */
    @Test fun aSignedChangeIsItsSignedEntry() {
        val first = """{"vaultId":"v","frame":"AAAA","sends":1}"""
        val sentAgain = """{"vaultId":"v","frame":"AAAA","sends":2}"""
        val another = """{"vaultId":"v","frame":"BBBB","sends":1}"""
        assertEquals(StoredVaultLogs.heldMark(first), StoredVaultLogs.heldMark(sentAgain))
        assertNotEquals(StoredVaultLogs.heldMark(first), StoredVaultLogs.heldMark(another))
        assertNotEquals(StoredVaultLogs.heldMark("a record that doesn't read"), StoredVaultLogs.heldMark("another such record"))
    }
}
