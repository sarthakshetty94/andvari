package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.fake.FakeScript
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * How the last backup ended where nobody was told, and that an earlier run of andvari ended with changes only its memory held:
 * every question of the iPhone whose yes deletes that from this phone says both, the backup first, and then what a person can
 * do. A backup that is still being made is said in the questions of the account whose vault is open, with nothing after it.
 */
class IphoneEndQuestionsSayTheLastBackupTest {
    private fun words(key: CopyKey): String = IphoneText.of(key).shown()

    /** From now on andvari still has [kinds] to tell about what the yes of [end] deletes. Nothing is drawn again. */
    private fun EndBed.notes(end: PhoneEnd, kinds: Set<CopyKey>) {
        val script = engine.script
        when (end) {
            PhoneEnd.FORGET_THIS_SERVER, PhoneEnd.FORGET_THE_SERVER_THERE -> script.untoldAtForgetServer = kinds
            PhoneEnd.FORGET_AFTER_NO_ANSWER -> script.untoldAtForgetAfterDeletion = kinds
            PhoneEnd.FORGET_EARLIER_ACCOUNT -> script.untoldOfEarlierAccount = kinds
            PhoneEnd.DELETE_ACCOUNT -> script.untoldAtDeletion = kinds
            PhoneEnd.REMOVE_OPERATORS_ACCOUNT -> {
                val h = assertNotNull(script.heldAsOperator, "the bed: an operator's account is held")
                script.heldAsOperator = FakeScript.HeldOperator(h.email, h.serverName, h.origin, h.unsentChanges, h.keptNoCopy, h.userId, h.notStored, kinds)
            }
            PhoneEnd.SIGN_OUT -> script.untoldAtSignOut = kinds
        }
    }

    @Test
    fun everyQuestionSaysBothLastTheBackupFirst() {
        for (q in EndQuestions.all) for (backup in listOf(CopyKey.BACKUP_CUT_SHORT_IN_QUESTION, CopyKey.BACKUP_CUT_SHORT_UNKNOWN_IN_QUESTION)) {
            val b = q.bed()
            b.notes(q.end, setOf(CopyKey.WAITED_IN_MEMORY_IN_QUESTION, backup))
            q.ask(b)
            val closing = if (q.end == PhoneEnd.REMOVE_OPERATORS_ACCOUNT) CopyKey.UNTOLD_OPERATOR_HELD else CopyKey.UNTOLD_GOES
            val expected = listOf(backup, CopyKey.WAITED_IN_MEMORY_IN_QUESTION, closing).map { words(it) }
            assertEquals(expected, q.said(b).takeLast(3), "${q.end}: $backup")
            b.crashes.none()
        }
    }

    /** No vault of the admin account opens on a phone, so nothing is left to do there: the line about the backup says it all. */
    @Test
    fun theOperatorsQuestionSaysNothingAfterABackupsLineAlone() {
        val q = EndQuestions.removeTheOperatorsAccount
        val b = q.bed()
        b.notes(q.end, setOf(CopyKey.BACKUP_CUT_SHORT_IN_QUESTION))
        q.ask(b)
        assertEquals(words(CopyKey.BACKUP_CUT_SHORT_IN_QUESTION), q.said(b).last(), "the last backup wasn't saved, and nothing after it")
        b.crashes.none()
    }

    @Test
    fun aBackupThatIsBeingMadeIsSaidWithNothingAfterIt() {
        for (q in listOf(EndQuestions.signOut, EndQuestions.deleteTheAccount)) {
            val b = q.bed()
            b.notes(q.end, setOf(CopyKey.BACKUP_STILL_BEING_MADE))
            q.ask(b)
            assertEquals(words(CopyKey.BACKUP_STILL_BEING_MADE), q.said(b).last(), "${q.end}: that line says by itself what to do")
            b.crashes.none()
        }
    }
}
