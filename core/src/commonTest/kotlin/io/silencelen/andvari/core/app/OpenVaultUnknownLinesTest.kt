package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * Where what goes cannot be counted, the line follows the vault's state: locked, it says that this device cannot tell
 * while locked and leads to the unlock; open, it says only that it cannot tell, with no word of a lock. A check made
 * without the vault's state keeps the words said while locked.
 */
class OpenVaultUnknownLinesTest {
    private val origin = "https://vault.example.test"
    private val user = "0a0a0a0a-0000-4000-8000-000000000001"

    @Test fun theSignOutsLineFollowsTheVaultsState() {
        assertEquals(CopyKey.SIGN_OUT_UNSENT_UNKNOWN, SignOutCheck(null, false, origin, user).line?.key, "made without it: the locked words")
        assertEquals(CopyKey.SIGN_OUT_UNSENT_UNKNOWN, SignOutCheck(null, false, origin, user, vaultOpen = false).line?.key)
        assertEquals(CopyKey.SIGN_OUT_UNSENT_UNKNOWN_OPEN, SignOutCheck(null, false, origin, user, vaultOpen = true).line?.key)
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, SignOutCheck(null, false, origin, user, true).line?.key, "made without it: the locked words")
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, SignOutCheck(null, false, origin, user, true, vaultOpen = false).line?.key)
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN_OPEN, SignOutCheck(null, false, origin, user, true, vaultOpen = true).line?.key)
    }

    @Test fun aCountThatIsToldIsSaidAsBeforeOpenOrLocked() {
        for (open in listOf(false, true)) {
            assertNull(SignOutCheck(0, false, origin, user, vaultOpen = open).line, "nothing goes")
            assertEquals(CopyKey.SIGN_OUT_UNSENT_LOST_ONE, SignOutCheck(1, false, origin, user, vaultOpen = open).line?.key)
            assertEquals(CopyKey.SIGN_OUT_UNSENT_LOST, SignOutCheck(2, false, origin, user, vaultOpen = open).line?.key)
            assertEquals(CopyKey.RESTORED_UNSENT_ONE, SignOutCheck(1, false, origin, user, true, vaultOpen = open).line?.key)
            assertEquals(CopyKey.RESTORED_UNSENT_MANY, SignOutCheck(2, false, origin, user, true, vaultOpen = open).line?.key)
            assertNull(SignOutCheck(null, false, origin, user, unopenableCopy = true, vaultOpen = open).line, "the unopenable copy has its own line")
        }
    }

    @Test fun theSwitchsCountLineFollowsTheLock() {
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, KeepOffCheck(origin, user, locked = true, unsentChanges = null).countLine?.key)
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN_OPEN, KeepOffCheck(origin, user, locked = false, unsentChanges = null).countLine?.key)
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, KeepOffCheck(origin, user, locked = false, unsentChanges = 1).countLine?.key)
        assertNull(KeepOffCheck(origin, user, locked = false, unsentChanges = null, stoppedAtJump = false).countLine, "no stop: no count line")
    }

    @Test fun forgetThisServersCountLineFollowsTheKeptVaultsState() {
        val locked = ForgetServerCheck(origin, true, null, false, onlyLockHidesCount = true, keptOpen = false)
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, locked.countLine?.key)
        val open = ForgetServerCheck(origin, true, null, true, onlyLockHidesCount = true, keptOpen = true)
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN_OPEN, open.countLine?.key)
        // Where unlocking would not tell it: the line that never named the lock, as before.
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, ForgetServerCheck(origin, true, null, true, keptOpen = true).countLine?.key)
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, ForgetServerCheck(origin, true, null, false).countLine?.key)
        assertEquals(CopyKey.RESTORED_UNSENT_MANY, ForgetServerCheck(origin, true, 3, true, keptOpen = true).countLine?.key)
    }

    @Test fun theWordsOfEachForm() {
        assertEquals(
            "andvari can't tell while it's locked whether changes on this device haven't synced yet. Unlock first to see. If you continue, any that haven't are lost.",
            CopyKey.SIGN_OUT_UNSENT_UNKNOWN.english,
        )
        assertEquals(
            "andvari can't tell whether changes on this device have synced. If you continue, any that haven't are lost.",
            CopyKey.SIGN_OUT_UNSENT_UNKNOWN_OPEN.english,
        )
        assertEquals(
            "While the vault is locked, andvari can't tell how many changes here the server doesn't have. Unlock first to see how many, and to make a backup file.",
            CopyKey.RESTORED_UNSENT_UNKNOWN.english,
        )
        assertEquals(
            "andvari can't tell whether changes made on this device are on the server. Any that aren't go with this device's copy, and a backup file may not have them.",
            CopyKey.RESTORED_UNSENT_UNKNOWN_OPEN.english,
        )
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_UNSENT_CANNOT_TELL.english, CopyKey.SIGN_OUT_UNSENT_UNKNOWN_OPEN.english, "the approved words")
        for (k in listOf(CopyKey.SIGN_OUT_UNSENT_UNKNOWN_OPEN, CopyKey.RESTORED_UNSENT_UNKNOWN_OPEN)) {
            assertFalse("lock" in k.english.lowercase(), "${k.name}: no word of a lock or of unlocking")
        }
    }
}
