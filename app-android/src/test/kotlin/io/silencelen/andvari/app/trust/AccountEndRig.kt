package io.silencelen.andvari.app.trust

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.OriginCanon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What the tests of an account's end on this phone share: the shared code's stand-in as this phone sees it, the logins
 * autofill caught, and a page drawn over them.
 */
internal object AccountEndRig {
    /** The stand-in at [scene], on this platform. */
    fun api(scene: FakeScene): FakeAppApi = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)

    /** The phone's model over [api], told its state now. */
    fun model(api: FakeAppApi): TrustModel =
        TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }

    /** A login saved while the server does not answer: one change waits on this phone, not sent. */
    fun changeNotSent(api: FakeAppApi) {
        val c = assertNotNull(api.fakeContent, "rig: the vault is open")
        c.setOffline(true)
        val saved = runBlocking { c.saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), null) }
        assertEquals(ActionResult.Ok, saved, "rig: the change is kept here")
    }

    /**
     * The phone's one save queue ([TrustSeam.saveQueue]), where autofill files the logins it catches while the vault is
     * locked. The screens count from it, and so do the stand-in's checks from here on, as the engine's do.
     */
    class Caught(private val api: FakeAppApi) {
        private val app: Context = RuntimeEnvironment.getApplication()
        private var filed = 0

        init {
            forgetTheQueue()
            val queue = TrustSeam.saveQueue(app)
            assertEquals(0, queue.entries().size, "rig: nothing waits yet")
            api.script.caughtQueue = queue
        }

        /**
         * Autofill caught one more login, for the account kept here or for [account] at [server]: an entry as it files one,
         * with the account and its server named outside the seal. What is sealed is nothing here: a count reads the outside
         * only.
         */
        fun one(account: String? = null, server: String = api.script.publicInstance.origin) {
            val whose = account ?: assertNotNull(api.script.publicInstance.accounts[FakeScenes.EMAIL], "rig: the account is at the public server").userId
            val at = OriginCanon.canonicalOrigin(server)
            val entry = """{"v":${SaveQueue.VERSION},"origin":"$at","userId":"$whose","sealed":"AAAA"}"""
            assertTrue(TrustSeam.saveQueue(app).add("caught-${filed++}", entry.encodeToByteArray()), "rig: the login waits in the queue")
        }

        /** From now on the queue cannot be listed: a file stands where its folder of entries should be. */
        fun cannotBeListed() {
            val folder = File(app.noBackupFilesDir, "ovh/save-queue")
            assertTrue(folder.isDirectory || folder.mkdirs(), "rig: the queue's folder")
            val entries = File(folder, "entries")
            assertFalse(entries.exists(), "rig: nothing was filed before")
            entries.writeText("not a folder")
        }

        companion object {
            /** The process keeps the first queue it opened: forgotten, the next one opens in its own case's folder. */
            fun forgetTheQueue() {
                TrustSeam::class.java.getDeclaredField("queue").apply { isAccessible = true }.set(TrustSeam, null)
            }
        }
    }

    /**
     * A screen reader that works the screen by touch is on, such as TalkBack. Called before the page is drawn, in a class
     * with [org.robolectric.annotation.GraphicsMode.Mode.NATIVE]: in the other mode Compose finds nothing of the page in view.
     */
    fun aScreenReaderIsOn() {
        val phones = shadowOf(RuntimeEnvironment.getApplication().getSystemService(AccessibilityManager::class.java))
        phones.setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        phones.setEnabled(true)
        phones.setTouchExplorationEnabled(true)
    }

    /** [Drawn] over the stand-in [api]. */
    class Page(val api: FakeAppApi, draw: @Composable (TrustModel, AppSnapshot) -> Unit) : Drawn(model(api), draw)

    /**
     * A page of the app over [m], drawn in a phone's activity (Robolectric) and following the model's snapshots as
     * the app's own pages do. Its texts are read piece by piece, the page and the window open over it (a question)
     * apart; pressed and typed into through each control's own action, and a control that is off takes no press. Every
     * press, every typing and every [act] runs the main thread's frames after it.
     */
    open class Drawn(val m: TrustModel, draw: @Composable (TrustModel, AppSnapshot) -> Unit) {
        init {
            // With the phone's own "Remove animations" on, the endless animation that a working page draws stands still, and
            // the page comes to rest.
            Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        }

        private val controller = Robolectric.buildActivity(WordsActivity::class.java).setup()
        private val activity: WordsActivity = controller.get()
        private var colors: ColorScheme? = null
        private var pxPerDp = 0f

        init {
            val words = EditorGenerateRig.LibraryWordsStandIn(activity)
            activity.setContent {
                pxPerDp = LocalDensity.current.density
                CompositionLocalProvider(LocalContext provides words) {
                    AndvariTheme {
                        colors = MaterialTheme.colorScheme
                        Surface(Modifier.fillMaxSize()) {
                            val s by m.snapshots.collectAsState()
                            LaunchedEffect(s) { m.onSnapshot(s) }
                            draw(m, s)
                        }
                    }
                }
            }
            settle()
        }

        /**
         * Runs the main thread's frames for about a second, and lays the page and the windows over it out, as the phone does
         * before it draws them: what came in meanwhile has its place and its color then.
         */
        fun settle() {
            frames(60)
            frames(4)
        }

        @OptIn(ExperimentalComposeUiApi::class)
        private fun frames(n: Int) {
            repeat(n) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            (listOf(activity.window.decorView) + windowsOverThePage()).filter { it.isLaidOut }.flatMap { roots(it) }.forEach { it.measureAndLayoutForTest() }
        }

        /** Something that happens to the app from outside the page, then the frames after it. */
        fun act(block: () -> Unit = {}) {
            block()
            m.onSnapshot(m.api.snapshot)
            settle()
        }

        fun close() {
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }

        // ---- what is drawn ----

        private fun ofThisActivity(c: Context?): Boolean {
            var at = c
            while (at != null) {
                if (at === activity) return true
                at = (at as? ContextWrapper)?.baseContext
            }
            return false
        }

        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }

        private fun nodesIn(windows: List<View>): List<SemanticsNode> =
            windows.flatMap { roots(it) }.flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }

        private fun pageNodes(): List<SemanticsNode> = nodesIn(listOf(activity.window.decorView))

        /** The windows open over the page: every window of this activity's but its own. */
        private fun windowsOverThePage(): List<View> {
            val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
            val views = global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
            return views.filterIsInstance<View>().filter { it !== activity.window.decorView && ofThisActivity(it.context) }
        }

        private fun questionNodes(): List<SemanticsNode> = nodesIn(windowsOverThePage())

        /** [text] as the lines below hold it: without the drawn break marks, trimmed. */
        private fun asRead(text: String): String = withoutBreakMarks(text).trim()

        private fun textOf(n: SemanticsNode): String? =
            asRead(n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }).takeIf { it.isNotEmpty() }

        /** The page's own lines, from the top; none of a window over it. */
        fun pageLines(): List<String> = pageNodes().mapNotNull { textOf(it) }

        /** The lines of the question open over the page, from the top; empty where none is open. */
        fun questionLines(): List<String> = questionNodes().mapNotNull { textOf(it) }

        private fun theOne(nodes: List<SemanticsNode>, text: String): SemanticsNode {
            val found = nodes.filter { textOf(it) == asRead(text) }
            assertEquals(1, found.size, "one node draws \"$text\"; drawn: ${nodes.mapNotNull { textOf(it) }}")
            return found.single()
        }

        val errorColor: Color get() = assertNotNull(colors, "rig: the theme composed").error
        val plainInk: Color get() = assertNotNull(colors, "rig: the theme composed").onSurface

        /** The color [n]'s text is laid out in; null where it draws none. */
        private fun colorOf(n: SemanticsNode): Color? {
            val laidOut = ArrayList<TextLayoutResult>()
            val read = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
            return if (read(laidOut)) laidOut.first().layoutInput.style.color else null
        }

        fun pageColor(text: String): Color = assertNotNull(colorOf(theOne(pageNodes(), text)), "\"$text\" is laid out")

        fun questionColor(text: String): Color = assertNotNull(colorOf(theOne(questionNodes(), text)), "\"$text\" is laid out")

        /** The page's lines in the error color, from the top. */
        fun redOnPage(): List<String> = pageNodes().filter { colorOf(it) == errorColor }.mapNotNull { textOf(it) }

        /** Where [text] stands on the page, in dp. */
        fun place(text: String): Rect {
            val b = theOne(pageNodes(), text).boundsInRoot
            return Rect(b.left / pxPerDp, b.top / pxPerDp, b.right / pxPerDp, b.bottom / pxPerDp)
        }

        // ---- what is pressed and typed ----

        /** The control [text] names: the nearest one around its words, or around the spinner that stands for them. */
        private fun control(nodes: List<SemanticsNode>, text: String): SemanticsNode {
            val named = nodes.filter { textOf(it) == asRead(text) || text in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            val around = named.firstNotNullOfOrNull { n -> generateSequence(n) { it.parent }.firstOrNull { SemanticsActions.OnClick in it.config } }
            return assertNotNull(around, "a control is named \"$text\"; drawn: ${nodes.mapNotNull { textOf(it) }}")
        }

        private fun actOf(control: SemanticsNode, text: String): () -> Boolean =
            assertNotNull(control.config.getOrNull(SemanticsActions.OnClick)?.action, "\"$text\" has an act of its own")

        private fun press(nodes: List<SemanticsNode>, text: String) {
            val control = control(nodes, text)
            assertFalse(SemanticsProperties.Disabled in control.config, "\"$text\" takes a press now")
            val act = actOf(control, text)
            act()
            settle()
        }

        /** Presses the page's control named [text]. */
        fun press(text: String) = press(pageNodes(), text)

        /** The page's text right under [line], which has to be [text]: for a control whose name stands on the page more than once. */
        private fun under(line: String, text: String): SemanticsNode {
            val read = pageNodes().filter { textOf(it) != null }
            val at = read.indexOfFirst { textOf(it) == asRead(line) }
            assertTrue(at >= 0, "\"$line\" is on the page: ${read.map { textOf(it) }}")
            assertEquals(asRead(text), read.getOrNull(at + 1)?.let { textOf(it) }, "\"$text\" stands right under \"$line\": ${read.map { textOf(it) }}")
            return read[at + 1]
        }

        /** Presses the page's control named [text] that stands right under [line]. */
        fun pressUnder(line: String, text: String) = press(listOf(under(line, text)), text)

        // ---- what a screen reader does ([aScreenReaderIsOn]) ----

        private fun reading() = assertNotNull(
            roots(activity.window.decorView).filterIsInstance<ViewRootForTest>().single().view.accessibilityNodeProvider, "rig: a screen reader can read the page",
        )

        /** The reader comes to stand on [node]: by a swipe, or as a finger explores the screen there. */
        private fun readerGoesTo(node: SemanticsNode, what: String) {
            assertTrue(reading().performAction(node.id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null), "rig: the reader comes to stand on $what")
            settle()
        }

        fun readerGoesTo(line: String) = readerGoesTo(theOne(pageNodes(), line), "\"$line\"")

        /** The reader comes straight to the control named [text] right under [line], and a double tap there acts on it. */
        fun readerActsUnder(line: String, text: String) {
            val control = control(listOf(under(line, text)), text)
            readerGoesTo(control, "\"$text\" under \"$line\"")
            assertTrue(reading().performAction(control.id, AccessibilityNodeInfo.ACTION_CLICK, null), "rig: \"$text\" takes a double tap")
            settle()
        }

        /** The words the reader stands on; null where it stands on nothing that has words of its own. */
        fun readerStandsOn(): String? = reading().findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)?.text?.let { asRead(it.toString()) }

        /** Presses the control named [text] of the question open over the page. */
        fun answer(text: String) = press(questionNodes(), text)

        /** Whether the page's control named [text] takes a press now. */
        fun takesAPress(text: String): Boolean = SemanticsProperties.Disabled !in control(pageNodes(), text).config

        /** The act of the page's control named [text], to call as a quick second tap does: before the next drawing. */
        fun quickTap(text: String): () -> Boolean = actOf(control(pageNodes(), text), text)

        /** Types [value] into the page's text field number [index], counted from the top. */
        fun type(index: Int, value: String) {
            val fields = pageNodes().filter { SemanticsActions.SetText in it.config }
            assertTrue(index < fields.size, "the page has a text field number $index; it draws ${fields.size}")
            val set = assertNotNull(fields[index].config.getOrNull(SemanticsActions.SetText)?.action, "the field takes text")
            set(AnnotatedString(value))
            settle()
        }
    }
}
