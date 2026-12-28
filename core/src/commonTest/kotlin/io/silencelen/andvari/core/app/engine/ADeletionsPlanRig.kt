package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionPlan
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** A vault open with its copy at rest, on a server whose plan for deleting the account the test writes. [own]: the account's personal vault. */
internal class ADeletionsPlanRig private constructor(val e: Env, val own: String) {
    /**
     * The server's plan from now on: the vaults that go, those the account leaves, what stands in the way, the vaults that need
     * a leave, and whether a two-step code is needed.
     */
    fun serverSays(goes: List<String>, left: List<String> = emptyList(), blockers: String = "", leaves: List<String> = emptyList(), code: Boolean = false) {
        fun ids(of: List<String>) = of.joinToString(",") { "\"$it\"" }
        val memberships = leaves.joinToString(",") { """{"vaultId":"$it","head":{"seq":3,"hash":"${"ab".repeat(32)}","at":1}}""" }
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[$blockers],"deletedVaults":[${ids(goes)}],"leftVaults":[${ids(left)}],"memberships":[$memberships],"totpRequired":$code}""", 200)
    }

    suspend fun open(): DeletionScreen {
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion(), "rig: the page opened")
        return page()
    }

    fun page(): DeletionScreen = assertNotNull(e.app.snapshot.account?.deletion, "rig: the page stands")
    fun plan(): DeletionPlan = assertNotNull(page().plan, "rig: the page has a plan")

    /** How many vaults the page says go, and how many it says the account leaves. */
    fun counts(): Pair<Int, Int> = plan().deletedVaults.size to plan().leftVaults.size

    suspend fun yes(to: DeletionScreen, code: String? = null): DeletionResult = e.app.settings.deleteAccount(to, EMAIL, STRONG, code)

    /** How many requests to delete the account went, and how many times its plan was read. */
    fun requests(): Int = e.server.sent.count { it.route == WireRoute.ACCOUNT_DELETE }
    fun plansRead(): Int = e.server.sent.count { it.route == WireRoute.ACCOUNT_DELETE_PREVIEW }

    /** The vaults that the last request to delete named in its [list]; null where it had no such list. */
    fun named(list: String): List<String>? {
        val body: JsonObject = WireJson.json.parseToJsonElement(assertNotNull(e.server.sent.last { it.route == WireRoute.ACCOUNT_DELETE }.body)).jsonObject
        return body[list]?.jsonArray?.map { it.jsonPrimitive.content }
    }

    /** The server refuses the next requests to delete with [status] and [code]. */
    fun refuses(status: Int, code: String, vaults: List<String>? = null) {
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Refused(status, WireError(code, "m", vaultIds = vaults))
    }

    /** The server deletes the account when asked, as from the start. */
    fun deletes() {
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
    }

    companion object {
        const val FAMILY = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        const val TRAVEL = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        const val GARDEN = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"

        /** What stands in the way where the account owns [FAMILY] with two others. */
        const val FAMILY_IS_SHARED = """{"kind":"shared_vault","vaultId":"$FAMILY","others":2}"""

        suspend fun make(crypto: CryptoProvider): ADeletionsPlanRig {
            val e = RestoredStopRig.env(crypto)
            e.copyAtRest()
            return ADeletionsPlanRig(e, assertNotNull(e.app.keeper.established?.account?.personalVaultId, "rig: an account with a vault of its own")).also { it.deletes() }
        }
    }
}
