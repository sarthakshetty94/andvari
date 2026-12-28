package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskOperatorResult
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.OperatorHelpStage
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.copyOut
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.RecoveryKeys
import io.silencelen.andvari.core.model.wire.RecoveryPollRequest
import io.silencelen.andvari.core.model.wire.RecoveryPollResponse
import io.silencelen.andvari.core.model.wire.RecoveryRequestCommit
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreate
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreated
import io.silencelen.andvari.core.model.wire.RecoveryRequestVerified
import io.silencelen.andvari.core.model.wire.RecoveryRequestVerify
import io.silencelen.andvari.core.model.wire.SessionResponse
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.AssistedRecoveryFields
import io.silencelen.andvari.core.trust.InstanceKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import io.silencelen.andvari.core.trust.AssistedRecovery as AssistedRecoveryTrust

/** `GET /recovery-pubkey`'s text for the recovery sheet [seed]: `<x25519>.<mlkem>`, both keys from the one seed. */
private fun servedRecoveryKey(crypto: CryptoProvider, seed: ByteArray): WireResult<String> =
    WireResult.Ok("${Bytes.toB64(crypto.boxKeypairFromSeed(seed).publicKey)}.${Bytes.toB64(RecoveryKeys.kemFromSeed(crypto, seed).publicKey)}", 200)

/**
 * As a server takes a recovery's commit, it ends every earlier sign-in of that account. So after a recovery made on this
 * device, with the kit or with the operator's help, the owed entry of an earlier sign-out of the account goes at rest:
 * when the commit's answer is opened here, and also when it comes after the person left the recovery.
 * The kit's bed signs up on this device, and signs out with no answer to the logout. The assisted beds write the entry at
 * rest on a device that never held the account, as a sign-out of it on an older device entry leaves it.
 * The assisted road and its server are EngineAssistedRecoveryTest's, with its request kept across a restart. The other
 * beds are [SignOutMarkRoadsRig]'s.
 */
class ARecoveryHereTakesTheOwedSignOutTest {
    private val rig = SignOutMarkRoadsRig()
    private val crypto = rig.crypto
    private val strong = "correct horse Battery 9 staple"
    private val newPw = "a whole new Passphrase 42 here"
    private val recoverySigner: KeyPairBytes = crypto.signKeypairFromSeed(ByteArray(32) { 2 })
    private val recoveryKem = RecoveryKeys.kemFromSeed(crypto, ByteArray(32) { 2 })
    private val recoveryFp = Escrow.recoveryFingerprint(crypto, crypto.boxKeypairFromSeed(ByteArray(32) { 2 }).publicKey, recoveryKem.publicKey)

    @Test fun aKitRecoveryTheServerTookAfterThePersonLeftItTakesTheOwedSignOut() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val held = SignOutMarkRoadsRig.HeldRoute(server, WireRoute.RECOVERY_SELF_COMMIT)
        val d = rig.Device(server.origin, held) { server.now }
        d.start()
        val doc = rig.signedUpWithTheKit(d)
        d.signedOutUnconfirmed()
        val choose = rig.kitRecoveryToTheNewPassword(d.app, doc)
        val job = launch { d.app.entry.chooseReplacementPassword(choose, SignOutMarkRoadsRig.REPLACEMENT) }
        held.reached.await()
        d.app.entry.startOver()
        held.gate.complete(Unit)
        job.join()
        assertNull(d.app.keeper.session, "the bed: nothing of the commit's session is kept")
        assertNull(d.state.get(SignOutMarkRoadsRig.MARK), "after a kit recovery that its server took after the person left it, nothing of the unconfirmed sign-out is kept at rest")
    }

    @Test fun anAssistedRecoveryTheServerAnsweredTakesTheOwedSignOut() = runBlocking<Unit> {
        val (_, state, c) = toTheNewPassword()
        assertEquals(ReplacePasswordResult.DONE, c.entry.chooseReplacementPassword(c.at(), newPw), "the bed: the server took the new master password")
        assertNull(state.get(SignOutMarkRoadsRig.MARK), "after an assisted recovery on this device that its server answered, nothing of the unconfirmed sign-out is kept at rest")
    }

    @Test fun anAssistedRecoveryTheServerTookAfterThePersonLeftItTakesTheOwedSignOut() = runBlocking<Unit> {
        val (server, state, c) = toTheNewPassword()
        val choose = c.at<EntryScreen.ReplacePassword>()
        server.holdCommit = CompletableDeferred()
        val job = launch { c.entry.chooseReplacementPassword(choose, newPw) }
        server.commitReached.await()
        c.entry.startOver()
        assertNotNull(server.holdCommit, "rig: the commit is held").complete(Unit)
        job.join()
        assertNull(c.keeper.session, "the bed: nothing of the commit's session is kept")
        assertNull(state.get(SignOutMarkRoadsRig.MARK), "after an assisted recovery that its server took after the person left it, nothing of the unconfirmed sign-out is kept at rest")
    }

    /**
     * Alice's account on another device ([alice]); on this one, the entry at rest of her sign-out there that its server did
     * not confirm, on an older device entry; then her request for the operator's help, its code and its hold, a restart
     * after the hold, the operator's answer and "it is the same". Answers the server, this device's state at rest, and the
     * process on show, at the new password's screen.
     */
    private suspend fun toTheNewPassword(): Triple<Assist, MemoryDeviceState, EngineAppApi> {
        val server = Assist(FakeInstance(crypto, kind = InstanceKind.PRIVATE, recoveryFp = recoveryFp), crypto)
        val uvk = alice(server)
        val userId = server.inner.accounts.values.single().userId
        val state = MemoryDeviceState()
        state.set(SignOutMarkRoadsRig.MARK, "unconfirmed|${server.origin}|$userId|${SignOutMarkRoadsRig.EARLIER}")
        val requests = MemoryDeviceState()
        askedAndVerified(app(server, state, MemoryDeviceState(), requests), server)
        server.inner.now += 7 * 86_400_000L
        val c = app(server, state, MemoryDeviceState(), requests)
        assertEquals(ServerResult.DONE, c.entry.resumeOperatorHelp(c.at()), "the bed: the kept request is picked up")
        server.fulfil(server.reqs.keys.single(), uvk, recoverySigner)
        assertEquals(ServerResult.DONE, c.entry.refreshOperatorHelp(c.at()), "the bed: the operator's answer comes")
        c.accept(c.at())
        assertNotNull(c.snapshot.entry as? EntryScreen.ReplacePassword, "the bed: the new password's screen")
        return Triple(server, state, c)
    }

    /** The assisted recovery's routes as an honest server answers them, over [inner], as EngineAssistedRecoveryTest's; the case plays the operator through [fulfil]. */
    private class Assist(val inner: FakeInstance, val crypto: CryptoProvider) : WireClient {
        override val origin: String get() = inner.origin

        // The served recovery key pair of the first card's key: the device holds the answer's signer to the pin by it.
        init { inner.override[WireRoute.RECOVERY_PUBKEY] = servedRecoveryKey(crypto, ByteArray(32) { 2 }) }

        class Req(val rPub: String, val rKem: String?, val pollHash: String, val userId: String) {
            var state = "unverified"
            var holdEndsAt: Long? = null
            var sealed: String? = null
        }

        val reqs = LinkedHashMap<String, Req>()
        val code = "314159"
        private var n = 0

        /** When set, the commit waits on it (then is taken as an honest server takes it); [commitReached] says it arrived. */
        var holdCommit: CompletableDeferred<Unit>? = null
        val commitReached = CompletableDeferred<Unit>()

        private fun refuse(status: Int, code: String): WireResult<Nothing> = WireResult.Refused(status, WireError(code, code))

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            val id = pathParams["requestId"]
            fun byPoll(secret: String) = reqs[id]?.takeIf { Bytes.toHexLower(crypto.sha256(Bytes.fromB64(secret))) == it.pollHash }
            return when (route) {
                WireRoute.RECOVERY_REQUEST_CREATE -> {
                    val b = WireJson.json.decodeFromString(RecoveryRequestCreate.serializer(), bodyJson!!)
                    n++
                    val requestId = Bytes.toB64(ByteArray(16) { (it + n).toByte() })
                    inner.accounts[io.silencelen.andvari.core.trust.TrustGrammar.emailNorm(b.email)]?.let { reqs[requestId] = Req(b.rPub, b.rKem, b.pollHash, it.userId) }
                    WireResult.Ok(decode(WireJson.json.encodeToString(RecoveryRequestCreated.serializer(), RecoveryRequestCreated(requestId))), 202)
                }
                WireRoute.RECOVERY_REQUEST_VERIFY -> {
                    val b = WireJson.json.decodeFromString(RecoveryRequestVerify.serializer(), bodyJson!!)
                    val r = reqs[id]?.takeIf { it.state == "unverified" && b.code == code } ?: return refuse(400, "bad_code")
                    r.state = "holding"
                    r.holdEndsAt = inner.now + 7 * 86_400_000L
                    ok(WireJson.json.encodeToString(RecoveryRequestVerified.serializer(), RecoveryRequestVerified("holding", r.holdEndsAt!!)))
                }
                WireRoute.RECOVERY_REQUEST_POLL -> {
                    val b = WireJson.json.decodeFromString(RecoveryPollRequest.serializer(), bodyJson!!)
                    val r = byPoll(b.pollSecret) ?: return refuse(404, "request_unknown")
                    val a = inner.accounts.values.first { it.userId == r.userId }
                    val resp = when {
                        r.state == "vetoed" -> RecoveryPollResponse("vetoed")
                        r.sealed != null -> RecoveryPollResponse("ready", null, r.sealed, a.encryptedIdentitySeed, a.identityPub)
                        r.state == "holding" && inner.now >= r.holdEndsAt!! -> RecoveryPollResponse("awaiting_operator", r.holdEndsAt)
                        else -> RecoveryPollResponse(r.state, r.holdEndsAt)
                    }
                    ok(WireJson.json.encodeToString(RecoveryPollResponse.serializer(), resp))
                }
                WireRoute.RECOVERY_REQUEST_COMMIT -> {
                    holdCommit?.let {
                        commitReached.complete(Unit)
                        it.await()
                    }
                    val b = WireJson.json.decodeFromString(RecoveryRequestCommit.serializer(), bodyJson!!)
                    val r = byPoll(b.pollSecret) ?: return refuse(404, "request_unknown")
                    if (r.sealed == null || r.state == "vetoed") return refuse(409, "request_state")
                    val a = inner.accounts.values.first { it.userId == r.userId }
                    if (b.newAuthKey != null || b.newAuthPub == null || b.newMemberRecovery?.recoveryAuthKey != null) return refuse(400, "bad_auth_pub")
                    a.authPub = b.newAuthPub
                    a.authKey = ""
                    a.kdfSalt = b.newKdfSalt
                    a.kdfParams = b.newKdfParams
                    a.wrappedUvk = b.newWrappedUvk
                    a.memberRecovery = b.newMemberRecovery ?: return refuse(400, "recovery_required")
                    a.pieceId = Bytes.toB64(ByteArray(32) { (90 + n).toByte() })
                    a.recoveryConfirmed = false
                    a.requireLink = false
                    a.totp = null
                    a.devices.clear()
                    val deviceId = "00000000-0000-4000-8000-0000000008${n.toString().padStart(2, '0')}"
                    a.devices[deviceId] = b.device.deviceSecret
                    reqs.remove(id)
                    ok(WireJson.json.encodeToString(SessionResponse.serializer(),
                        SessionResponse(a.userId, deviceId, "at-$deviceId", "rt-$deviceId", inner.keys(a), "member", false, false, a.pieceId)))
                }
                else -> inner.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
        }

        /** The operator's `recovery-cli assist` and `fulfil`: a 0x09 payload for the request's account, signed by [signer]. */
        fun fulfil(requestId: String, uvk: ByteArray, signer: KeyPairBytes) {
            val r = reqs.getValue(requestId)
            val email = inner.accounts.entries.first { it.value.userId == r.userId }.key
            val frame = AssistedRecoveryTrust.sign(crypto, signer, AssistedRecoveryFields(inner.instanceId, r.userId, requestId, r.rPub, uvk, inner.now,
                email = email, commit = crypto.randomBytes(32)))
            r.sealed = Bytes.toB64(AssistedRecoveryTrust.seal(crypto, Bytes.fromB64(r.rPub), Bytes.fromB64(r.rKem!!), frame))
        }
    }

    private fun app(server: Assist, state: DeviceState, secure: DeviceState, requests: DeviceState? = null): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), state, secure, crypto,
            { server.inner.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            requestStore = requests),
    ).also {
        it.linksFlow.answersPollMs = Long.MAX_VALUE
        it.start()
    }

    /** Alice's account on another device: registered with her kit confirmed. Answers the account's key, for the operator. */
    private suspend fun alice(server: Assist): ByteArray {
        val a = app(server, MemoryDeviceState(), MemoryDeviceState())
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), server.origin), "the bed: the server's address")
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()), "the bed: the server is trusted")
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()), "the bed: a sign-up begins there")
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true), "the bed: the address")
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"), "the bed: the code")
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)), "the bed: the account is made")
        rig.kitConfirmed(a)
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the bed: her vault is open")
        return assertNotNull(a.keeper.established, "the bed: her session").account.uvk.copyOut()
    }

    /** From the first screen of [b]: "I lost my master password and my recovery kit", the server behind its gate, the request and its code. */
    private suspend fun askedAndVerified(b: EngineAppApi, server: Assist) {
        b.entry.openSignIn(b.at())
        b.entry.openForgot(b.at())
        b.entry.openAskOperator(b.at())
        assertEquals(ServerResult.DONE, b.entry.chooseOwnServer(b.at(), server.origin), "the bed: the server")
        assertEquals(ServerResult.DONE, b.entry.confirmTrustGate(b.at<EntryScreen.TrustGate>()), "the bed: the server is trusted")
        assertEquals(AskOperatorResult.DONE, b.entry.requestOperatorHelp(b.at<EntryScreen.AskOperator>(), "alice@example.com"), "the bed: the request")
        assertEquals(CodeResult.DONE, b.entry.verifyOperatorHelp(b.at<EntryScreen.OperatorHelp>(), server.code), "the bed: its code")
        assertEquals(OperatorHelpStage.HOLDING, b.at<EntryScreen.OperatorHelp>().stage, "the bed: the request is held")
    }

    /** "It is the same", in its two steps. */
    private fun EngineAppApi.accept(check: EntryScreen.CheckAccount) {
        entry.acceptRecoveredAccount(check)
        entry.acceptRecoveredAccount(at<EntryScreen.CheckAccount>())
    }
}
