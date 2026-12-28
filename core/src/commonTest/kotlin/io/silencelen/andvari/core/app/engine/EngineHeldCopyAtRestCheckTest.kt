package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The held counts beside a vault held in memory, over cache files whose check of whether a copy is at rest the test sets
 * ([VaultCacheFiles.copyMayBeAtRest]): a copy there makes them "cannot tell", none there leaves them counted as before,
 * and a check that fails counts as a copy there. Then the SQLite files' own answer, from the platform's existence check.
 */
class EngineHeldCopyAtRestCheckTest {
    private val crypto = createCryptoProvider()

    private fun kept(id: String) =
        HeldVaultRecord(WireVault(id, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, emptyList(), Long.MAX_VALUE)

    /** The rig's files, with a check the test sets: a copy at rest by name ([atRest]), or a check that throws ([fails]). */
    private class Told(private val files: VaultCacheFiles) : VaultCacheFiles by files {
        val atRest = HashSet<String>()
        var fails = false
        val asked = ArrayList<String>()
        override fun copyMayBeAtRest(fileName: String): Boolean? {
            asked += fileName
            if (fails) throw IllegalStateException("the platform's check failed")
            return fileName in atRest
        }
    }

    /** A computer's app as [RestoredStopRig.env] makes one, over [told] in place of the rig's [files]. */
    private fun env(files: RestoredStopRig.Files, told: Told): RestoredStopRig.Env {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.LINUX, "Device", BearerTransport(mapOf(instance.origin to server)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = told, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, records, queue), keyWrap = null, clocks = null)
        val app = EngineDesktopAppApi(engine).also { it.start() }
        return RestoredStopRig.Env(instance, server, files, state, secure, records, queue, consent, app, stop)
    }

    /** The vault goes on in memory: "Keep me signed in" went off, and its copy at rest, not stopped, went. */
    private suspend fun inMemory(): Triple<RestoredStopRig.Env, Told, String> {
        val files = RestoredStopRig.Files()
        val told = Told(files)
        val e = env(files, told)
        e.copyAtRest()
        e.consent.on = false
        assertIs<EngineDesktopAppApi>(e.app).atRestConsentChanged()
        assertFalse(assertNotNull(e.app.vault, "rig: a vault is open").keptAtRest, "rig: the vault goes on in memory")
        return Triple(e, told, e.cacheName())
    }

    @Test fun twin_noCopyAtRestBesideTheVaultInMemoryIsCountedAsBefore() = runBlocking<Unit> {
        val (e, told, name) = inMemory()
        val forget = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(0, forget.heldCopies, "Forget this server: counted, not cannot tell")
        assertNull(forget.heldLine)
        val signOut = assertNotNull(e.app.signOutCheck())
        assertEquals(0, signOut.heldCopies, "the sign-out: counted, not cannot tell")
        assertNull(signOut.heldLine)
        assertTrue(name in told.asked, "the check was asked of the account's own file")
    }

    @Test fun aCopyAtRestToldThereMakesTheHeldCountsUnknown() = runBlocking<Unit> {
        val (e, told, name) = inMemory()
        val (_, user) = e.account()
        e.files.open(name, user).putHeld(kept("kept-at-rest"))
        told.atRest += name
        val forget = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertNull(forget.heldCopies, "Forget this server: cannot tell, never 0")
        assertEquals("FORGET_HELD_UNKNOWN", forget.heldLine?.key?.name)
        val signOut = assertNotNull(e.app.signOutCheck())
        assertNull(signOut.heldCopies, "the sign-out: cannot tell, never 0")
        assertEquals("SIGN_OUT_HELD_UNKNOWN", signOut.heldLine?.key?.name)
    }

    @Test fun aCheckThatFailsCountsAsACopyThere() = runBlocking<Unit> {
        val (e, told, _) = inMemory()
        told.fails = true
        val forget = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertNull(forget.heldCopies, "Forget this server: a failed check is cannot tell")
        assertNull(assertNotNull(e.app.signOutCheck()).heldCopies, "the sign-out: a failed check is cannot tell")
    }

    @Test fun theSqliteFilesAnswerFromTheExistenceCheckAlone() {
        val there = HashSet<String>()
        val files = SqliteVaultCacheFiles("/d", { _, _ -> false }, { true }, { p -> p in there })
        assertEquals(false, files.copyMayBeAtRest("c.db"), "none of the three is there")
        there += "/d/c.db-shm"
        assertEquals(false, files.copyMayBeAtRest("c.db"), "the shared-memory index alone is no copy")
        for (beside in listOf("", "-wal", "-journal")) {
            there.clear()
            there += "/d/c.db$beside"
            assertEquals(true, files.copyMayBeAtRest("c.db"), "the file c.db$beside")
        }
        val refused = SqliteVaultCacheFiles("/d", { _, _ -> false }, { true }, { _: String -> throw IllegalStateException("refused") })
        assertNull(refused.copyMayBeAtRest("c.db"), "a check that fails: cannot tell")
        assertNull(SqliteVaultCacheFiles("/d") { true }.copyMayBeAtRest("c.db"), "no check given: cannot tell")
    }
}
