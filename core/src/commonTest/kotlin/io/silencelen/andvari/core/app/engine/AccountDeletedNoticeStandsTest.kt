package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.await
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The notice of a deletion a start finished, said with the lock screen where another account is kept here, stands
 * through an unlock and at the next lock until the person closes it, and the kept account's sign-out hands it to the
 * first screen. The stand-in's deletion takes the account's waiting passkeys, and its notice says where some may be
 * left. Calls only what the tree had before the Close was added.
 */
class AccountDeletedNoticeStandsTest {
    private val crypto = createCryptoProvider()
    private val label = InstanceLabel("h.example", "https://h.example", ServerKind.PRIVATE_SERVER, selfNamed = true)

    /** Signed up, then locked, with the notice on the lock screen as a start that finished a deletion puts it there. */
    private suspend fun lockedWithTheNotice(): Pair<Env, AccountDeletedNotice> {
        val e = RestoredStopRig.env(crypto)
        e.signUp()
        e.app.lock()
        val notice = AccountDeletedNotice("bo@example.com", label, serverForgotten = false, lateCaughtLogins = 2)
        e.app.deletedAtStart = notice
        e.app.publish()
        assertSame(notice, assertNotNull(e.app.snapshot.locked, "rig: locked").accountDeleted, "rig: the lock screen says the notice")
        return e to notice
    }

    @Test fun theNoticeStandsThroughAnUnlockAndAtTheNextLock() = runBlocking<Unit> {
        val (e, notice) = lockedWithTheNotice()
        e.unlock()
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "rig: unlocked")
        e.app.lock()
        assertSame(notice, assertNotNull(e.app.snapshot.locked, "locked again").accountDeleted, "the next lock screen says it again")
        e.unlock()
        e.app.lock()
        assertSame(notice, e.app.snapshot.locked?.accountDeleted, "and the one after that, while it is not closed")
    }

    @Test fun theKeptAccountsSignOutHandsTheNoticeToTheFirstScreen() = runBlocking<Unit> {
        val (e, notice) = lockedWithTheNotice()
        val check = assertNotNull(e.app.signOutCheck(), "rig: signed in")
        assertEquals(PlainResult.DONE, if (check.needsConfirmation) e.app.signOutConfirmed(check) else e.app.signOut(), "rig: signed out")
        val first = assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "on ${e.app.snapshot.entry}")
        assertSame(notice, first.accountDeleted, "the first screen says it")
        e.app.entry.dismissAccountDeletedNotice(first)
        assertNull(assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry).accountDeleted, "dismissed there, it goes")
        assertNull(e.app.deletedAtStart, "and nothing keeps it for a later lock screen")
    }

    /** A passkey store whose removals do nothing: every entry stays. */
    private class Keeping(val inner: InMemorySaveQueue = InMemorySaveQueue()) : SaveQueueStore by inner {
        override fun remove(id: String) {}
    }

    private var made = 0

    /** A passkey made for [userId] at [origin], filed as the extension files one (its outside; the seal is never opened). */
    private fun SaveQueueStore.plant(origin: String, userId: String) {
        val bytes = """{"v":${PasskeyQueue.VERSION},"origin":"${OriginCanon.canonicalOrigin(origin)}","userId":"$userId","sealed":"AAAA"}""".encodeToByteArray()
        assertTrue(add("p-${made++}", bytes), "rig: the passkey waits")
    }

    /** The stand-in on its deletion's question, the account's own passkey and another account's waiting in [store]. */
    private fun deletionOver(store: SaveQueueStore): FakeAppApi {
        val app = FakeScenes.at(FakeScene.DELETION).also { it.script.passkeyQueue = store }
        val (server, me) = assertNotNull(app.storedSession, "rig: signed in")
        store.plant(server.origin, me.userId)
        store.plant(server.origin, "0d0d0d0d-0000-4000-8000-000000000009")
        app.script.changed()
        return app
    }

    /** The yes to the question on show, with the account's own address, password and code: the notice it says. */
    private fun FakeAppApi.deleteNow(): AccountDeletedNotice {
        val me = assertNotNull(storedSession, "rig: signed in").second
        val screen = assertNotNull(snapshot.account?.deletion, "rig: the question is on show")
        assertEquals(1, screen.queuedPasskeys, "rig: the question counts the account's own passkey only")
        assertEquals(DeletionResult.DONE, await { settings.deleteAccount(screen, screen.email, me.password, me.twoStepCode) })
        return assertNotNull(assertIs<EntryScreen.FirstRun>(snapshot.entry, "on ${snapshot.entry}").accountDeleted, "the deletion is said")
    }

    @Test fun theStandInsDeletionTakesTheAccountsWaitingPasskeysOnly() {
        val store = InMemorySaveQueue()
        val notice = deletionOver(store).deleteNow()
        assertEquals(1, store.entries().size, "the account's passkey went, another account's stays")
        assertNull(notice.passkeysLine, "every one of the account's went: no line")
    }

    @Test fun theStandInsNoticeSaysPasskeysMayBeLeftWhereOneStays() {
        val store = Keeping()
        val notice = deletionOver(store).deleteNow()
        assertEquals(2, store.inner.entries().size, "rig: the store kept both")
        assertEquals(CopyKey.ACCOUNT_DELETED_PASSKEYS_MAYBE_LEFT, notice.passkeysLine?.key, "one of the account's stays: the notice says some may be left")
    }
}
