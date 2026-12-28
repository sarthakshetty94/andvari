package io.silencelen.andvari.core.client.session

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.onboard.KnownDevices
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.onboard.Registration
import io.silencelen.andvari.core.client.onboard.RegistrationAuth
import io.silencelen.andvari.core.client.onboard.RegistrationForm
import io.silencelen.andvari.core.client.onboard.SignupVerify
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** A device on which an account was made just now, with quick unlock on. Its [clocks] move by hand. */
internal class QuickUnlockDevice private constructor(val clocks: TestClocks, val quick: QuickUnlockKeeper, private val policy: suspend () -> Unit) {
    /** Whether quick unlock can be used now. The server's policy is read first, since only a recent one counts. */
    suspend fun usable(): Boolean {
        policy()
        return quick.status().usable
    }

    companion object {
        /** [records] are what the device keeps, and [clocks] what it goes by. */
        suspend fun make(records: DeviceState = MemoryDeviceState(), clocks: TestClocks = TestClocks()): QuickUnlockDevice {
            val crypto = createCryptoProvider()
            val server = FakeInstance(crypto)
            val secure = MemoryDeviceState()
            val trust = server.pinnedTrust(records)
            val keeper = SessionKeeper(BearerTransport(mapOf(server.origin to server)), secure, records, trust, crypto)
            val policies = KeptPolicies(records)
            val quick = QuickUnlockKeeper(keeper, TestKeyWrap(), secure, records, trust, policies, clocks, crypto)
            val o = WireOnboarding(
                server.origin, keeper.clientFor(server.origin), trust, KnownDevices(records, crypto), keeper, crypto, records, "android", "Pixel",
                { server.now }, knownIdentity = keeper::knownIdentity, work = Dispatchers.Unconfined,
            )
            o.signupStart("alice@example.com", true)
            val t = assertIs<SignupVerify.Ticket>(o.signupVerify("alice@example.com", "482915"), "bed: the code")
            val form = RegistrationForm("alice@example.com", "Alice", "correct horse Battery 9 staple".toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android")
            assertIs<Registration.Registered>(o.register(RegistrationAuth.Ticket(t), form), "bed: the account")
            val d = QuickUnlockDevice(clocks, quick) { assertNotNull(policies.fetch(keeper.clientFor(server.origin), clocks.wall), "bed: the policy") }
            d.usable()
            assertEquals(QuickEnrolOutcome.ENROLLED, quick.enrol(), "bed: quick unlock is on")
            return d
        }
    }
}
