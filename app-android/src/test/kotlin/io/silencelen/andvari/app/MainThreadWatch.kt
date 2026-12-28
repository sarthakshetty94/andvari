package io.silencelen.andvari.app

import android.app.Application
import android.os.Looper
import androidx.compose.ui.platform.AndroidUiDispatcher
import org.robolectric.TestLifecycleApplication
import org.robolectric.res.android.NativeObjRegistry
import org.robolectric.res.android.Registries
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.lang.reflect.Method
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.ContinuationInterceptor

/**
 * The Application of every Robolectric test in this module (named in src/test/resources/robolectric.properties), which
 * puts each test under [MainThreadWatch]. Robolectric calls [beforeTest] once it has made the Application, and
 * [afterTest] after the test's own @After methods and its own tearDownApplication (DefaultTestLifecycle,
 * RobolectricTestRunner.afterTest). An error thrown from [afterTest] fails the test; a test that failed already keeps
 * its own failure first, with this one added to it as suppressed (SandboxTestRunner).
 *
 * [beforeTest] also sees to it that Compose can draw in the test, whatever an earlier one left ([composeCanDrawIn]).
 */
class WatchedTestApplication : Application(), TestLifecycleApplication {
    override fun beforeTest(method: Method) {
        MainThreadWatch.begin()
        composeCanDrawIn("${method.declaringClass.simpleName}.${method.name}")
    }

    override fun prepareTest(test: Any) = Unit

    override fun afterTest(method: Method) {
        itsThemesGo()
        MainThreadWatch.end("${method.declaringClass.simpleName}.${method.name}")
    }

    /**
     * The themes that the test's screens made go with it. Robolectric would keep them until the process ends, and by the end
     * of a whole run they took up a good part of its memory. Only the list is emptied: its numbering goes on, so no later
     * theme gets the number of an earlier one.
     */
    private fun itsThemesGo() {
        val themes = Registries.NATIVE_THEME9_REGISTRY
        val held = NativeObjRegistry::class.java.getDeclaredField("nativeObjToIdMap").apply { isAccessible = true }
        synchronized(themes) { (held.get(themes) as MutableMap<*, *>).clear() }
    }
}

/**
 * Compose draws every change through one dispatcher, the same one for all the tests of a process. A test can end while that
 * dispatcher waits for its turn on the main thread, or for a frame. The runner empties the main thread between two tests, so
 * neither ever comes, and the dispatcher doesn't ask again: in every later test a screen would be drawn once, and none of its
 * changes would.
 *
 * So before [test] begins, the dispatcher does the work that it was given. It can't be dropped: some of it is Compose's own, and
 * tells every later screen what changed. The frames that screens of earlier tests still wait for are forgotten.
 *
 * If that work dies, [test] fails, with a message that names it. If it never ends, [endsInTime] says so. Where an update of
 * Compose has taken one of the fields below away, this throws.
 */
internal fun composeCanDrawIn(test: String) {
    val dispatcher = AndroidUiDispatcher.Main[ContinuationInterceptor] as AndroidUiDispatcher
    fun field(name: String) = AndroidUiDispatcher::class.java.getDeclaredField(name).apply { isAccessible = true }
    val waitsForAFrame = field("scheduledFrameDispatch")
    if (!field("scheduledTrampolineDispatch").getBoolean(dispatcher) && !waitsForAFrame.getBoolean(dispatcher)) return
    endsInTime(test) { (field("dispatchCallback").get(dispatcher) as Runnable).run() }
    synchronized(field("lock").get(dispatcher)) {
        (field("toRunOnFrame").get(dispatcher) as MutableList<*>).clear()
        waitsForAFrame.setBoolean(dispatcher, false)
    }
    val deaths = MainThreadWatch.takeDeaths()
    if (deaths.isEmpty()) return
    throw AssertionError("$test can't begin: work that an earlier test left on the main thread died: ${deaths.joinToString("; ")}", deaths.first())
}

/**
 * Does [work] on the main thread, before [test] begins. Work there can't be stopped from outside. So where it hasn't ended after
 * [limitMs], this process ends and says why, with [test]'s name.
 */
internal fun endsInTime(test: String, limitMs: Long = 60_000L, itNeverEnds: (String) -> Unit = ::theProcessEnds, work: () -> Unit) {
    val mainThread = Thread.currentThread()
    val ended = CountDownLatch(1)
    thread(isDaemon = true, name = "the start of $test") {
        if (ended.await(limitMs, TimeUnit.MILLISECONDS)) return@thread
        itNeverEnds("$test can't begin: work that an earlier test left on the main thread hasn't ended after $limitMs ms. It stands at:\n" +
            mainThread.stackTrace.joinToString("\n"))
    }
    try {
        work()
    } finally {
        ended.countDown()
    }
}

/** The run goes red, with [why] on the process's own error output: what a test prints would be lost with the process. */
private fun theProcessEnds(why: String) {
    FileOutputStream(FileDescriptor.err).write("$why\n".toByteArray())
    Runtime.getRuntime().halt(1)
}

/**
 * Watches the main thread for the length of one test. On a phone an exception that reaches the main thread's
 * uncaught-exception handler kills the app: a coroutine's death on the main dispatcher, a Compose effect's death. This
 * runner only prints it. So [begin] sets the main thread's own handler to one that records each such exception, and
 * [end] puts back the handler it found and fails the test with every exception still recorded, the first as the cause.
 *
 * A test that makes a death on purpose takes it with [takeDeaths] before it ends. A test that sets the main thread's
 * handler itself gets every death while its own handler is set (the handler set last answers, as on a phone); when it
 * puts back the handler it found, this watch's handler is back in place.
 */
object MainThreadWatch {
    private val deaths = ArrayList<Throwable>()
    private var watched: Thread? = null
    private var found: Thread.UncaughtExceptionHandler? = null
    private val record = Thread.UncaughtExceptionHandler { _, e -> synchronized(deaths) { deaths += e } }

    /** True while a test is watched and the main thread's handler is this watch's own. */
    val watching: Boolean get() = watched?.uncaughtExceptionHandler === record

    fun begin() {
        val main = Looper.getMainLooper().thread
        synchronized(deaths) { deaths.clear() }
        watched = main
        // A thread with no handler of its own answers with its group; that one is put back as no handler at all.
        found = main.uncaughtExceptionHandler.takeUnless { it === main.threadGroup }
        main.uncaughtExceptionHandler = record
    }

    /** Every death recorded so far in this test, taken: the watch no longer counts them. */
    fun takeDeaths(): List<Throwable> = synchronized(deaths) { deaths.toList().also { deaths.clear() } }

    fun end(test: String) {
        val main = watched ?: return
        watched = null
        main.uncaughtExceptionHandler = found
        found = null
        val left = takeDeaths()
        if (left.isEmpty()) return
        val error = AssertionError(
            "$test: ${left.size} uncaught exception(s) reached the main thread (on a phone, each kills the app): " +
                left.joinToString("; ") { "${it.javaClass.name}: ${it.message}" },
            left.first(),
        )
        left.drop(1).forEach { error.addSuppressed(it) }
        throw error
    }
}
