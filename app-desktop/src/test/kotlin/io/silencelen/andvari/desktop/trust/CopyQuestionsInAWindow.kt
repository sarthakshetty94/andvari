package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A question of the app that stands in a window over the page, with a yes that waits: [yes] and [no] are what its answers
 * read. A person goes to its page by [leads], and [opens] brings the question up.
 * [done] counts what its yes has done.
 */
internal class QuestionInAWindow(
    val app: AppInAWindow,
    val yes: String,
    val no: String,
    val leads: AppInAWindow.() -> Unit = {},
    val opens: AppInAWindow.() -> Unit,
    val done: AppInAWindow.() -> Int,
)

/** The switch "Keep me signed in", as [api]'s app holds it. */
internal class KeepsTheSignIn(private val api: FakeDesktopAppApi) : SignInKeeping {
    private var isOn = false
    private var account: String? = null
    override val on: Boolean get() = isOn
    override val keptFor: String? get() = account

    override fun set(on: Boolean, account: String?) {
        isOn = on
        this.account = account
        if (!on) api.script.keepSignedInTurnedOff()
    }
}

/**
 * The questions whose yes deletes this computer's copy of an account: signing out, switching servers, forgetting a server, and
 * turning off "Keep me signed in" over a stopped copy.
 */
internal object CopyQuestionsInAWindow {
    private fun words(p: Placeholder): String = UiText.ph(p).shown()
    private fun words(k: CopyKey): String = UiText.of(k).shown()

    private val cancel = words(CopyKey.CANCEL)

    private fun at(scene: FakeScene = FakeScene.VAULTS): FakeDesktopAppApi = FakeScenes.desktopAt(scene)

    /** Something is saved while the server can't be reached: it waits here to be sent. */
    private fun changeNotSent(api: FakeDesktopAppApi) {
        val c = assertNotNull(api.fakeContent, "bed: the vault is open")
        c.setOffline(true)
        val saved = runBlocking { c.saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), null) }
        assertEquals(ActionResult.Ok, saved, "bed: a change is kept here")
    }

    private fun forgetting(api: FakeDesktopAppApi): QuestionInAWindow {
        val forget = words(CopyKey.FORGET_THIS_SERVER)
        return QuestionInAWindow(AppInAWindow(api), forget, cancel, leads = { clicks(words(Placeholder.SETTINGS)) }, opens = { clicksNow(forget) }) {
            count("forgetServer", "forgetServerConfirmed")
        }
    }

    fun forgettingTheServer(): QuestionInAWindow = forgetting(at())

    /** Two vaults kept under "Recently removed" go with it, and the question says so. */
    fun forgettingTheServerAndTheVaultsKeptHere(): QuestionInAWindow = forgetting(at().also { it.script.heldCopiesAtForget(2) })

    /** The account's server moved, and this computer knows the one at the new address already. */
    fun forgettingTheOtherServer(): QuestionInAWindow {
        val api = at(FakeScene.CARD_MOVE_ALREADY_PINNED)
        return QuestionInAWindow(AppInAWindow(api), words(CopyKey.FORGET_THIS_SERVER), cancel, opens = { clicksNow(words(Placeholder.FORGET_OTHER_SERVER)) }) {
            count("forgetServerAtNewAddress", "forgetServerAtNewAddressConfirmed")
        }
    }

    fun signingOut(api: FakeDesktopAppApi = at()): QuestionInAWindow {
        val signOut = words(Placeholder.SIGN_OUT)
        return QuestionInAWindow(AppInAWindow(api), signOut, words(Placeholder.STAY_SIGNED_IN), leads = { clicks(words(Placeholder.SETTINGS)) }, opens = { clicksNow(signOut) }) {
            count("signOut", "signOutConfirmed")
        }
    }

    /** The second question, where a change made here was never sent. The first one is on show, and its "Sign out" brings the second. */
    fun signingOutOverChangesNotSent(): QuestionInAWindow {
        val api = at().also { changeNotSent(it) }
        val signOut = words(Placeholder.SIGN_OUT)
        return QuestionInAWindow(
            AppInAWindow(api), words(Placeholder.SIGN_OUT_ALL_THE_SAME), words(Placeholder.STAY_SIGNED_IN),
            leads = {
                clicks(words(Placeholder.SETTINGS))
                clicks(signOut)
            },
            opens = { clicksNow(signOut, inTheDialog = true) },
        ) { count("signOut", "signOutConfirmed") }
    }

    /** Signing out on the lock screen, over a copy that can't be opened. */
    fun deletingACopyThatCantBeOpened(): QuestionInAWindow {
        val api = at()
        api.lock()
        api.script.openingFails(true)
        val signOut = words(Placeholder.SIGN_OUT)
        return QuestionInAWindow(AppInAWindow(api), words(CopyKey.SIGN_OUT_UNOPENABLE_DELETE), words(Placeholder.STAY_SIGNED_IN), opens = { clicksNow(signOut) }) {
            count("signOutConfirmed")
        }
    }

    /** What the button reads that switches to the server of the invitation open here. */
    private fun switchOf(api: FakeDesktopAppApi): String =
        UiText.of(assertIs<OpenedInvite.OtherInstance>(api.snapshot.account?.opened, "bed: an invitation for another server is open").switchLabel).shown()

    fun switchingServers(api: FakeDesktopAppApi = at(FakeScene.OPENED_OTHER_INSTANCE)): QuestionInAWindow {
        return QuestionInAWindow(AppInAWindow(api), switchOf(api), cancel, opens = { clicksNow(words(Placeholder.SHARING)) }) {
            count("switchInstance", "switchInstanceConfirmed")
        }
    }

    /** The second question, where a change made here was never sent. The first one is on show. */
    fun switchingServersOverChangesNotSent(): QuestionInAWindow {
        val api = at(FakeScene.OPENED_OTHER_INSTANCE).also { changeNotSent(it) }
        val switch = switchOf(api)
        return QuestionInAWindow(
            AppInAWindow(api), words(Placeholder.SWITCH_ALL_THE_SAME), cancel,
            leads = { clicks(words(Placeholder.SHARING)) }, opens = { clicksNow(switch, inTheDialog = true) },
        ) { count("switchInstance", "switchInstanceConfirmed") }
    }

    /** An open vault with a copy kept on this computer, which is stopped at a jump of the server's change counter. */
    fun keepingAStoppedCopy(): FakeDesktopAppApi {
        val api = at(FakeScene.LOCKED)
        runBlocking { api.unlock(assertNotNull(api.snapshot.locked, "bed: the lock screen"), FakeScenes.PASSWORD) }
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "bed: the vault is open")
        api.script.jumpStopsTheCopy()
        return api
    }

    /** "Keep me signed in" goes off while the copy here is stopped. */
    fun turningOffKeeping(): QuestionInAWindow {
        val api = keepingAStoppedCopy()
        val keeps = KeepsTheSignIn(api)
        return QuestionInAWindow(
            AppInAWindow(api, keeping = keeps), words(CopyKey.KEEP_OPERATOR_TURN_OFF), cancel,
            leads = {
                model.setKeepSignIn(true)
                assertTrue(keeps.on, "bed: the switch is on")
            },
            opens = { model.setKeepSignIn(false) },
        ) { if (keeps.on) 0 else 1 }
    }
}
