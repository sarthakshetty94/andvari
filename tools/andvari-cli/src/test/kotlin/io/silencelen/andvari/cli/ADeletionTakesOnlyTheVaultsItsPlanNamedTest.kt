package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `account delete` shows which vaults go with the account, and then asks for the master password. A vault that the person
 * makes on another device in between isn't on that list, so their yes doesn't stand for it. Over the real server.
 */
class ADeletionTakesOnlyTheVaultsItsPlanNamedTest {
    @Test fun aVaultMadeAfterThePlanIsNotDeletedWithTheAccount() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val second = File(w.tmp, "second")
            w.run(second, "sign-in", "--email", "me@example.org", "--trust-card", w.card0, "--device-name", "second").ok()
            val shown = ByteArrayOutputStream()
            var made: String? = null
            val whileThePasswordIsTyped = { name: String ->
                if (name != "ANDVARI_PASSWORD") {
                    null
                } else {
                    if (made == null && "This can't be undone." in shown.toString()) {
                        made = CliWorld.vaultId(w.run(second, "vault", "create", "Made meanwhile").ok())
                    }
                    Steps.PASSWORD
                }
            }
            val first = w.run(me, "account", "delete", "--confirm-email", "me@example.org", env = whileThePasswordIsTyped, out = shown)
            val vault = assertNotNull(made, "bed: the vault was made after the plan was shown, before the password was given")
            assertFalse(vault in first.out, "bed: the plan doesn't name it: ${first.out}")
            assertFalse("deleted: me@example.org" in first.out, "a vault that the plan hadn't named was deleted with the account")
            assertEquals(1, first.code, first.out + first.err)
            assertTrue("nothing was deleted" in first.err, first.err)
            assertTrue(vault in w.run(second, "vault", "list").ok(), "the vault is there still")
            val again = w.run(me, "account", "delete", "--confirm-email", "me@example.org")
            assertTrue(vault in again.out, "run again, the plan names it: ${again.out}")
            assertEquals(0, again.code, again.out + again.err)
        }
    }
}
