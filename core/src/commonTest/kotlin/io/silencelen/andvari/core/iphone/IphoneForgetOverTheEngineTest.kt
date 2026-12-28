package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.note
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.noteAt
import io.silencelen.andvari.core.app.engine.ForgettingRoadsNoteRig.pinnedThere
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Forgetting a server on the iPhone, over the real engine, while a note at rest still has to tell that a change wasn't
 * saved, and no open vault tells it. The question says so without a name. A yes to a question that doesn't say it yet
 * forgets nothing.
 */
class IphoneForgetOverTheEngineTest {
    private val lines = listOf(CopyKey.UNTOLD_NOT_SAVED, CopyKey.UNTOLD_GOES).map { IphoneText.of(it).shown() }

    /** The iPhone's screens over the engine of [env]. The question's ids start with [at]. */
    private class Phone(val env: RestoredStopRig.Env, val at: String) {
        private var now = 5_000L
        val crashes = Crashes()
        val m = IphoneTrustModel(env.app, crashes.scope, JOIN_BASE, { now }).also { it.asksQuickByItself = false }
        val screens = IphoneScreens(m, crashes.scope, {})

        fun all(): List<IphoneRow> {
            m.onSnapshot(env.app.snapshot)
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        }

        fun said(): List<String> = all().filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith("$at.line.") }.map { it.text.shown() }

        /** A tap on the press as it's drawn now. Then the page is drawn again and stands for [PRESS_WAITS]. */
        fun tap(part: String) {
            all().filterIsInstance<IphoneRow.Press>().single { it.id == "$at.$part" }.tap.press(emptyMap())
            all()
            now += PRESS_WAITS
        }
    }

    /**
     * The question opens with nothing to tell. While it stands, a note of [account] at [origin] is stored. Now its yes
     * forgets nothing, and the question ends with the note's lines. The yes to that question forgets.
     */
    private fun assertSaysTheNote(phone: Phone, origin: String, account: String) {
        phone.tap("forget")
        assertEquals(emptyList(), phone.said().filter { it in lines }, "the bed: nothing to tell yet")
        phone.env.noteAt(origin, account)
        phone.tap("yes")
        assertNotNull(phone.env.note(origin, account), "a yes to a question that doesn't say it yet forgets nothing")
        assertEquals(lines, phone.said().takeLast(2), "the question says what there is to tell")
        phone.tap("yes")
        assertNull(phone.env.note(origin, account), "the yes to that forgets")
        phone.crashes.none()
    }

    @Test
    fun forgettingTheServerSaysTheNoteAtAFormerAddress() = runBlocking<Unit> {
        val env = RestoredStopRig.env(ForgettingRoadsNoteRig.crypto).also { it.copyAtRest() }
        val (_, account) = env.account()
        env.app.noteHeld(ForgettingRoadsNoteRig.former, account)
        val phone = Phone(env, IphoneVaultRows.SETTINGS_SERVER_FORGET)
        phone.screens.actions.openSettings()
        assertSaysTheNote(phone, ForgettingRoadsNoteRig.former, account)
    }

    @Test
    fun forgettingTheServerAtTheNewAddressSaysTheNoteOfTheAccountThere() = runBlocking<Unit> {
        val bed = ForgettingRoadsNoteRig.bed()
        bed.pinnedThere()
        assertSaysTheNote(Phone(bed.e, IphoneVaultRows.CARD_FORGET_OTHER), ForgettingRoadsNoteRig.MOVED, ForgettingRoadsNoteRig.THERE)
    }

    private companion object {
        /** Long enough for a question that has just come up, or that moved. */
        const val PRESS_WAITS = 2_000L
    }
}
