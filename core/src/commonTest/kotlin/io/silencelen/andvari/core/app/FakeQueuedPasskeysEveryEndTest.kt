package io.silencelen.andvari.core.app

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
 * The stand-in counts the passkeys autofill made ([io.silencelen.andvari.core.app.fake.FakeScript.passkeyQueue]) where the
 * engine's sign-out and "Forget this server" (here, and at a moved server's new address) count them: it asks before they
 * go on, refuses a yes given before another passkey was made, and keeps them.
 */
class FakeQueuedPasskeysEveryEndTest {
    private var made = 0

    /** [f] with a store for the passkeys autofill makes. */
    private fun withStore(f: FakeAppApi): FakeAppApi = f.also { it.script.passkeyQueue = InMemorySaveQueue() }

    /** A passkey made for [userId] at [origin], filed as the extension files one (its outside; the seal is never opened). */
    private fun FakeAppApi.makePasskey(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertTrue(script.passkeyQueue.add("p-${made++}", bytes), "rig: the passkey waits")
    }

    @Test fun theSignOutCountsTheAccountsPasskeysAndRefusesAYesGivenBeforeAnotherWasMade() {
        val app = withStore(FakeScenes.at(FakeScene.VAULTS))
        val first = assertNotNull(app.signOutCheck(), "rig: signed in")
        app.makePasskey(first.origin, first.userId)
        val check = assertNotNull(app.signOutCheck())
        assertNotSame(first, check, "the count changed: a new check")
        assertEquals(1, check.queuedPasskeys)
        assertTrue(check.needsConfirmation)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.signOut() }, "the sign-out that asks nothing refuses")
        app.makePasskey(check.origin, check.userId)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.signOutConfirmed(check) }, "the yes did not count the second passkey: refused")
        val again = assertNotNull(app.signOutCheck(), "still signed in")
        assertEquals(2, again.queuedPasskeys)
        assertEquals(PlainResult.DONE, await { app.signOutConfirmed(again) })
        assertEquals(2, app.script.passkeyQueue.entries().size, "the sign-out keeps them")
    }

    @Test fun forgetThisServerCountsEveryAccountsPasskeysThere() {
        val app = withStore(FakeScenes.at(FakeScene.VAULTS))
        val check = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance, "rig: the server on show")))
        // The forgetting counts every account's passkeys at that server: another account's counts too.
        app.makePasskey(check.origin, "another-account")
        assertEquals(PlainResult.STALE, await { app.instance.forgetServerConfirmed(check) }, "the yes did not count the passkey: refused")
        val again = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance, "nothing forgotten")))
        assertNotSame(check, again)
        assertEquals(1, again.queuedPasskeys)
        assertTrue(again.needsConfirmation)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.instance.forgetServer(assertNotNull(app.snapshot.instance)) }, "the forgetting that asks nothing refuses")
        assertEquals(PlainResult.DONE, await { app.instance.forgetServerConfirmed(again) })
        assertEquals(1, app.script.passkeyQueue.entries().size, "the forgetting keeps it")
    }

    @Test fun theForgettingAtTheNewAddressCountsThePasskeysThere() {
        val app = withStore(FakeScenes.at(FakeScene.CARD_MOVE_ALREADY_PINNED))
        val card = assertIs<InstanceCardState.Moved>(app.snapshot.instance?.card)
        val check = assertNotNull(app.instance.forgetServerAtNewAddressCheck(card), "rig: the server at the new address can be forgotten")
        app.makePasskey(card.toOrigin, "another-account")
        assertEquals(PlainResult.STALE, await { app.instance.forgetServerAtNewAddressConfirmed(check) }, "the yes did not count the passkey: refused")
        val again = assertNotNull(app.instance.forgetServerAtNewAddressCheck(card), "nothing forgotten")
        assertNotSame(check, again)
        assertEquals(1, again.queuedPasskeys)
        assertTrue(again.needsConfirmation)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.instance.forgetServerAtNewAddress(card) }, "the forgetting that asks nothing refuses")
        assertEquals(PlainResult.DONE, await { app.instance.forgetServerAtNewAddressConfirmed(again) })
        assertEquals(1, app.script.passkeyQueue.entries().size, "the forgetting keeps it")
    }
}
