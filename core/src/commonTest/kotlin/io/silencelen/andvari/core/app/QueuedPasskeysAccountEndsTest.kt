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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The deletion's question, the forgetting after a deletion whose outcome is not known, and the removal of an account held
 * as its server's operator say the passkeys autofill made that wait in their own words (one, many, cannot tell): the
 * deletion's comes last of its lines; the forgetting and the removal never say that every change has synced while one
 * waits. The stand-in counts them ([io.silencelen.andvari.core.app.fake.FakeScript.passkeyQueue]) where the engine does,
 * refuses a yes given before another was made, and keeps them where the engine keeps them.
 */
class QueuedPasskeysAccountEndsTest {
    private val o = "https://h.example"
    private val u = "0d0d0d0d-0000-4000-8000-000000000001"
    private val label = InstanceLabel("Home", o, ServerKind.PRIVATE_SERVER, false)
    private var made = 0

    @Test fun theDeletionsQuestionSaysItsPasskeysLastOfItsLines() {
        fun screen(n: Int?, caught: Int? = 0, unsent: Int? = 0) = DeletionScreen("a@example.com", null, false, false, unsent, 0, o, u, caught, queuedPasskeys = n)
        assertNull(screen(0).passkeysLine, "none waits: no line")
        assertTrue(screen(0).countLinesAndCaught.isEmpty(), "nothing goes: no line at all")
        assertEquals("DELETION_PASSKEYS_LOST_ONE", screen(1).passkeysLine?.key?.name)
        assertEquals("DELETION_PASSKEYS_LOST_MANY", screen(3).passkeysLine?.key?.name)
        assertEquals("DELETION_PASSKEYS_UNKNOWN", screen(null).passkeysLine?.key?.name)
        assertEquals(listOf("DELETION_PASSKEYS_LOST_ONE"), screen(1).countLinesAndCaught.map { it.key.name }, "alone where nothing else goes")
        assertEquals(listOf("DELETION_PASSKEYS_LOST_ONE"), screen(1).countLinesWith(0).map { it.key.name }, "and so with a host's own caught count")
        val all = screen(3, caught = 2, unsent = 2)
        assertEquals(
            listOf("DELETION_UNSENT", "DELETION_COUNTS_CLOSE", assertNotNull(all.caughtLine).key.name, "DELETION_PASSKEYS_LOST_MANY"),
            all.countLinesAndCaught.map { it.key.name },
            "the passkeys' line comes last, after the caught logins'",
        )
    }

    @Test fun theForgettingAfterAnUnansweredDeletionNeverSaysAllSyncedWhilePasskeysWaitAndSaysTheyStay() {
        fun check(n: Int?, unsent: Int? = 0, held: Int? = 0) = ForgetUnknownDeletion("a@example.com", label, o, u, unsent, false, held, 0, queuedPasskeys = n)
        assertNull(check(0).passkeysLine, "none waits: no line")
        assertEquals("DELETION_UNKNOWN_FORGET_ALL_SENT", check(0).unsentLineWith(0)?.key?.name, "none waits: the line as before")
        assertEquals("DELETION_UNKNOWN_FORGET_ALL_SENT_KEPT", check(0, held = 1).unsentLineWith(0)?.key?.name, "and its twin for kept vaults")
        assertEquals("DELETION_UNKNOWN_FORGET_PASSKEYS_KEPT_ONE", check(1).passkeysLine?.key?.name)
        assertEquals("DELETION_UNKNOWN_FORGET_PASSKEYS_KEPT_MANY", check(2).passkeysLine?.key?.name)
        assertEquals("DELETION_UNKNOWN_FORGET_PASSKEYS_UNKNOWN", check(null).passkeysLine?.key?.name)
        for (n in listOf(1, 2, null)) {
            assertNull(check(n).unsentLineWith(0), "$n waiting: never that every change has synced")
            assertNull(check(n, held = 1).unsentLineWith(0), "$n waiting: nor its twin for kept vaults")
            assertEquals("DELETION_UNKNOWN_FORGET_UNSENT", check(n, unsent = 3).unsentLineWith(0)?.key?.name, "$n waiting: a count of changes still stands")
        }
    }

    @Test fun theHeldOperatorAccountsRemovalNeverSaysAllSyncedWhilePasskeysWaitAndSaysTheyStay() {
        fun card(n: Int?, held: Int? = 1) = HeldOperatorAccount("a@example.com", label, 0, false, held, o, u, 0, queuedPasskeys = n)
        assertNull(card(0).passkeysLine, "none waits: no line")
        assertEquals("OPERATOR_HELD_REMOVE_ALL_SENT_KEPT", card(0).removeLineWith(0).key.name, "none waits: the line as before")
        assertEquals("OPERATOR_HELD_PASSKEYS_KEPT_ONE", card(1).passkeysLine?.key?.name)
        assertEquals("OPERATOR_HELD_PASSKEYS_KEPT_MANY", card(4).passkeysLine?.key?.name)
        assertEquals("OPERATOR_HELD_PASSKEYS_UNKNOWN", card(null).passkeysLine?.key?.name)
        for (n in listOf(1, 4, null)) {
            assertEquals("OPERATOR_HELD_REMOVE_DELETES_COPY", card(n).removeLineWith(0).key.name, "$n waiting: never that every change has synced")
            assertEquals(card(0, held = 0).removeLineWith(0).key, card(n, held = 0).removeLineWith(0).key, "$n waiting, no kept vaults: the line as before")
        }
    }

    /** [f] with a store for the passkeys autofill makes. */
    private fun withStore(f: FakeAppApi): FakeAppApi = f.also { it.script.passkeyQueue = InMemorySaveQueue() }

    /** A passkey made for [userId] at [origin], filed as the extension files one (its outside; the seal is never opened). */
    private fun FakeAppApi.makePasskey(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertTrue(script.passkeyQueue.add("p-${made++}", bytes), "rig: the passkey waits")
    }

    private fun FakeAppApi.card(): HeldOperatorAccount =
        assertNotNull(assertIs<EntryScreen.FirstRun>(snapshot.entry, "on ${snapshot.entry}").heldAsOperator, "rig: the account is held")

    @Test fun theStandInsDeletionQuestionCountsThePasskeysAndRefusesAYesGivenBeforeAnotherWasMade() {
        val app = withStore(FakeScenes.at(FakeScene.VAULTS))
        val signedIn = assertNotNull(app.signOutCheck(), "rig: signed in")
        assertEquals(PlainResult.DONE, await { app.settings.openDeletion() }, "rig: the question opens")
        val screen = assertNotNull(app.snapshot.account?.deletion, "rig: the question is on show")
        assertEquals(0, screen.queuedPasskeys)
        app.makePasskey(signedIn.origin, signedIn.userId)
        assertEquals(DeletionResult.STALE, await { app.settings.deleteAccount(screen, "nobody@example.com", "", null) }, "the yes did not count the passkey: refused")
        val again = assertNotNull(app.snapshot.account?.deletion, "the question is put again")
        assertNotSame(screen, again)
        assertEquals(1, again.queuedPasskeys)
        assertEquals("DELETION_PASSKEYS_LOST_ONE", again.countLinesAndCaught.last().key.name, "its line comes last")
        assertEquals(DeletionResult.EMAIL_MISMATCH, await { app.settings.deleteAccount(again, "nobody@example.com", "", null) }, "the yes to that question goes past the count")
        assertEquals(1, app.script.passkeyQueue.entries().size, "the passkey still waits")
    }

    @Test fun theStandInsForgettingAfterAnUnansweredDeletionCountsThePasskeysAndKeepsThem() {
        val app = withStore(FakeScenes.at(FakeScene.VAULTS)).also { it.script.deletionOutcomeUnknown = true }
        val check = assertNotNull(app.forgetAfterUnknownDeletionCheck(), "rig: the offer to forget the account stands")
        app.makePasskey(check.origin, check.userId)
        assertEquals(PlainResult.STALE, await { app.forgetAfterUnknownDeletion(check) }, "the yes did not count the passkey: refused")
        val again = assertNotNull(app.forgetAfterUnknownDeletionCheck(), "nothing forgotten: the offer stands")
        assertNotSame(check, again)
        assertEquals(1, again.queuedPasskeys)
        assertEquals("DELETION_UNKNOWN_FORGET_PASSKEYS_KEPT_ONE", again.passkeysLine?.key?.name)
        assertEquals(PlainResult.DONE, await { app.forgetAfterUnknownDeletion(again) })
        assertEquals(1, app.script.passkeyQueue.entries().size, "the forgetting keeps it")
    }

    @Test fun theStandInsHeldOperatorCardCountsThePasskeysAndKeepsThem() {
        val app = withStore(FakeScenes.at(FakeScene.VAULTS))
        val signedIn = assertNotNull(app.signOutCheck(), "rig: signed in")
        app.script.handoverMadeThisAccountTheOperator()
        val card = app.card()
        app.makePasskey(signedIn.origin, signedIn.userId)
        assertEquals(PlainResult.STALE, await { app.entry.removeHeldOperatorAccount(card) }, "the yes did not count the passkey: refused")
        assertNotNull(app.script.heldAsOperator, "nothing removed")
        val again = app.card()
        assertNotSame(card, again, "the first screen shows the card counted again")
        assertEquals(1, again.queuedPasskeys)
        assertEquals("OPERATOR_HELD_PASSKEYS_KEPT_ONE", again.passkeysLine?.key?.name)
        assertEquals(PlainResult.DONE, await { app.entry.removeHeldOperatorAccount(again) })
        assertEquals(1, app.script.passkeyQueue.entries().size, "the removal keeps it")
    }
}
