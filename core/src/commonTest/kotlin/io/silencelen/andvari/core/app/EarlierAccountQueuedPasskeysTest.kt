package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.OriginCanon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The confirmation of forgetting the earlier account says the passkeys the iPhone's AutoFill extension made for that
 * account that wait, in their own words (one, many, cannot tell), right before its last line, and never says that every
 * change was synced while one waits. The stand-in counts them ([io.silencelen.andvari.core.app.fake.FakeScript.passkeyQueue])
 * where the engine does, refuses a yes given before another was made, and keeps them where the engine keeps them.
 */
class EarlierAccountQueuedPasskeysTest {
    private val o = "https://h.example"
    private val label = InstanceLabel("Home", o, ServerKind.PRIVATE_SERVER, false)
    private var made = 0

    /** The offer with a copy kept here, at its second step unless not [confirming], counting [n] waiting passkeys. */
    private fun offer(n: Int?, unsent: Int? = 0, held: Int? = 0, confirming: Boolean = true) =
        EarlierAccountKnown(
            "a@example.com", label, true, unsent, confirming, o, "a@example.com", "earlier-account", Any(), "served-account",
            heldCopies = held, queuedPasskeys = n,
        )

    @Test fun theConfirmationSaysThePasskeysThatStayRightBeforeItsLastLineAndNeverThatAllSynced() {
        assertNull(offer(0).passkeysLine, "none waits: no line")
        assertEquals(CopyKey.REMADE_ACCOUNT_PASSKEYS_KEPT_ONE, offer(1).passkeysLine?.key)
        val many = assertNotNull(offer(3).passkeysLine)
        assertEquals(CopyKey.REMADE_ACCOUNT_PASSKEYS_KEPT_MANY, many.key)
        assertEquals(listOf("3"), many.values, "the count is its one value")
        assertEquals(CopyKey.REMADE_ACCOUNT_PASSKEYS_UNKNOWN, offer(null).passkeysLine?.key)
        assertEquals(offer(0).confirmLines.map { it.key }, offer(0).confirmLinesWith(0).map { it.key }, "none waits: the lines as before")
        assertEquals(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT, offer(0).confirmLinesWith(0)[1].key, "none waits: the copy's line as before")
        for (n in listOf(1, 3, null)) {
            val keys = offer(n).confirmLinesWith(0).map { it.key }
            assertEquals(CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS, keys.last(), "$n waiting: the line that it cannot be undone stays last")
            assertEquals(assertNotNull(offer(n).passkeysLine).key, keys[keys.size - 2], "$n waiting: the passkeys' line right before it")
            assertEquals(CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_DELETED, keys[1], "$n waiting: never that every change was synced")
            assertEquals(
                CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_DELETED, offer(n, held = 2).confirmLinesWith(0)[1].key,
                "$n waiting: nor its twin for kept vaults",
            )
            assertEquals(
                CopyKey.REMADE_ACCOUNT_CONFIRM_COPY_UNSENT, offer(n, unsent = 2).confirmLinesWith(0)[1].key,
                "$n waiting: a count of changes still stands",
            )
            assertTrue(offer(n, confirming = false).confirmLinesWith(0).isEmpty(), "$n waiting: no lines before the second step")
        }
        assertEquals(
            listOf(CopyKey.REMADE_ACCOUNT_CAUGHT_LOGINS_LOST_ONE, CopyKey.REMADE_ACCOUNT_PASSKEYS_KEPT_MANY, CopyKey.REMADE_ACCOUNT_CONFIRM_ALWAYS),
            offer(2).confirmLinesWith(1).map { it.key }.takeLast(3),
            "the caught logins' line, then the passkeys', then the last line",
        )
    }

    /** [f] with a store for the passkeys autofill makes. */
    private fun withStore(f: FakeAppApi): FakeAppApi = f.also { it.script.passkeyQueue = InMemorySaveQueue() }

    /** A passkey made for [userId] at [origin], filed as the extension files one (its outside; the seal is never opened). */
    private fun FakeAppApi.makePasskey(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertTrue(script.passkeyQueue.add("p-${made++}", bytes), "rig: the passkey waits")
    }

    @Test fun theStandInCountsTheEarlierAccountsPasskeysRefusesAYesGivenBeforeAnotherWasMadeAndKeepsThem() {
        val app = withStore(FakeScenes.at(FakeScene.SIGN_IN))
        app.script.publicInstance.addAccount(ADA, PW)
        app.script.earlierAccountKnown = true
        app.script.identityFault = true
        assertEquals(SignInAnswer.IDENTITY_FAULT, await { app.entry.submitSignIn(app.on(), ADA, PW) })
        assertTrue(app.entry.askToForgetEarlierAccount(assertNotNull(app.snapshot.earlierAccount, "rig: the offer stands")))
        val confirmation = assertNotNull(app.snapshot.earlierAccount)
        assertEquals(0, confirmation.queuedPasskeys)
        // The account the server serves now, and the earlier account at another server: neither is counted.
        app.makePasskey(confirmation.origin, confirmation.servedUserId)
        app.makePasskey("https://elsewhere.example", confirmation.earlierUserId)
        app.makePasskey(confirmation.origin, confirmation.earlierUserId)
        assertEquals(
            ForgetEarlierResult.NOT_CONFIRMED, await { app.entry.forgetEarlierAccount(confirmation) },
            "the yes did not count the passkey: nothing forgotten",
        )
        val again = assertNotNull(app.snapshot.earlierAccount, "the confirmation is shown again")
        assertNotSame(confirmation, again)
        assertTrue(again.confirming)
        assertEquals(1, again.queuedPasskeys, "the earlier account's own at its server")
        assertEquals(CopyKey.REMADE_ACCOUNT_PASSKEYS_KEPT_ONE, again.passkeysLine?.key)
        assertEquals(ForgetEarlierResult.FORGOTTEN, await { app.entry.forgetEarlierAccount(again) })
        assertEquals(3, app.script.passkeyQueue.entries().size, "the forgetting keeps every one")
    }
}
