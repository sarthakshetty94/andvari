package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Where changes that haven't synced would go, "Forget this server" says to export a backup first. The file holds the open
 * account's items, and never a signed change to a shared vault, such as a member's removal. So where only such changes would
 * go, the question speaks of no backup.
 */
class TheBackupIsOfferedForWhatItsFileHoldsTest {
    private val steps = HeldWipeSteps(createCryptoProvider())

    /** "Forget this server", asked with a vault open there: the question counts [unsent] changes (null: it can't tell). */
    private fun APhoneThatForgets.asked(unsent: Int?): ForgetServerCheck {
        assertNotNull(app.vault, "rig: the vault is open")
        val check = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance)), "rig: the server can be forgotten")
        assertEquals(unsent, check.unsentChanges, "rig: what the question counts")
        return check
    }

    private fun speaksOfNoBackup(check: ForgetServerCheck) {
        assertFalse(check.backupOffered, "a backup is offered for a change that no backup file holds")
        assertNull(check.restoredLine, "a line speaks of a backup")
        assertTrue(check.needsConfirmation, "the question is still put")
    }

    private fun offersOne(check: ForgetServerCheck) {
        assertTrue(check.backupOffered, "a backup keeps the login that waits")
        assertEquals(CopyKey.FORGET_UNSENT_KEEP_BACKUP, check.restoredLine?.key)
    }

    @Test fun onlyTheOpenAccountsRemovalOfAMemberWaits() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps)
        p.withARemovalThatWaits()
        speaksOfNoBackup(p.asked(unsent = 1))
    }

    /** The account that removed the member signed out here, and another account's vault is open. */
    @Test fun onlyTheRemovalOfAnAccountThatSignedOutWaits() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps)
        p.withARemovalThatWaits()
        p.signsOut()
        steps.signUp(p.app, email = steps.bob)
        speaksOfNoBackup(p.asked(unsent = 1))
    }

    @Test fun aLoginWaits_aloneOrBesideARemoval() = runBlocking<Unit> {
        val alone = APhoneThatForgets(steps)
        alone.withALoginThatWaits()
        offersOne(alone.asked(unsent = 1))
        val both = APhoneThatForgets(steps)
        both.withARemovalThatWaits()
        both.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(both.app.content).saveLogin(null, steps.login("Shop"), null), "rig: the login is saved")
        offersOne(both.asked(unsent = 2))
    }

    /**
     * The phone also holds a copy of another account at that server, and a change waits in it. It doesn't open that copy to
     * count, so the question says that it can't tell, and a backup of the open vault is still offered.
     */
    @Test fun aChangeInAnotherAccountsCopyCantBeCounted() = runBlocking<Unit> {
        val p = APhoneThatForgets(steps)
        p.withARemovalThatWaits()
        val origin = p.server.instance.origin
        val copy = p.files.open(EngineVault.cacheName(p.app, origin, OTHER), OTHER)
        copy.enqueue(Mutation("m-other", "delete", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "other-vault", 3))
        p.app.noteHeld(origin, OTHER)
        val check = p.asked(unsent = null)
        assertTrue(check.backupOffered, "a backup of the open vault is offered")
        assertTrue(check.needsConfirmation, "the question is put")
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, check.countLine?.key, "it says that it can't tell")
    }

    private companion object {
        const val OTHER = "11111111-2222-4333-8444-555555555555"
    }
}
