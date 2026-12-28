package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.devicelink.DeviceLinkServer
import io.silencelen.andvari.core.client.devicelink.ExistingStep
import io.silencelen.andvari.core.client.devicelink.WireDeviceLinks
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.EstablishedSession
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SessionSink
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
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
 * A phone keeps an account's copy with a login that waits to be sent, and has lost the account's session (its secure store
 * was reset). The person links it again from another device, but starts over while the phone still reads from the server: the
 * session that the link had opened ends, and nothing of the account goes for that. Forgetting another server right after it
 * takes nothing of the account either.
 */
class ForgettingAServerLeavesTheAccountOfAnotherTest {
    private val crypto = createCryptoProvider()
    private val steps = HeldWipeSteps(crypto)

    private class Sessions : SessionSink {
        val all = ArrayList<EstablishedSession>()
        override suspend fun established(session: EstablishedSession) { all += session }
    }

    /** The account's own server, one more that this phone knows, and the server's side of a device link. */
    private val home = steps.server()
    private val other = steps.server("https://other.example", "ffffffff-ffff-4fff-8fff-ffffffffffff")
    private val links = DeviceLinkServer(home.instance)

    private val state = MemoryDeviceState()
    private val secure = MemoryDeviceState()
    private val files = HeldWipeFiles()
    private lateinit var app: EngineAppApi

    /** Runs once, as the phone asks the server for the account's own records. */
    private var asItReads: (() -> Unit)? = null

    /** The phone's first process, or the next one over the same stores and files. */
    private fun start() {
        val caller = { runCatching { app.keeper.session?.userId }.getOrNull() }
        val vault = home.client(caller)
        val link = links.client(null)
        val wire = object : WireClient by vault {
            override suspend fun <T> call(
                route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
            ): WireResult<T> = sent(route, pathParams, query, bodyJson, null, authenticated, decode)

            override suspend fun <T> callProved(
                route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T,
            ): WireResult<T> = sent(route, pathParams, query, bodyJson, proof, authenticated, decode)

            private suspend fun <T> sent(
                route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T,
            ): WireResult<T> {
                if (route == WireRoute.ACCOUNT_STATE_GET) asItReads?.also { asItReads = null }?.invoke()
                val at = if (route.name.startsWith("DEVICE_LINK")) link else vault
                return at.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }
        EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(home.instance.origin to wire, other.instance.origin to other.client(caller))), state, secure,
                crypto, { home.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }),
        ).also {
            app = it
            it.linkPollMs = Long.MAX_VALUE
            it.linksFlow.answersPollMs = Long.MAX_VALUE
            it.start()
        }
    }

    /** The laptop, on which the account is made and which stays signed in. */
    private suspend fun laptop(): WireDeviceLinks {
        val kept = MemoryDeviceState()
        val trust = home.instance.pinnedTrust(kept)
        val sessions = Sessions()
        val onboarding = WireOnboarding(home.instance.origin, links.client(null), trust, KnownDevices(kept, crypto), sessions, crypto, kept, "desktop", "Laptop",
            { home.instance.now }, work = Dispatchers.Unconfined)
        onboarding.signupStart(steps.alice, true)
        val ticket = assertIs<SignupVerify.Ticket>(onboarding.signupVerify(steps.alice, "482915"))
        val made = assertIs<Registration.Registered>(onboarding.register(RegistrationAuth.Ticket(ticket),
            RegistrationForm(steps.alice, "Alice", steps.strong.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Laptop", "desktop")))
        home.instance.account(steps.alice).recoveryConfirmed = true
        val session = sessions.all.single()
        val account = LinkAccount.of(session, "Alice", StoredAccountState(made.userId, session.account.uvk, links.client(made.userId), crypto, kept))
        return WireDeviceLinks({ links.client(made.userId, it) }, trust, kept, crypto, { home.instance.now }, { account }, KnownDevices(kept, crypto), sessions,
            { _, _ -> }, "Laptop", "desktop")
    }

    /** From the first screen to the sign-in at [origin]: the server is on show. */
    private suspend fun signInAt(origin: String) {
        app.entry.openSignIn(steps.at(app))
        app.entry.openPasswordSignIn(steps.at(app))
        assertEquals(ServerResult.DONE, app.entry.chooseOwnServer(steps.at(app), origin), "rig: $origin answers")
        passGate()
        assertEquals(origin, app.snapshot.instance?.label?.origin, "rig: the server on show")
    }

    private suspend fun passGate() {
        (app.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, app.entry.confirmTrustGate(it), "rig: the server is trusted") }
    }

    /** The phone's own link, up to its password screen: the laptop approves it. */
    private suspend fun linkFrom(laptop: WireDeviceLinks): EntryScreen.LinkDevicePassword {
        app.entry.openSignIn(steps.at(app))
        app.entry.openLinkDevice(steps.at(app))
        val shown = assertIs<ExistingStep.Shown>(laptop.create())
        assertEquals(DeviceLinkScanResult.DONE, app.entry.submitDeviceLink(steps.at(app), shown.url, PayloadSource.SCANNED), "rig: the link is read")
        passGate()
        val fixed = assertIs<ExistingStep.ClaimFixed>(laptop.advance(shown))
        assertTrue(app.entryFlow.pollDeviceLink(), "rig: the phone shows its digits")
        val digits = steps.at<EntryScreen.LinkDeviceCode>(app).code
        val asked = assertIs<ExistingStep.TypeDigits>(laptop.advance(fixed))
        assertIs<ExistingStep.Approved>(laptop.approve(assertIs<ExistingStep.Approvable>(laptop.typeDigits(asked, digits))))
        assertFalse(app.entryFlow.pollDeviceLink(), "rig: the phone asks for the password")
        return steps.at(app)
    }

    @Test fun afterADeviceLinkThatThePersonLeft() = runBlocking<Unit> {
        val laptop = laptop()
        start()
        signInAt(home.instance.origin)
        assertEquals(SignInAnswer.DONE, app.entry.submitSignIn(steps.at(app), steps.alice, steps.strong), "rig: signed in")
        app.lock()
        assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), steps.strong), "rig: unlocked")
        assertTrue(assertNotNull(app.vault).keptAtRest, "rig: the copy is at rest")
        home.down = true
        assertEquals(ActionResult.Ok, assertNotNull(app.content).saveLogin(null, steps.login("Bank"), null), "rig: a login waits")
        val copy = EngineVault.cacheName(app, home.instance.origin, assertNotNull(app.keeper.session).userId)
        app.lock()
        app.close()
        home.down = false
        secure.set(SessionKeeper.KEY, null)
        start()
        assertTrue(files.has(copy), "rig: the copy outlives the session")

        val password = linkFrom(laptop)
        asItReads = {
            assertNotNull(app.keeper.session, "rig: the link's session is kept by now")
            app.entry.startOver()
        }
        assertEquals(LinkPasswordResult.STALE, app.entry.submitLinkPassword(password, steps.strong), "rig: the person started over")
        assertNull(app.keeper.session, "rig: the link's session has ended")
        assertTrue(files.has(copy), "rig: the copy outlives the link")

        signInAt(other.instance.origin)
        assertEquals(PlainResult.DONE, app.instance.forgetServer(assertNotNull(app.snapshot.instance)), "rig: the other server is forgotten")
        assertTrue(files.has(copy), "an account's copy went with another server, and nobody was asked")
        signInAt(home.instance.origin)
        assertEquals(SignInAnswer.DONE, app.entry.submitSignIn(steps.at(app), steps.alice, steps.strong), "rig: signed in again")
        assertNotNull(app.vault, "rig: the vault is open").afterLogAction()
        assertEquals(1, home.items.size, "the login that waited is at its server")
    }
}
