package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Where this device can't open the account's copy, the sign-out's question shows that copy's own line and no line that
 * counts the vaults kept under Recently removed, so that one line names them: they go with the copy.
 */
class SignOutUnopenableNamesKeptVaultsTest {
    @Test fun whereTheCopyCannotBeOpened_theSignOutNamesTheVaultsKeptUnderRecentlyRemoved() {
        val check = SignOutCheck(0, false, "https://h.example", "u1", false, true, false, 2)
        assertNull(check.heldLine, "rig: no line counts the kept vaults over a copy that can't be opened")
        val line = assertNotNull(check.unopenableLine, "rig: the copy that can't be opened has its own line")
        assertTrue("Recently removed" in line.key.english, "that line names the vaults kept under Recently removed")
    }
}
