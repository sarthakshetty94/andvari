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
import kotlin.test.assertTrue

/**
 * The stand-in counts the logins autofill caught ([io.silencelen.andvari.core.app.fake.FakeScript.caughtQueue]) where the
 * engine's checks count them, and refuses a yes as the engine does when a login was caught after its check was handed
 * out: nothing goes, and the question asked again counts the login. Its yes then goes on.
 */
class FakeCaughtLoginsYesAfterACountChangedTest {
    private var filed = 0

    /** [f] with a save queue for the logins autofill catches. */
    private fun withQueue(f: FakeAppApi): FakeAppApi = f.also { it.script.caughtQueue = InMemorySaveQueue() }

    /** A login caught for [userId] at [origin], filed in the queue as autofill files one. */
    private fun FakeAppApi.catchLogin(origin: String, userId: String) {
        val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA"))
        assertTrue(script.caughtQueue.add("caught-${filed++}", bytes), "rig: the login waits in the queue")
    }

    private fun FakeAppApi.card(): HeldOperatorAccount =
        assertNotNull(assertIs<EntryScreen.FirstRun>(snapshot.entry, "on ${snapshot.entry}").heldAsOperator, "rig: the account is held")

    @Test fun aLoginCaughtBetweenTheSignOutsQuestionAndItsYesStopsTheSignOut() {
        val app = withQueue(FakeScenes.at(FakeScene.VAULTS))
        val check = assertNotNull(app.signOutCheck(), "rig: signed in")
        app.catchLogin(check.origin, check.userId)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.signOutConfirmed(check) }, "the yes did not count the login: refused")
        val again = assertNotNull(app.signOutCheck(), "still signed in")
        assertNotSame(check, again)
        assertEquals(1, again.caughtLogins)
        assertTrue(again.needsConfirmation)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.signOut() }, "the sign-out that asks nothing refuses too")
        assertEquals(PlainResult.DONE, await { app.signOutConfirmed(again) })
    }

    @Test fun aLoginCaughtBetweenTheQuestionOfForgetThisServerAndItsYesStopsTheYes() {
        val app = withQueue(FakeScenes.at(FakeScene.VAULTS))
        val check = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance, "rig: the server on show")))
        // The forgetting takes every account's caught logins at that server: another account's counts too.
        app.catchLogin(check.origin, "another-account")
        assertEquals(PlainResult.STALE, await { app.instance.forgetServerConfirmed(check) }, "the yes did not count the login: refused")
        val again = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance, "nothing forgotten")))
        assertNotSame(check, again)
        assertEquals(1, again.caughtLogins)
        assertTrue(again.needsConfirmation)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.instance.forgetServer(assertNotNull(app.snapshot.instance)) }, "the forgetting that asks nothing refuses too")
        assertEquals(PlainResult.DONE, await { app.instance.forgetServerConfirmed(again) })
    }

    @Test fun aLoginCaughtBetweenTheQuestionAtTheNewAddressAndItsYesStopsTheYes() {
        val app = withQueue(FakeScenes.at(FakeScene.CARD_MOVE_ALREADY_PINNED))
        val card = assertIs<InstanceCardState.Moved>(app.snapshot.instance?.card)
        val check = assertNotNull(app.instance.forgetServerAtNewAddressCheck(card), "rig: the server at the new address can be forgotten")
        app.catchLogin(card.toOrigin, "another-account")
        assertEquals(PlainResult.STALE, await { app.instance.forgetServerAtNewAddressConfirmed(check) }, "the yes did not count the login: refused")
        val again = assertNotNull(app.instance.forgetServerAtNewAddressCheck(card), "nothing forgotten")
        assertNotSame(check, again)
        assertEquals(1, again.caughtLogins)
        assertTrue(again.needsConfirmation)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.instance.forgetServerAtNewAddress(card) }, "the forgetting that asks nothing refuses too")
        assertEquals(PlainResult.DONE, await { app.instance.forgetServerAtNewAddressConfirmed(again) })
    }

    @Test fun aLoginCaughtBetweenTheQuestionOfTheForgettingAfterAnUnknownDeletionAndItsYesStopsTheYes() {
        val app = withQueue(FakeScenes.at(FakeScene.VAULTS)).also { it.script.deletionOutcomeUnknown = true }
        val check = assertNotNull(app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        app.catchLogin(check.origin, check.userId)
        assertEquals(PlainResult.STALE, await { app.forgetAfterUnknownDeletion(check) }, "the yes did not count the login: refused")
        val again = assertNotNull(app.forgetAfterUnknownDeletionCheck(), "nothing forgotten: the offer stands")
        assertNotSame(check, again)
        assertEquals(1, again.caughtLogins)
        assertEquals(PlainResult.DONE, await { app.forgetAfterUnknownDeletion(again) })
    }

    @Test fun aLoginCaughtBetweenTheConfirmationOfForgettingTheEarlierAccountAndItsYesForgetsNothing() {
        val app = withQueue(FakeScenes.at(FakeScene.SIGN_IN))
        app.script.publicInstance.addAccount(ADA, PW)
        app.script.earlierAccountKnown = true
        app.script.identityFault = true
        assertEquals(SignInAnswer.IDENTITY_FAULT, await { app.entry.submitSignIn(app.on(), ADA, PW) })
        assertTrue(app.entry.askToForgetEarlierAccount(assertNotNull(app.snapshot.earlierAccount, "rig: the offer stands")))
        val confirmation = assertNotNull(app.snapshot.earlierAccount)
        app.catchLogin(confirmation.origin, confirmation.earlierUserId)
        assertEquals(ForgetEarlierResult.NOT_CONFIRMED, await { app.entry.forgetEarlierAccount(confirmation) }, "the yes did not count the login: nothing forgotten")
        val again = assertNotNull(app.snapshot.earlierAccount, "the confirmation is shown again")
        assertNotSame(confirmation, again)
        assertTrue(again.confirming)
        assertEquals(1, again.caughtLogins)
        assertEquals(ForgetEarlierResult.FORGOTTEN, await { app.entry.forgetEarlierAccount(again) })
    }

    @Test fun aLoginCaughtBetweenTheHeldOperatorAccountsCardAndItsRemovalStopsTheRemoval() {
        val app = withQueue(FakeScenes.at(FakeScene.VAULTS))
        val signedIn = assertNotNull(app.signOutCheck(), "rig: signed in")
        app.script.handoverMadeThisAccountTheOperator()
        val card = app.card()
        app.catchLogin(signedIn.origin, signedIn.userId)
        assertEquals(PlainResult.STALE, await { app.entry.removeHeldOperatorAccount(card) }, "the yes did not count the login: refused")
        assertNotNull(app.script.heldAsOperator, "nothing removed")
        val again = app.card()
        assertNotSame(card, again, "the first screen shows the card counted again")
        assertEquals(1, again.caughtLogins)
        assertEquals(PlainResult.DONE, await { app.entry.removeHeldOperatorAccount(again) })
    }
}
