package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * While a deletion of the account is under way, its page says so, and the iPhone asks for no second one. So the engine's
 * answer that one is under way already ([DeletionResult.UNDER_WAY]) has nothing to add: the iPhone draws nothing for it,
 * and the first deletion stays the person's own.
 */
class IphoneDeletionUnderWayTest {
    private val crypto = createCryptoProvider()
    private val runs = "${IphoneDeletionRows.RUNNING}: ${IphoneText.ph(IphonePlaceholder.DELETION_RUNNING).shown()}"

    /** The engine [inner], which answers every deletion at once with [answer] and asks no server. */
    private class Answering(val inner: AppApi, val answer: DeletionResult) : AppApi by inner {
        override val settings: AccountSettingsApi = object : AccountSettingsApi by inner.settings {
            override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult = answer
        }
    }

    /** The iPhone over the engine of [env], with the Delete account card open in Settings; [api] is what the model asks. */
    private inner class Phone(val env: RestoredStopRig.Env, api: AppApi = env.app) {
        val crashes = Crashes()
        val m = IphoneTrustModel(api, crashes.scope, JOIN_BASE, { 0L }).also { it.asksQuickByItself = false }
        val screens = IphoneScreens(m, crashes.scope, {})
        private val typed = mapOf(IphoneDeletionRows.ADDRESS to RestoredStopRig.EMAIL, IphoneDeletionRows.MASTER to RestoredStopRig.STRONG)

        init {
            seen()
            toSettings()
            press(IphoneDeletionRows.OPEN).tap.press(emptyMap())
            seen()
            assertTrue(assertNotNull(env.app.snapshot.account?.deletion?.plan, "the bed: the page is open").canProceed, "the bed: nothing stands in the way")
        }

        val deletionsSent: Int get() = env.server.sent.count { it.route == WireRoute.ACCOUNT_DELETE }

        fun seen() = m.onSnapshot(env.app.snapshot)

        fun toSettings() {
            screens.actions.openSettings()
            seen()
        }

        fun press(id: String): IphoneRow.Press = assertIs(all().single { it.id == id }, id)

        /** Presses [drawn] with the address and the password typed. */
        fun delete(drawn: IphoneRow.Press) {
            drawn.tap.press(typed)
            seen()
        }

        /** The card as drawn: what each row says, and whether each press is on. */
        fun card(): List<String> = all().filter { it.id.startsWith(IphoneDeletionRows.ROOT) }.map { row ->
            when (row) {
                is IphoneRow.Line -> "${row.id}: ${row.text.shown()}"
                is IphoneRow.Press -> "${row.id}: ${row.label.shown()}, on: ${row.enabled}"
                else -> row.id
            }
        }

        private fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
    }

    /** An open vault, whose server says what a deletion takes and answers that it is done. */
    private suspend fun env(): RestoredStopRig.Env = RestoredStopRig.env(crypto).also {
        it.copyAtRest()
        val personal = assertNotNull(it.app.keeper.established?.account?.personalVaultId, "the bed: a personal vault")
        it.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] =
            WireResult.Ok("""{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        it.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
    }

    @Test
    fun whileItIsUnderWayThePageSaysSoAndASecondPressAsksAndDrawsNothing() = runBlocking<Unit> {
        val b = Phone(env())
        val drawn = b.press(IphoneDeletionRows.DELETE)
        assertTrue(runs !in b.card(), "the bed: no deletion is under way before the press")
        val pages = ArrayList<List<String>>()
        b.env.server.during[WireRoute.ACCOUNT_DELETE] = {
            b.seen()
            pages += b.card()
            b.delete(b.press(IphoneDeletionRows.DELETE))
            pages += b.card()
            b.delete(drawn)
            pages += b.card()
        }
        b.delete(drawn)
        assertEquals(3, pages.size, "the bed: the server held the request")
        assertTrue(runs in pages[0], "the page says that the deletion is under way: ${pages[0]}")
        assertEquals(pages[0], pages[1], "a second press draws nothing")
        assertEquals(pages[0], pages[2], "a second press on the row drawn before the first draws nothing")
        assertEquals(1, b.deletionsSent, "only one deletion is sent")
        assertEquals(AppPhase.ENTRY, b.env.app.snapshot.phase, "its answer ends the account here")
        b.crashes.none()
    }

    /**
     * A lock closes the page. After the unlock, Settings can't be opened until the answer is in, so nothing there can ask
     * for a second deletion.
     */
    @Test
    fun afterALockMeanwhileSettingsStaysShutUntilTheAnswer() = runBlocking<Unit> {
        val b = Phone(env())
        var canPress: Boolean? = null
        var card: List<String>? = null
        b.env.server.during[WireRoute.ACCOUNT_DELETE] = {
            b.env.app.lock()
            b.seen()
            b.env.unlock()
            b.seen()
            val settings = b.press(IphoneVaultRows.SETTINGS).also { canPress = it.enabled }
            settings.tap.press(emptyMap())
            b.toSettings()
            card = b.card()
        }
        b.delete(b.press(IphoneDeletionRows.DELETE))
        assertEquals(false, canPress, "unlocked again: whether Settings can be pressed")
        assertEquals(emptyList(), card, "the rows of Delete account after a press on Settings anyway")
        assertEquals(1, b.deletionsSent, "only one deletion is sent")
        assertEquals(AppPhase.ENTRY, b.env.app.snapshot.phase, "its answer ends the account here")
        b.crashes.none()
    }

    /** In the two cases above no press gets this answer. Here the engine gives it to the first press, and nothing is drawn. */
    @Test
    fun theAnswerThatOneIsUnderWayAlreadyDrawsNothing() = runBlocking<Unit> {
        for (answer in listOf(DeletionResult.UNDER_WAY, DeletionResult.WRONG_PASSWORD)) {
            val env = env()
            val b = Phone(env, Answering(env.app, answer))
            val before = b.card()
            b.delete(b.press(IphoneDeletionRows.DELETE))
            if (answer == DeletionResult.UNDER_WAY) assertEquals(before, b.card(), "$answer: nothing is drawn")
            else assertEquals(before.size + 1, b.card().size, "$answer: the bed: another answer is said")
            b.crashes.none()
        }
    }

    /** A second ask that gets this answer changes nothing: the end that lands is the person's, never said as the server's. */
    @Test
    fun thatAnswerLeavesTheFirstDeletionThePersonsOwn() = runBlocking<Unit> {
        for (answered in listOf(true, false)) {
            val b = Phone(env())
            b.env.server.during[WireRoute.ACCOUNT_DELETE] = { if (answered) b.m.deletionAnswered(DeletionResult.UNDER_WAY) }
            b.delete(b.press(IphoneDeletionRows.DELETE))
            assertEquals(AppPhase.ENTRY, b.env.app.snapshot.phase, "the bed: the account is gone from here")
            assertEquals(ModelLine.PERSON_ENDED_OVERTOOK, b.m.overtookWords(b.env.app.snapshot), "a second ask was answered: $answered")
            b.crashes.none()
        }
    }
}
