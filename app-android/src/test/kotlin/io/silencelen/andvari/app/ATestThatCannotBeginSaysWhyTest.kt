package io.silencelen.andvari.app

import android.os.Looper
import androidx.compose.ui.platform.AndroidUiDispatcher
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Work that an earlier test left can die or never end. The next test then says so, with its own name ([composeCanDrawIn]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class ATestThatCannotBeginSaysWhyTest {
    private val next = "TheNextTest.itsFirstCase"

    @Test
    fun workThatDiesFailsTheTestThatBegins() {
        CoroutineScope(AndroidUiDispatcher.Main).launch { error("a fault that an earlier test left") }
        val fault = assertFailsWith<AssertionError>("the fault isn't passed over") { composeCanDrawIn(next) }
        assertContains(fault.message.orEmpty(), next, message = "it names the test that can't begin")
        assertEquals("a fault that an earlier test left", fault.cause?.message, "and says what died")
        assertEquals(emptyList(), MainThreadWatch.takeDeaths(), "it's said once")
    }

    @Test
    fun workThatNeverEndsIsSaidByTheNameOfTheTestThatWaitsForIt() {
        val letsItGo = CountDownLatch(1)
        val said = ArrayList<String>()
        endsInTime(next, limitMs = 200L, itNeverEnds = { said += it; letsItGo.countDown() }) {
            assertTrue(letsItGo.await(30, TimeUnit.SECONDS), "the wait has an end")
        }
        assertContains(said.single(), next, message = "it names the test that can't begin")
        assertContains(said.single(), "workThatNeverEnds", message = "and says where the work stands")
    }

    @Test
    fun workThatEndsIsDoneOnceAndNothingIsSaid() {
        var done = 0
        val said = ArrayList<String>()
        CoroutineScope(AndroidUiDispatcher.Main).launch { done++ }
        composeCanDrawIn(next)
        assertEquals(1, done, "the work is done before the test begins")
        endsInTime(next, limitMs = 200L, itNeverEnds = { said += it }) { done++ }
        Thread.sleep(400L)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, done, "each piece of work is done once")
        assertEquals(emptyList(), said, "and the limit, once it has passed, says nothing")
    }
}
