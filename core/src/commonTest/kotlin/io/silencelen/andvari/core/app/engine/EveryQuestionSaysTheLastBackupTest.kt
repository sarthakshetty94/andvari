package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.EditorLockRig.bounded
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.MOVED
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.THERE
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.bed
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.deletionScreen
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.noteName
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.pinnedThere
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.readyForDeletion
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.BackupPlaces
import io.silencelen.andvari.core.client.BackupScratch
import io.silencelen.andvari.core.client.BackupSource
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The questions beside the sign-out's whose yes deletes an account's note here, over the real app interface: each says how the
 * last backup ended where nobody was told, and that an earlier run of the app ended with changes only its memory held.
 * Where the account's vault is open, a lock cut a real backup short before; where no vault of the account opens, its note
 * lies at rest as an earlier run of the app left it. The backup comes first, the changes last, each by kind, and then the
 * closing line. The admin account's question on a phone needs none after a backup's line alone.
 */
class EveryQuestionSaysTheLastBackupTest {
    private val crypto = ForgettingRoadsNoteRig.crypto

    private fun List<CopyLine>.names(): List<String> = map { it.key.name }

    /** The place of a backup that is never written: the vault locks as it is asked for. */
    private class LocksAtOnce(private val lock: () -> Unit) : BackupPlaces {
        override fun parts(): BackupScratch = NoFile

        override fun container(): BackupScratch {
            lock()
            return NoFile
        }

        private object NoFile : BackupScratch {
            override fun write(bytes: ByteArray) {}
            override fun source(): BackupSource = BackupSource.of(ByteArray(0))
            override fun delete() {}
        }
    }

    /** A lock cuts a backup of the open vault short, and the vault is opened again. */
    private suspend fun Env.aBackupIsCutShort() {
        val c = assertNotNull(app.content, "the bed: the vault is open")
        assertEquals(ActionResult.Ok, c.openExport(ExportKind.BACKUP), "the bed: the backup's page opens")
        app.answerTheAskForSetup(RestoredStopRig.STRONG)
        assertNull(c.backupInto(PHRASE.toCharArray(), PHRASE.toCharArray(), LocksAtOnce { app.lock() }), "the bed: the backup handed nothing over")
        assertEquals(AppPhase.LOCKED, app.snapshot.phase, "the bed: locked")
        unlock()
    }

    /** The note of [userId] at [origin] lies as an earlier run of the app left it: [more] behind a record that holds nothing else. A run that has read it already doesn't see that. */
    private fun Env.noteLies(origin: String, userId: String, more: String = BOTH) {
        val bytes = "{\"saves\":0,\"importKept\":0,\"importLost\":0,\"cuts\":[]$more}".encodeToByteArray()
        assertTrue(records.record(noteName(origin, userId)).write(bytes), "the bed: the note is at rest")
    }

    private fun Env.forgetThisServer(): ForgetServerCheck =
        assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance, "the bed: the server's card is on show")), "the bed: the server can be forgotten")

    // ---- the account's vault is open ----

    @Test
    fun forgetThisServerSaysItAndTakesOnlyTheYesToThat() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val before = e.forgetThisServer()
        e.aBackupIsCutShort()
        val check = e.forgetThisServer()
        assertEquals(OF_A_CUT_BACKUP, check.notedLines.names(), "Forget this server's question says that the last backup wasn't saved, then its closing line")
        assertTrue(check.needsConfirmation, "and asks")
        assertEquals(PlainResult.STALE, e.app.instance.forgetServerConfirmed(before), "a yes from before the backup doesn't count")
        assertNotNull(e.app.keeper.session, "the account is still there")
    }

    @Test
    fun theDeletionsScreenSaysIt() = bounded {
        val e = RestoredStopRig.env(crypto).readyForDeletion()
        e.aBackupIsCutShort()
        val screen = e.deletionScreen()
        assertEquals(OF_A_CUT_BACKUP, screen.notedLines.names(), "the deletion's screen says that the last backup wasn't saved, then its closing line")
        assertTrue(screen.countLinesAndCaught.names().containsAll(OF_A_CUT_BACKUP), "and the lines it draws carry them")
    }

    @Test
    fun theForgettingAfterADeletionWithNoAnswerSaysIt() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.aBackupIsCutShort()
        val (o, u) = e.account()
        e.app.accountSettingsPart.setDeletionOutcomeUnknown(o, u, true)
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck(), "the bed: the offer to forget the account stands")
        assertEquals(OF_A_CUT_BACKUP, check.notedLines.names(), "its question says that the last backup wasn't saved, then its closing line")
        assertTrue(check.unsentLineWith(0)?.key?.name != "DELETION_UNKNOWN_FORGET_ALL_SENT", "and never that every change has synced")
    }

    // ---- no vault of the account is open ----

    /** The app started again, and the person forgets the server from its card without opening the vault. */
    @Test
    fun forgetThisServerSaysBothWhereTheVaultWasNeverOpened() = bounded {
        val before = RestoredStopRig.env(crypto)
        before.copyAtRest()
        val (origin, userId) = before.account()
        before.noteLies(origin, userId)
        val e = RestoredStopRig.env(crypto, from = before)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "the bed: the app has started again, and its vault is locked")
        assertEquals(OF_BOTH, e.forgetThisServer().notedLines.names(), "Forget this server's question says both of the account kept here, then its closing line")
    }

    @Test
    fun forgettingTheServerAtAMovedServersNewAddressSaysBoth() = bounded {
        val b = bed()
        b.e.noteLies(MOVED, THERE)
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.pinnedThere()), "the bed: the question at the new address stands")
        assertEquals(OF_BOTH, check.notedLines.names(), "the question says both of the account held there, then its closing line")
    }

    @Test
    fun forgettingTheEarlierAccountSaysBoth() = bounded {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, earlier) = e.account()
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(assertNotNull(e.app.signOutCheck(), "the bed: a sign-out is offered")), "the bed: signed out")
        e.noteLies(origin, earlier)
        // The account is deleted and made again under the same address on another device: the sign-in here, at the next start of
        // the app, is refused with the offer.
        e.instance.accounts.remove(RestoredStopRig.EMAIL)
        RestoredStopRig.env(crypto, from = e, otherDevice = true).signUp()
        val a = RestoredStopRig.env(crypto, from = e).app
        a.entry.openSignIn(a.at())
        a.entry.openPasswordSignIn(a.at())
        assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), e.instance.origin), "the bed: the server is chosen")
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it), "the bed: it is trusted") }
        assertEquals(SignInAnswer.IDENTITY_FAULT, a.entry.submitSignIn(a.at(), RestoredStopRig.EMAIL, RestoredStopRig.STRONG), "the bed: the sign-in is refused")
        assertTrue(a.entry.askToForgetEarlierAccount(assertNotNull(a.snapshot.earlierAccount, "the bed: the offer stands")), "the bed: the second step is taken")
        val confirm = assertNotNull(a.snapshot.earlierAccount, "the bed: the confirmation is on show")
        assertEquals(OF_BOTH, confirm.confirmLines.names().takeLast(OF_BOTH.size), "the confirmation says both last, then its closing line")
    }

    /** [Env.noteLies] with [more], the app starts and its vault is opened; then a newer card names the account as its server's operator, and this phone checks it. */
    private suspend fun theAdminAccountsQuestion(more: String): HeldOperatorAccount {
        val before = RestoredStopRig.env(crypto)
        before.copyAtRest()
        val (origin, userId) = before.account()
        before.noteLies(origin, userId, more)
        val e = RestoredStopRig.env(crypto, from = before)
        e.unlock()
        val signing = assertNotNull(e.app.keeper.established, "the bed: signed in").account.signing.publicKey
        val s = e.instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind, userId, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        e.app.instancePart.refresh()
        return assertNotNull(assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: on ${e.app.snapshot.entry}").heldAsOperator, "the bed: the account is held")
    }

    @Test
    fun removingTheAdminAccountFromAPhoneSaysBoth() = bounded {
        assertEquals(
            OF_BOTH.dropLast(1) + "UNTOLD_OPERATOR_HELD", theAdminAccountsQuestion(BOTH).notedLines.names(),
            "the question says both, then that only the desktop app can say more",
        )
    }

    @Test
    fun removingTheAdminAccountFromAPhoneSaysABackupsLineWithNothingAfterIt() = bounded {
        assertEquals(listOf("BACKUP_CUT_SHORT_IN_QUESTION"), theAdminAccountsQuestion(",\"backup\":1").notedLines.names(), "the last backup wasn't saved: that line says it all")
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"

        /** An earlier run of the app handed a backup over and heard no answer, and its memory held 2 changes and 1 deletion. */
        const val BOTH = ",\"backup\":2,\"onlyInMemory\":[2,1]"
        val OF_BOTH = listOf("BACKUP_CUT_SHORT_UNKNOWN_IN_QUESTION", "WAITED_IN_MEMORY_IN_QUESTION", "UNTOLD_GOES")
        val OF_A_CUT_BACKUP = listOf("BACKUP_CUT_SHORT_IN_QUESTION", "UNTOLD_GOES")
    }
}
