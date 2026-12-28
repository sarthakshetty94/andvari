package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.TokenSource
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.recovery.LateRecoveryOutcome
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.WireTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.lang.reflect.Modifier
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * A phone over the shared code's real engine and its test server, for tests that draw a page over it. What the app keeps on
 * the phone stays through each start of the app. An account can be made there, its vault locked and opened, and the app
 * stopped and started again.
 */
internal class EngineOnPhoneRig {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val runs = ArrayList<EngineAppApi>()

    /** Closes every run of the app that a case started. */
    fun close() = runs.forEach { runCatching { it.close() } }

    private class Files : VaultCacheFiles {
        private val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean = caches.remove(fileName) != null
    }

    private class Records : KeptStorage {
        private val records = HashMap<String, InMemoryFillSnapshots>()
        private val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobs.getOrPut(name) { InMemoryBlobs() }
    }

    /** The test server, whose vaults are empty. */
    class Server(val instance: FakeInstance) : WireClient by instance {
        /** Whose vault it hands out. */
        var signedIn = ""

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (route != WireRoute.SYNC) return instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            val personal = instance.accounts[signedIn]?.personalWrap?.vaultId
            val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
            return WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(1, true, vaults, emptyList(), emptyList(), emptyList(), emptyList(), 0, 0))), 200)
        }
    }

    /** The phone's way to [inner]'s servers. While [noAnswerToASignOut], a sign-out goes out and no answer comes back. */
    class Network(private val inner: WireTransport) : WireTransport by inner {
        var noAnswerToASignOut = false

        override fun open(origin: String, tokens: TokenSource?): WireClient {
            val client = inner.open(origin, tokens)
            return object : WireClient by client {
                override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                    if (route == WireRoute.LOGOUT && noAnswerToASignOut) WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
                    else client.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    /** One phone: what the app keeps on it, through every start, and the run that is on now. */
    inner class Phone {
        val state = MemoryDeviceState()
        private val secure = MemoryDeviceState()
        private val files = Files()
        private val stores = ContentStores(crypto, Records(), InMemorySaveQueue())
        val server = Server(FakeInstance(crypto))
        lateinit var network: Network
        lateinit var api: EngineAppApi
        lateinit var m: TrustModel

        init {
            start()
        }

        /** The app starts: nothing of an earlier run is in memory but what the phone's stores hold. */
        fun start() {
            network = Network(BearerTransport(mapOf(server.instance.origin to server)).also { it.clock = { server.instance.now } })
            api = EngineAppApi(
                AppEngine(
                    AppPlatform.ANDROID, "Pixel", network, state, secure, crypto, { server.instance.now },
                    baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                    cacheFiles = files, keepsAtRest = { true }, contentStores = stores,
                ),
            ).also { runs += it }
            m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.start() }
            m.onSnapshot(api.snapshot)
        }

        inline fun <reified T : EntryScreen> at(): T = assertIs<T>(api.snapshot.entry, "rig: on ${api.snapshot.entry}")

        /** An account at the test server, Alice's or that of [email], made on this phone and kept here. */
        fun signUp(email: String = "alice@example.com") {
            val a = api
            server.signedIn = email
            runBlocking {
                a.entry.openOwnServer(at())
                assertEquals(ServerResult.DONE, a.entry.submitServerAddress(at(), "h.example"), "rig: the server's address")
                (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it), "rig: trusted") }
                assertEquals(ServerResult.DONE, a.entry.createAccountHere(at()), "rig: an account here")
                assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(at(), email, true), "rig: the sign-up starts")
                assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(at(), "482915"), "rig: the code")
                assertEquals(CreateAccountResult.DONE, a.entry.createAccount(at(), NewAccountInput("", "P", strong, true)), "rig: the account")
                val kit = at<EntryScreen.Kit>().kit
                val groups = assertNotNull(a.kit.kitDocument(kit), "rig: the kit").groups
                a.kit.proceedToConfirm(kit)
                val confirm = at<EntryScreen.Kit>().kit
                assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { groups[it - 1] }), "rig: the kit is confirmed")
            }
            assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "rig: the vault is open")
        }

        /**
         * The app was stopped after Rowan's account was deleted here, before anybody closed the notice: one login came in
         * from autofill after the yes. This is the record that the shared code keeps of it until then.
         */
        fun owesTheNotice() = state.set(
            "ovh.app.deleting",
            """[["notice:","rowan@example.com","Old server","https://old.example","PRIVATE_SERVER","selfNamed:yes","forgotten:yes","late:1","passkeysLate:0","left:no"]]""",
        )

        /** The vault kept here is opened from its lock screen. */
        fun open() {
            val a = api
            runBlocking { assertEquals(VaultUnlockResult.DONE, a.unlock(assertNotNull(a.snapshot.locked, "rig: locked"), strong), "rig: opened") }
            m.onSnapshot(a.snapshot)
        }

        fun lock() {
            api.lock()
            m.onSnapshot(api.snapshot)
        }

        /** Alice's vault is opened, a new item's editor holds work, and her server is forgotten over it. */
        fun forgetTheServerOverAnEditor() {
            val a = api
            open()
            val c = assertNotNull(m.content.value, "rig: the vault's content")
            c.openAttachmentDraft(null)
            c.editorUnsaved(true)
            val shown = assertNotNull(a.snapshot.instance, "rig: the server on show")
            runBlocking {
                if (a.instance.forgetServer(shown) != PlainResult.DONE) {
                    val check = assertNotNull(a.instance.forgetServerCheck(shown), "rig: the forgetting asks first")
                    assertEquals(PlainResult.DONE, a.instance.forgetServerConfirmed(check), "rig: the server is forgotten")
                }
            }
            m.onSnapshot(a.snapshot)
        }

        val first: EntryScreen.FirstRun get() = at()

        /** Alice signs out of her open vault, and no answer comes from her server. Answers the notice that says so. */
        fun signOutUnconfirmed(): String {
            val a = api
            network.noAnswerToASignOut = true
            runBlocking {
                val check = a.signOutCheck()
                assertEquals(PlainResult.DONE, if (check?.needsConfirmation == true) a.signOutConfirmed(check) else a.signOut(), "rig: signed out")
            }
            m.onSnapshot(a.snapshot)
            assertEquals(FirstRunNotice.SIGN_OUT_NOT_CONFIRMED, first.notice, "rig: the first screen says that the server didn't confirm it")
            return UiText.ph(Placeholder.NOTICE_SIGN_OUT_NOT_CONFIRMED).shown()
        }

        /** The notice of the deleted account: its paragraphs, as they are to be read. */
        fun notice(of: AccountDeletedNotice?): List<String> =
            assertNotNull(of, "rig: the notice of the deleted account stands").let { n -> listOfNotNull(n.line, n.lateLine) }.map { UiText.of(it).shown() }

        /**
         * A recovery that the person left before its server answered comes to its end now, refused: handed on as the engine
         * hands it on. Answers its line on the first screen.
         */
        fun aRecoveryEndsLate(): String {
            val given = mapOf<String, Any>(
                "origin" to "https://old.example", "email" to "bob@example.com",
                "via" to LateRecoveryOutcome.Via.KIT, "result" to LateRecoveryOutcome.Result.REFUSED,
            )
            // Its fields are given by name. One that isn't given is null.
            val fields = LateRecoveryOutcome::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
            assertEquals(emptySet(), given.keys - fields.map { it.name }.toSet(), "rig: the fields of a recovery's end")
            val outcome = LateRecoveryOutcome::class.java.declaredConstructors.single { c -> c.parameterTypes.toList() == fields.map { it.type } }
                .apply { isAccessible = true }
                .newInstance(*fields.map { given[it.name] }.toTypedArray())
            val entry = EngineAppApi::class.java.getDeclaredField("entryPart").apply { isAccessible = true }.get(api)
            entry.javaClass.getMethod("lateOutcome", LateRecoveryOutcome::class.java).invoke(entry, outcome)
            m.onSnapshot(api.snapshot)
            return UiText.of(assertNotNull(first.lateRecovery, "rig: the first screen says what the recovery came to").line).shown()
        }
    }
}
