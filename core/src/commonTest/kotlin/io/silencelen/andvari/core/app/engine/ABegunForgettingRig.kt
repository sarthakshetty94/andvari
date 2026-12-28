package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.EarlierAccountKnown
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * An account that signed out here was deleted and made again at its server. The person forgets it, and the phone refuses to
 * delete one of its records, after the address has let go of the account. So the forgetting has begun and isn't finished. What
 * this gives is its question, which is still on show; it counted nothing. This file is rig: a change to what it does needs a
 * written security review.
 */
internal suspend fun APhoneThatForgets.hasBegunToForgetAnEarlierAccount(steps: HeldWipeSteps): EarlierAccountKnown {
    steps.signUp(app)
    val record = "ovh.rmirror|${userId()}"
    signsOut()
    theAddressGetsAnotherAccount()
    state.set(record, "private|fp|1")
    val yes = forgettingTheEarlierAccount(unsent = 0)
    refuses = { it == record }
    assertIs<IllegalStateException>(runCatching { yes() }.exceptionOrNull(), "rig: the phone refused a step")
    refuses = { false }
    assertNotNull(state.get(EngineAppApi.FORGETTING_KEY), "rig: the forgetting has begun")
    assertNull(app.keeper.addressBinding(server.instance.origin, steps.alice), "rig: the address no longer names the account")
    return assertNotNull(app.snapshot.earlierAccount, "rig: the question is on show")
}
