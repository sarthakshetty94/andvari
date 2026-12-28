package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The held counts beside a vault held in memory, on a platform that gives no check of whether a copy is at rest: the
 * interface's own answer of [VaultCacheFiles.copyMayBeAtRest]. That is "cannot tell", never 0, as where the check fails.
 */
class EngineHeldCountsWithNoCopyCheckTest {
    private val crypto = createCryptoProvider()

    /** The rig's files, as a platform that gives no check: whether a copy is at rest is the interface's own answer. */
    private class NoCheck(private val files: VaultCacheFiles) : VaultCacheFiles by files {
        override fun copyMayBeAtRest(fileName: String): Boolean? = super<VaultCacheFiles>.copyMayBeAtRest(fileName)
    }

    /** A computer's app as [RestoredStopRig.env] makes one, over [noCheck] in place of the rig's [files]. */
    private fun env(files: RestoredStopRig.Files, noCheck: NoCheck): RestoredStopRig.Env {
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
            cacheFiles = noCheck, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, records, queue), keyWrap = null, clocks = null)
        val app = EngineDesktopAppApi(engine).also { it.start() }
        return RestoredStopRig.Env(instance, server, files, state, secure, records, queue, consent, app, stop)
    }

    /** The vault goes on in memory ("Keep me signed in" went off), and the platform can't say whether a copy is at rest. */
    @Test fun aPlatformThatGivesNoCheckCountsAsACopyThere() = runBlocking<Unit> {
        val files = RestoredStopRig.Files()
        val noCheck = NoCheck(files)
        val e = env(files, noCheck)
        e.copyAtRest()
        e.consent.on = false
        assertIs<EngineDesktopAppApi>(e.app).atRestConsentChanged()
        assertFalse(assertNotNull(e.app.vault, "rig: a vault is open").keptAtRest, "rig: the vault goes on in memory")
        assertNull(noCheck.copyMayBeAtRest(e.cacheName()), "a platform that gives no check answers cannot tell, never that no copy is there")
        val forget = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertNull(forget.heldCopies, "Forget this server: with no check, cannot tell, never 0")
        assertNull(assertNotNull(e.app.signOutCheck()).heldCopies, "the sign-out: with no check, cannot tell, never 0")
    }
}
