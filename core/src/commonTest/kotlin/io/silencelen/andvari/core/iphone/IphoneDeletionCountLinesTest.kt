package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Delete account's page shows every line the engine has on what goes from this phone, in its order. */
class IphoneDeletionCountLinesTest {
    /**
     * Changes not sent and vaults kept under Recently removed (null: this phone can't tell, and the page says so), and
     * logins that autofill caught.
     */
    @Test
    fun everyLineOnWhatGoesIsOnThePage() {
        val q = EndQuestions.deleteTheAccount
        for ((unsent, kept, caught) in listOf<Triple<Int?, Int?, Int>>(Triple(2, 1, 1), Triple(null, 0, 0), Triple(0, null, 0), Triple(null, null, 0))) {
            val what = "not sent: $unsent, kept: $kept, caught: $caught"
            val b = q.bed()
            b.engine.script.deletionTakes(unsent, kept)
            b.holds(LeftByAutofill.LOGINS, caught)
            q.ask(b)
            val lines = assertNotNull(b.engine.snapshot.account?.deletion, "the bed: the page").countLinesAndCaught
            assertTrue(lines.isNotEmpty(), "$what: something is said")
            assertEquals(lines.map { IphoneText.of(it).shown() }, q.said(b), what)
            b.crashes.none()
        }
    }
}
