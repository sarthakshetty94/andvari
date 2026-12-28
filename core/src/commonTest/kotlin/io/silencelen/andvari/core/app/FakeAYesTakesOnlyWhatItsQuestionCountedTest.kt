package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.OriginCanon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The stand-in, like the engine, takes a yes for the very logins its question counted
 * ([io.silencelen.andvari.core.app.fake.FakeScript.caughtQueue]), not for how many they are: where the counted login is
 * gone and another one waits in its place, the number on show stays the same, the yes is refused, and the question asked
 * again is a new one, whose yes goes on. So it is with the passkeys autofill made, which Delete account deletes.
 */
class FakeAYesTakesOnlyWhatItsQuestionCountedTest {
    private var filed = 0

    /** [f] with a queue in which one login waits for [userId] at [origin] before anything is asked. */
    private fun FakeAppApi.withOneCaught(origin: String, userId: String): FakeAppApi = also { it.script.caughtQueue = InMemorySaveQueue() }.also { it.catchLogin(origin, userId) }

    /** A login caught for [userId] at [origin], filed in the queue as autofill files one. */
    private fun FakeAppApi.catchLogin(origin: String, userId: String) {
        val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA"))
        assertTrue(script.caughtQueue.add("caught-${filed++}", bytes), "rig: the login waits in the queue")
    }

    /** The login that waits goes, and another one comes for the same account. */
    private fun FakeAppApi.anotherInItsPlace(origin: String, userId: String) {
        script.caughtQueue.remove(script.caughtQueue.entries().keys.single())
        catchLogin(origin, userId)
        assertEquals(1, script.caughtQueue.entries().size, "rig: one login waits, and it is another one")
    }

    @Test fun signingOut() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        val (origin, userId) = assertNotNull(app.signOutCheck(), "rig: signed in").let { it.origin to it.userId }
        app.withOneCaught(origin, userId)
        val check = assertNotNull(app.signOutCheck())
        assertEquals(1, check.caughtLogins, "rig: the question counts the login that waits")
        assertSame(check, app.signOutCheck(), "rig: while nothing changes, the question on show stands")
        app.anotherInItsPlace(origin, userId)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.signOutConfirmed(check) }, "the yes was given for a login that is gone: refused")
        val again = assertNotNull(app.signOutCheck(), "still signed in")
        assertNotSame(check, again)
        assertEquals(1, again.caughtLogins)
        assertEquals(PlainResult.DONE, await { app.signOutConfirmed(again) })
    }

    @Test fun forgettingTheServer() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        fun ask(): ForgetServerCheck = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance, "rig: the server on show")))
        val origin = ask().origin
        app.withOneCaught(origin, "another-account")
        val check = ask()
        assertEquals(1, check.caughtLogins, "rig: the question counts the login that waits")
        assertSame(check, ask(), "rig: while nothing changes, the question on show stands")
        app.anotherInItsPlace(origin, "another-account")
        assertEquals(PlainResult.STALE, await { app.instance.forgetServerConfirmed(check) }, "the yes was given for a login that is gone: refused")
        val again = ask()
        assertNotSame(check, again)
        assertEquals(1, again.caughtLogins)
        assertEquals(PlainResult.DONE, await { app.instance.forgetServerConfirmed(again) })
    }

    @Test fun forgettingTheServerAtTheNewAddress() {
        val app = FakeScenes.at(FakeScene.CARD_MOVE_ALREADY_PINNED)
        val card = assertIs<InstanceCardState.Moved>(app.snapshot.instance?.card)
        app.withOneCaught(card.toOrigin, "another-account")
        val check = assertNotNull(app.instance.forgetServerAtNewAddressCheck(card), "rig: the server at the new address can be forgotten")
        assertEquals(1, check.caughtLogins, "rig: the question counts the login that waits")
        assertSame(check, app.instance.forgetServerAtNewAddressCheck(card), "rig: while nothing changes, the question on show stands")
        app.anotherInItsPlace(card.toOrigin, "another-account")
        assertEquals(PlainResult.STALE, await { app.instance.forgetServerAtNewAddressConfirmed(check) }, "the yes was given for a login that is gone: refused")
        val again = assertNotNull(app.instance.forgetServerAtNewAddressCheck(card), "nothing forgotten")
        assertNotSame(check, again)
        assertEquals(1, again.caughtLogins)
        assertEquals(PlainResult.DONE, await { app.instance.forgetServerAtNewAddressConfirmed(again) })
    }

    @Test fun forgettingTheAccountAfterADeletionWithNoAnswer() {
        val app = FakeScenes.at(FakeScene.VAULTS).also { it.script.deletionOutcomeUnknown = true }
        val (origin, userId) = assertNotNull(app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands").let { it.origin to it.userId }
        app.withOneCaught(origin, userId)
        val check = assertNotNull(app.forgetAfterUnknownDeletionCheck())
        assertEquals(1, check.caughtLogins, "rig: the question counts the login that waits")
        assertSame(check, app.forgetAfterUnknownDeletionCheck(), "rig: while nothing changes, the question on show stands")
        app.anotherInItsPlace(origin, userId)
        assertEquals(PlainResult.STALE, await { app.forgetAfterUnknownDeletion(check) }, "the yes was given for a login that is gone: refused")
        val again = assertNotNull(app.forgetAfterUnknownDeletionCheck(), "nothing forgotten: the offer stands")
        assertNotSame(check, again)
        assertEquals(1, again.caughtLogins)
        assertEquals(PlainResult.DONE, await { app.forgetAfterUnknownDeletion(again) })
    }

    @Test fun forgettingAnEarlierAccount() {
        val app = FakeScenes.at(FakeScene.SIGN_IN)
        app.script.publicInstance.addAccount(ADA, PW)
        app.script.earlierAccountKnown = true
        app.script.identityFault = true
        assertEquals(SignInAnswer.IDENTITY_FAULT, await { app.entry.submitSignIn(app.on(), ADA, PW) })
        val offer = assertNotNull(app.snapshot.earlierAccount, "rig: the offer stands")
        app.withOneCaught(offer.origin, offer.earlierUserId)
        assertTrue(app.entry.askToForgetEarlierAccount(offer))
        val confirmation = assertNotNull(app.snapshot.earlierAccount)
        assertEquals(1, confirmation.caughtLogins, "rig: the confirmation counts the login that waits")
        app.anotherInItsPlace(offer.origin, offer.earlierUserId)
        assertEquals(ForgetEarlierResult.NOT_CONFIRMED, await { app.entry.forgetEarlierAccount(confirmation) }, "the yes was given for a login that is gone: refused")
        val again = assertNotNull(app.snapshot.earlierAccount, "the confirmation is shown again")
        assertNotSame(confirmation, again)
        assertEquals(1, again.caughtLogins)
        assertEquals(ForgetEarlierResult.FORGOTTEN, await { app.entry.forgetEarlierAccount(again) })
    }

    @Test fun removingAnAccountHeldAsItsServersOperator() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        val (origin, userId) = assertNotNull(app.signOutCheck(), "rig: signed in").let { it.origin to it.userId }
        app.withOneCaught(origin, userId)
        app.script.handoverMadeThisAccountTheOperator()
        fun card(): HeldOperatorAccount = assertNotNull(assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "on ${app.snapshot.entry}").heldAsOperator, "rig: the account is held")
        val card = card()
        assertEquals(1, card.caughtLogins, "rig: the card counts the login that waits")
        app.anotherInItsPlace(origin, userId)
        assertEquals(PlainResult.STALE, await { app.entry.removeHeldOperatorAccount(card) }, "the yes was given for a login that is gone: refused")
        assertNotNull(app.script.heldAsOperator, "nothing removed")
        val again = card()
        assertNotSame(card, again, "the first screen shows the card counted again")
        assertEquals(1, again.caughtLogins)
        assertEquals(PlainResult.DONE, await { app.entry.removeHeldOperatorAccount(again) })
    }

    @Test fun deletingTheAccount() {
        val app = FakeScenes.at(FakeScene.DELETION)
        val server = assertNotNull(app.session, "rig: signed in").server
        val (origin, userId) = assertNotNull(app.signOutCheck(), "rig: signed in").let { it.origin to it.userId }
        app.withOneCaught(origin, userId)
        val page = pageWithOneCaught(app)
        app.anotherInItsPlace(origin, userId)
        assertEquals(DeletionResult.STALE, await { app.settings.deleteAccount(page, ADA, PW, null) }, "the yes was given for a login that is gone: refused")
        assertTrue(ADA in server.accounts, "the account is still at its server")
        val again = assertNotNull(app.account.deletion, "the page is put again")
        assertNotSame(page, again)
        assertEquals(1, again.caughtLogins)
        assertEquals(DeletionResult.DONE, await { app.settings.deleteAccount(again, ADA, PW, null) })
    }

    /** The page of Delete account once it counts the login that waits: a yes to the page drawn before it is refused, and it is put again. */
    private fun pageWithOneCaught(app: FakeAppApi): DeletionScreen {
        val before = assertNotNull(app.account.deletion, "rig: Delete account is open")
        if (before.caughtLogins == 1) return before
        assertEquals(DeletionResult.STALE, await { app.settings.deleteAccount(before, ADA, PW, null) }, "rig: the page didn't count the login")
        return assertNotNull(app.account.deletion, "rig: the page is put again").also { assertEquals(1, it.caughtLogins, "rig: it counts the login that waits") }
    }

    @Test fun deletingTheAccountWithAnotherPasskeyInTheCountedOnesPlace() {
        val app = FakeScenes.at(FakeScene.DELETION)
        val server = assertNotNull(app.session, "rig: signed in").server
        val (origin, userId) = assertNotNull(app.signOutCheck(), "rig: signed in").let { it.origin to it.userId }
        app.script.passkeyQueue = InMemorySaveQueue()
        fun make() {
            val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
            assertTrue(app.script.passkeyQueue.add("p-${filed++}", bytes), "rig: the passkey waits")
        }
        make()
        val before = assertNotNull(app.account.deletion, "rig: Delete account is open")
        assertEquals(DeletionResult.STALE, await { app.settings.deleteAccount(before, ADA, PW, null) }, "rig: the page didn't count the passkey")
        val page = assertNotNull(app.account.deletion, "rig: the page is put again")
        assertEquals(1, page.queuedPasskeys, "rig: it counts the passkey that waits")
        app.script.passkeyQueue.remove(app.script.passkeyQueue.entries().keys.single())
        make()
        assertEquals(DeletionResult.STALE, await { app.settings.deleteAccount(page, ADA, PW, null) }, "the yes was given for a passkey that is gone: refused")
        assertTrue(ADA in server.accounts, "the account is still at its server")
        val again = assertNotNull(app.account.deletion, "the page is put again")
        assertNotSame(page, again)
        assertEquals(1, again.queuedPasskeys)
        assertEquals(DeletionResult.DONE, await { app.settings.deleteAccount(again, ADA, PW, null) })
    }
}
