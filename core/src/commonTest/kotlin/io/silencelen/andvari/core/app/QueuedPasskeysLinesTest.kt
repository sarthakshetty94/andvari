package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.StrictSaveQueueStore
import io.silencelen.andvari.core.client.OriginCanon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The count of waiting passkeys reads outsides only: an entry whose outside does not read is not counted, but a store
 * whose listing cannot be read is "cannot tell", never none. The sign-out's and "Forget this server"'s questions say the
 * count in their own words (one, many, cannot tell) and ask for it without counting it among what is lost, and the
 * forgetting's backup line never says that it deletes everything this device keeps for the server while passkeys wait.
 */
class QueuedPasskeysLinesTest {
    private val o = "https://h.example"
    private val former = "https://former.example"
    private val u = "0d0d0d0d-0000-4000-8000-000000000001"
    private val other = "0d0d0d0d-0000-4000-8000-000000000002"
    private var made = 0

    private fun SaveQueueStore.plant(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertTrue(add("p-${made++}", bytes), "rig: the passkey waits")
    }

    /** A store whose listing cannot be read. */
    private class Unreadable : SaveQueueStore by InMemorySaveQueue(), StrictSaveQueueStore {
        override fun entriesOrThrow(): Map<String, ByteArray> = throw IllegalStateException("the store cannot be listed now")
    }

    @Test fun theCountReadsOutsidesAndCannotTellOnlyWhereTheListingCannotBeRead() {
        val store = InMemorySaveQueue()
        assertEquals(0, QueuedPasskeysCount.waiting(store, o, u), "an empty store: none")
        store.plant(o, u)
        store.plant(o, other)
        store.plant("https://elsewhere.example", u)
        store.plant(former, u)
        assertTrue(store.add("p-broken", "not an entry".encodeToByteArray()), "rig: an entry whose outside does not read")
        assertEquals(1, QueuedPasskeysCount.waiting(store, o, u), "the account's own at its server; the broken one is not counted")
        assertEquals(2, QueuedPasskeysCount.waiting(store, o, u, formerOrigins = listOf(former)), "and at a former address")
        assertEquals(2, QueuedPasskeysCount.waiting(store, o, null, everyAccount = true), "every account's at the server")
        assertNull(QueuedPasskeysCount.waiting(store, o, null), "entries, and no account named: cannot tell")
        assertNull(QueuedPasskeysCount.waiting(Unreadable(), o, u), "a listing that cannot be read: cannot tell, never none")
        assertEquals(0, QueuedPasskeysCount.waiting(SaveQueueStore.None, o, u), "a host with no such store: none")
    }

    @Test fun theSignOutAsksWherePasskeysWaitInOneStepAndSaysTheyStay() {
        fun check(n: Int?) = SignOutCheck(0, false, o, u, queuedPasskeys = n)
        assertNull(check(0).passkeysLine, "none waits: no line")
        assertFalse(check(0).needsConfirmation, "none waits: nothing to ask")
        assertEquals("SIGN_OUT_PASSKEYS_KEPT_ONE", check(1).passkeysLine?.key?.name)
        assertEquals("SIGN_OUT_PASSKEYS_KEPT_MANY", check(3).passkeysLine?.key?.name)
        assertEquals("SIGN_OUT_PASSKEYS_UNKNOWN", check(null).passkeysLine?.key?.name)
        for (n in listOf(1, 3, null)) {
            assertTrue(check(n).needsConfirmation, "$n waiting: the sign-out asks")
            assertFalse(check(n).losesMoreThanCaughtLogins, "$n waiting: still one step, as for caught logins")
        }
    }

    @Test fun forgetThisServerAsksWherePasskeysWaitAndItsBackupLineNeverSaysItDeletesEverything() {
        fun check(n: Int?, unsent: Int? = 0, keptOpen: Boolean = false) = ForgetServerCheck(o, false, unsent, false, keptOpen = keptOpen, queuedPasskeys = n)
        assertNull(check(0).passkeysLine, "none waits: no line")
        assertFalse(check(0).needsConfirmation, "none waits: nothing to ask")
        assertEquals("FORGET_PASSKEYS_KEPT_ONE", check(1).passkeysLine?.key?.name)
        assertEquals("FORGET_PASSKEYS_KEPT_MANY", check(2).passkeysLine?.key?.name)
        assertEquals("FORGET_PASSKEYS_UNKNOWN", check(null).passkeysLine?.key?.name)
        for (n in listOf(1, 2, null)) {
            assertTrue(check(n).needsConfirmation, "$n waiting: the forgetting asks")
            assertTrue(check(n).needsConfirmation(0), "$n waiting: and so does the question that shows a caught count")
            assertEquals(
                "FORGET_UNSENT_KEEP_BACKUP_PASSKEYS", check(n, unsent = 2, keptOpen = true).restoredLine?.key?.name,
                "$n waiting: the backup line in its form for them",
            )
        }
        assertEquals("FORGET_UNSENT_KEEP_BACKUP", check(0, unsent = 2, keptOpen = true).restoredLine?.key?.name, "none waits: the line as before")
    }
}
