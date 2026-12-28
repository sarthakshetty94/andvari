package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.MadeBackup
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The phone's own save sheet can answer after a lock, once the app has let go of the vault's content. The content's wrapper
 * then still hands on whether the backup was saved. Every other call of it does nothing by then.
 */
class RetiredContentTakesABackupsAnswerTest {
    /** The platform's crypto with a cheap passphrase stretch, so that a case takes no longer than it must. */
    private fun quick(): CryptoProvider {
        val real = createCryptoProvider()
        return object : CryptoProvider by real {
            override fun argon2id(password: ByteArray, salt: ByteArray, outLen: Int, opsLimit: Long, memLimitBytes: Long): ByteArray =
                real.argon2id(password, salt, outLen, 1L, 8L * 1024 * 1024)
        }
    }

    /** A backup is made through the wrapper and handed over. Then a lock closes the vault's content, and the app lets go of it. */
    private suspend fun lockedAfterABackup(inner: FakeVaultContent): Pair<GuardedContent, MadeBackup> {
        val content = GuardedContent(inner) { error("no fault is told") }
        inner.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "")
        assertEquals(ActionResult.Ok, content.openExport(ExportKind.BACKUP), "the backup's page opens")
        val file = assertNotNull(content.backupFile(PHRASE, PHRASE), "the backup is made and handed over")
        inner.close()
        content.retire()
        return content to assertNotNull(file.backup, "it has a name")
    }

    private fun answered(answer: VaultContent.(MadeBackup) -> Unit): List<String> = runBlocking {
        withTimeout(60_000) {
            val inner = FakeVaultContent(quick())
            val (content, backup) = lockedAfterABackup(inner)
            content.answer(backup)
            inner.reopened().state.vaultNotices.map { it.text }
        }
    }

    @Test
    fun theAnswerThatNamesTheBackupStillCounts() {
        assertEquals(emptyList(), answered { backupSaved(it, "andvari-backup.andvari", "") }, "it was saved, so the next opening says nothing")
        assertEquals(listOf(NOT), answered { backupNotSaved(it, written = false) }, "the next opening says that it wasn't saved")
    }

    @Test
    fun theCallsWithoutANameDoNothing() {
        assertEquals(listOf(UNKNOWN), answered { exportSaved("andvari-backup.andvari", "") }, "no answer came, so the next opening can't tell")
        assertEquals(listOf(UNKNOWN), answered { exportNotSaved(false) }, "no answer came, so the next opening can't tell")
    }

    private companion object {
        const val NOT = "Your last backup wasn't saved. Make it again."
        const val UNKNOWN = "andvari can't tell whether your last backup was saved. If there's a file, it may not be complete, so make the backup again."
        const val PHRASE = "correct horse battery staple"
    }
}
