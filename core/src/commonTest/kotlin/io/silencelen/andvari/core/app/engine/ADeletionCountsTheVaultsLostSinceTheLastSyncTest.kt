package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame

/**
 * The account lost a shared vault since the last sync: the server's plan for the deletion names that vault nowhere any more,
 * and no sync has put it under Recently removed here yet. This device's copy of it goes with the account, so the page counts
 * it with the vaults kept there. Where that count changes, the page asks again. Opening the page starts the sync that puts the
 * vault there, and once it has come, the page stands as it is.
 */
class ADeletionCountsTheVaultsLostSinceTheLastSyncTest {
    private val k = HeldWipeSteps(createCryptoProvider())

    /** A vault open with its copy at rest, and the shared vault [family] in it. [own]: the account's personal vault. */
    private inner class Bed(val d: HeldWipeDevice, val own: String, val family: String) {
        fun serverSays(goes: List<String>, left: List<String> = emptyList(), blockers: String = "") {
            fun ids(of: List<String>) = of.joinToString(",") { "\"$it\"" }
            d.home.instance.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
                """{"blockers":[$blockers],"deletedVaults":[${ids(goes)}],"leftVaults":[${ids(left)}],"memberships":[],"totpRequired":false}""", 200)
        }

        suspend fun open(): DeletionScreen {
            assertEquals(PlainResult.DONE, d.app.settings.openDeletion(), "rig: the page opens")
            return page()
        }

        fun page(): DeletionScreen = assertNotNull(d.app.snapshot.account?.deletion, "rig: the page stands")
        suspend fun yes(to: DeletionScreen): DeletionResult = d.app.settings.deleteAccount(to, k.alice, k.strong, null)
        fun requests(): Int = d.home.instance.calls.count { it == WireRoute.ACCOUNT_DELETE }

        /** The name of the account's copy at rest. */
        fun copyName(): String = k.account(d).let { (origin, userId) -> k.copyName(d, origin, userId) }
    }

    private suspend fun bed(): Bed {
        val d = k.device(k.server())
        k.signedUpAtRest(d)
        assertEquals(VaultActionResult.DONE, d.app.vaults.createVault("Family"), "rig: the vault is made")
        val family = d.home.logs.keys.last()
        assertEquals(ActionResult.Ok, assertNotNull(d.app.content).saveLogin(null, k.login("inside"), family), "rig: with a login in it")
        d.home.instance.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        return Bed(d, assertNotNull(d.app.keeper.established?.account?.personalVaultId, "rig: an account with a vault of its own"), family)
    }

    @Test fun aVaultThatThePlanNamesNowhereIsCounted() = runBlocking<Unit> {
        val b = bed()
        b.serverSays(goes = listOf(b.own))
        val page = b.open()
        assertEquals(1, page.heldCopies, "the deletion takes this device's copy of the vault, and the page says so")
        assertEquals(CopyKey.DELETION_HELD_ONE, page.countLines.firstOrNull()?.key, "in the line of the vaults kept here")
        val copy = b.copyName()
        assertEquals(DeletionResult.DONE, b.yes(page), "a yes to that page deletes")
        assertFalse(b.d.files.has(copy), "this device's copy is gone, with that vault in it")
    }

    /** The plan names the same vaults as before. Only the number of those that go with this device's copy changed. */
    @Test fun oneVaultMoreThanThePageCountedIsAskedAbout() = runBlocking<Unit> {
        val b = bed()
        b.serverSays(goes = listOf(b.own))
        val asked = b.open()
        assertEquals(VaultActionResult.DONE, b.d.app.vaults.createVault("Garden"), "rig: one vault more on this device")
        assertEquals(DeletionResult.STALE, b.yes(asked), "the deletion takes one vault more than the page counted")
        assertEquals(0, b.requests(), "nothing was sent")
        assertEquals(2, b.page().heldCopies, "the page counts both now")
        assertEquals(DeletionResult.DONE, b.yes(b.page()), "a yes to that page deletes")
    }

    @Test fun aVaultThatLeavesThePlanBeforeTheYesIsAskedAbout() = runBlocking<Unit> {
        val b = bed()
        b.serverSays(goes = listOf(b.own), left = listOf(b.family))
        val asked = b.open()
        assertEquals(0, asked.heldCopies, "rig: the page names the vault as one the account leaves")
        b.serverSays(goes = listOf(b.own))
        assertEquals(DeletionResult.STALE, b.yes(asked), "the account lost the vault meanwhile")
        assertEquals(0, b.requests(), "nothing was sent")
        assertEquals(1, b.page().heldCopies, "the page counts this device's copy of it now")
        assertEquals(DeletionResult.DONE, b.yes(b.page()), "a yes to that page deletes")
    }

    @Test fun theSyncThatKeepsTheVaultApartLeavesThePageAsItIs() = runBlocking<Unit> {
        val b = bed()
        b.serverSays(goes = listOf(b.own))
        val asked = b.open()
        assertEquals(1, asked.heldCopies, "the page counts the vault")
        b.d.home.gone[b.family] = "removed"
        assertEquals(ActionResult.Ok, assertNotNull(b.d.app.content).syncQuietly())
        val copy = assertNotNull(b.d.files.caches[b.copyName()], "rig: the copy at rest")
        assertEquals(listOf(b.family), EngineHeldStore.takenAway(copy), "rig: the sync took the vault away")
        assertSame(asked, b.page(), "it is the vault that the page counted")
        assertEquals(DeletionResult.DONE, b.yes(asked), "the yes to it holds")
    }

    @Test fun thePageItselfBringsTheSyncThatKeepsTheVaultApart() = runBlocking<Unit> {
        val b = bed()
        val copy = assertNotNull(b.d.files.caches[b.copyName()], "rig: the copy at rest")
        b.d.home.gone[b.family] = "removed"
        b.serverSays(goes = listOf(b.own))
        assertEquals(emptyList(), EngineHeldStore.takenAway(copy), "rig: no sync has come since the account lost the vault")
        val page = b.open()
        assertEquals(listOf(b.family), EngineHeldStore.takenAway(copy), "the vault is under Recently removed, where the page says it is")
        assertEquals(1, page.heldCopies, "it is counted")
        assertSame(page, b.page(), "once")
    }

    @Test fun aVaultThatThePageNamesIsNotCountedTwice() = runBlocking<Unit> {
        val b = bed()
        b.serverSays(goes = listOf(b.own, b.family))
        assertEquals(0, b.open().heldCopies, "it goes with the account")
        b.serverSays(goes = listOf(b.own), left = listOf(b.family))
        assertEquals(0, b.open().heldCopies, "the account leaves it")
        b.serverSays(goes = listOf(b.own), blockers = """{"kind":"shared_vault","vaultId":"${b.family}","others":2}""")
        assertEquals(0, b.open().heldCopies, "it stands in the way")
    }
}
