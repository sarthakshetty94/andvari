package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The phone's first screen after the person's own sign-out that its server did not confirm, at state level against the
 * fake: its notice says so in the approved words, with Dismiss under it, and Dismiss takes
 * the notice away in the app's state. The unit tests draw no screen that holds the brand head (its drawables come only
 * with the pictures), so the first screen's notice slot is pinned by source, as its other first-screen rules are.
 */
class SignOutNotConfirmedNoticeOnPhoneTest {
    private companion object {
        /** The notice's approved words, copied as they are. */
        const val WORDS = "andvari couldn't confirm with the server that every sign-out on this device went through, so one or more sign-ins may still be open there. On another device, open each account that was signed out on this one, and look under Settings → Your devices. If this device is still signed in there, choose Sign this device out."

        /** What the first screen's Dismiss under the notice runs when it is pressed. */
        const val DISMISS_PRESS = "OnlyTelling(listOf(line)) { model.act { entry.dismissSignOutNotConfirmed(screen) } }"
    }

    private val entrySource = File("src/main/kotlin/io/silencelen/andvari/app/trust/EntryScreens.kt").readText()

    /** The first screen's notice slot, from `screen.notice?.let` to the gap under its Dismiss. */
    private fun noticeSlot(): String =
        entrySource.substringAfter("internal fun FirstRunScreen(").substringAfter("screen.notice?.let { notice ->").substringBefore("Gap()")

    /** The fake at the first screen after a sign-out its server did not confirm, reached by the scene's name, with the phone's model over it. */
    private fun firstScreen(): Triple<FakeAppApi, TrustModel, EntryScreen.FirstRun> {
        val scene = assertNotNull(
            FakeScene.entries.firstOrNull { it.name == "FIRST_RUN_SIGN_OUT_NOT_CONFIRMED" },
            "the fake has a scene for the first screen after a sign-out its server did not confirm",
        )
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        model.onSnapshot(api.snapshot)
        val screen = assertIs<EntryScreen.FirstRun>(api.snapshot.entry)
        assertEquals("SIGN_OUT_NOT_CONFIRMED", screen.notice?.name, "the first screen's notice is the unconfirmed sign-out's")
        return Triple(api, model, screen)
    }

    @Test
    fun theFirstScreenSaysTheApprovedWordsForASignOutItsServerDidNotConfirm() {
        firstScreen()
        val slot = noticeSlot()
        assertTrue(slot.trimStart().startsWith("val line = when (notice) {"), "the slot takes the notice's line: $slot")
        assertTrue(
            slot.contains("FirstRunNotice.SIGN_OUT_NOT_CONFIRMED -> UiText.ph(Placeholder.NOTICE_SIGN_OUT_NOT_CONFIRMED)"),
            "the slot says this notice in its own line: $slot",
        )
        val line = assertNotNull(Placeholder.entries.firstOrNull { it.name == "NOTICE_SIGN_OUT_NOT_CONFIRMED" }, "the phone has the notice's line")
        assertEquals(WORDS, UiText.ph(line).shown())
    }

    @Test
    fun dismissTakesTheNoticeAway() {
        val (api, model, screen) = firstScreen()
        assertTrue(noticeSlot().contains(DISMISS_PRESS), "Dismiss stands under the notice: ${noticeSlot()}")
        // The press: what the Dismiss under this notice runs.
        model.act { entry.dismissSignOutNotConfirmed(screen) }
        val after = assertIs<EntryScreen.FirstRun>(api.snapshot.entry, "Dismiss keeps the first screen")
        assertNull(after.notice, "Dismiss took the notice away")
    }
}
