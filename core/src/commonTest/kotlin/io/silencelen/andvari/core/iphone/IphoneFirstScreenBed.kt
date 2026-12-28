package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.EngineEntry
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.recovery.LateRecoveryOutcome
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** The iPhone's first screen over the engine of [env]: what its notices say, and a person who closes them. */
internal class IphoneFirstScreenBed(private val env: RestoredStopRig.Env) {
    private var now = 5_000L
    private val crashes = Crashes()
    private val m = IphoneTrustModel(env.app, crashes.scope, JOIN_BASE, { now }).also { it.asksQuickByItself = false }
    private val screens = IphoneScreens(m, crashes.scope, {})

    fun list(): IphoneRowList {
        m.onSnapshot(env.app.snapshot)
        return screens.rows
    }

    private fun notices(): List<IphoneRow.Notice> = list().rows.filterIsInstance<IphoneRow.Notice>()

    /** How many notices say [words]. */
    fun says(words: String): Int = notices().count { words in it.text.shown() }

    /** Tells the engine's first screen that the server refused a recovery the person had left. A notice of its own says so. */
    fun aRecoveryEnds() {
        assertIs<EngineEntry>(env.app.entry).lateOutcome(LateRecoveryOutcome("https://example.com", RECOVERED, LateRecoveryOutcome.Via.KIT, LateRecoveryOutcome.Result.REFUSED))
    }

    /** The person reads the notices, then touches the Dismiss of the first one that says [words]. */
    fun dismiss(words: String) {
        read()
        touch(placeOf(words))
        crashes.none()
    }

    /** As [dismiss], for a notice beside the one that the case is about. Checks that it went. */
    fun close(words: String) {
        dismiss(words)
        assertEquals(0, says(words), "the bed: the notice whose Dismiss was touched went")
    }

    /** As [close], and 200 ms later a second touch in the same place, on the Dismiss that stands there then, if any. */
    fun closeWithTwoTouches(words: String) {
        read()
        val place = placeOf(words)
        touch(place)
        assertEquals(0, says(words), "the bed: the notice whose Dismiss was touched went")
        now += 200
        if (notices().getOrNull(place)?.dismiss != null) touch(place)
        crashes.none()
    }

    /** The app goes, and starts again over what it left on the phone. */
    fun nextStart(): IphoneFirstScreenBed {
        env.app.close()
        return IphoneFirstScreenBed(RestoredStopRig.env(createCryptoProvider(), from = env))
    }

    private fun read() {
        notices()
        now += READ
    }

    private fun placeOf(words: String): Int = notices().indexOfFirst { words in it.text.shown() }

    private fun touch(place: Int) {
        val all = notices()
        val notice = assertNotNull(all.getOrNull(place), "the bed: that notice among ${all.map { it.text.shown() }}")
        assertNotNull(notice.dismiss, "the bed: its Dismiss").tap.press(emptyMap())
    }

    companion object {
        /** Long enough for every notice on show. */
        private const val READ = 2_000L

        /** The address of the account whose recovery ended after the person had left it. */
        const val RECOVERED = "ada@example.com"

        /** The first screen after Forget this server, chosen while an editor held work that wasn't saved. */
        suspend fun afterForgettingTheServerOverAnEditor(): IphoneFirstScreenBed {
            val env = RestoredStopRig.env(createCryptoProvider()).also { it.copyAtRest() }
            val content = assertNotNull(env.app.content, "the bed: the vault is open")
            content.openAttachmentDraft(null)
            content.editorUnsaved(true)
            val server = assertNotNull(env.app.snapshot.instance, "the bed: the server on show")
            if (env.app.instance.forgetServer(server) != PlainResult.DONE) {
                val check = assertNotNull(env.app.instance.forgetServerCheck(server), "the bed: it asks first")
                assertEquals(PlainResult.DONE, env.app.instance.forgetServerConfirmed(check), "the bed: the server is forgotten")
            }
            return IphoneFirstScreenBed(env)
        }

        /** The first screen after a sign-out that the server didn't confirm: the session was due for renewal, and no answer came. */
        suspend fun afterASignOutWithoutAnAnswer(): IphoneFirstScreenBed {
            val env = RestoredStopRig.env(createCryptoProvider()).also { it.copyAtRest() }
            val net = assertIs<BearerTransport>(env.app.engine.transport)
            net.expired += net.sent.mapNotNull { it.bearer }
            net.refreshAnswer = { WireResult.NoAnswer(NoAnswerKind.TIMEOUT) }
            val check = assertNotNull(env.app.signOutCheck(), "the bed: signed in")
            assertEquals(PlainResult.DONE, if (check.needsConfirmation) env.app.signOutConfirmed(check) else env.app.signOut(), "the bed: signed out")
            return IphoneFirstScreenBed(env)
        }
    }
}
