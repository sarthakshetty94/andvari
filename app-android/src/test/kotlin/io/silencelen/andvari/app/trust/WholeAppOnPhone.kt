package io.silencelen.andvari.app.trust

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.ActionMode
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.silencelen.andvari.R
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.core.app.AppApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The whole app on a phone, over [api]: its frame, the page on show, and the dialogs and menus over it. The app's own
 * clock stands until a test moves it. A finger, a screen reader, Back, and leaving the app and coming back act as on a
 * phone. After each of them the frames run and every window is laid out, so by then a press knows where it stands.
 */
internal class WholeAppOnPhone private constructor(private val api: AppApi, saved: Bundle?, firstFrameTakes: Long, thePhoneHasItAfter: Long) {
    /**
     * The app takes [firstFrameTakes] milliseconds until it draws its page for the first time, and the phone has that frame
     * another [thePhoneHasItAfter] milliseconds later ([itsFrameTakes]).
     */
    constructor(api: AppApi, firstFrameTakes: Long = 0L, thePhoneHasItAfter: Long = 0L) : this(api, null, firstFrameTakes, thePhoneHasItAfter)

    private val clock = LongArray(1)
    private val model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { clock[0] }).also { it.onSnapshot(api.snapshot) }
    private val controller: ActivityController<WordsActivity>
    private val activity: WordsActivity get() = controller.get()

    /** The press that the finger on the screen landed on, and the phone's own time then. */
    private var finger: Press? = null
    private var landedAt = 0L

    /**
     * The scale at which the phone draws the app's windows. A phone can draw them smaller than they are, as in a window
     * that floats.
     */
    var drawnAt = 1f

    init {
        // Each animation ends as it starts, so that the main thread comes to rest.
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        controller = Robolectric.buildActivity(WordsActivity::class.java).run { if (saved == null) setup() else setup(saved) }.also { opened += it }
        drawTheApp(firstFrameTakes, thePhoneHasItAfter)
    }

    private fun drawTheApp(frameTakes: Long = 0L, thePhoneHasItAfter: Long = 0L) {
        val words = Words(activity)
        itsFrameTakes(frameTakes, thePhoneHasItAfter) {
            activity.setContent(withoutEndlessWork(activity)) {
                CompositionLocalProvider(LocalContext provides words) { AndvariTheme { TrustApp(model) } }
            }
        }
        assertEquals(1, windows, "bed: the app is drawn, and nothing stands over its page")
    }

    /**
     * [starts] has the app draw its page, and the app takes [ms] milliseconds until it does. They pass after the page is laid
     * out and before it is drawn, all in the same frame. The phone has that frame another [thePhoneHasItAfter] milliseconds
     * later.
     */
    private fun itsFrameTakes(ms: Long, thePhoneHasItAfter: Long = 0L, starts: () -> Unit) {
        val page = activity.window.decorView
        var asked: List<Runnable>? = null
        val takes = ViewTreeObserver.OnPreDrawListener {
            if (asked == null) {
                later(ms)
                asked = drawsTheFrameOf(page)
            }
            true
        }
        page.viewTreeObserver.addOnPreDrawListener(takes)
        starts()
        settle()
        page.viewTreeObserver.removeOnPreDrawListener(takes)
        val runs = assertNotNull(asked, "bed: the app laid its page out, to draw it")
        later(thePhoneHasItAfter)
        runs.forEach { it.run() }
    }

    /**
     * What a phone does with a frame of [window] once it's laid out: it takes up what the app asked to run as soon as the
     * phone has that frame, then tells the app that the drawing starts. Robolectric draws nothing and does neither, so the
     * rig does. The caller runs what the app asked for, at the moment that the phone has the frame.
     */
    private fun drawsTheFrameOf(window: View): List<Runnable> {
        val takesUp = ViewTreeObserver::class.java.getDeclaredMethod("captureFrameCommitCallbacks").apply { isAccessible = true }
        val asked = (takesUp.invoke(window.viewTreeObserver) as List<*>?).orEmpty().map { it as Runnable }
        window.viewTreeObserver.dispatchOnDraw()
        return asked
    }

    /** A press as it was drawn when it was asked for: its window, its place there, and what a screen reader calls. */
    class Press(val window: ViewRootForTest, node: SemanticsNode) {
        // Read at once: a node tells its place anew each time it is asked.
        val bounds: Rect = node.boundsInRoot
        val middle: Offset = bounds.center
        val action: (() -> Boolean)? = node.config.getOrNull(SemanticsActions.OnClick)?.action
    }

    /** How many windows of the app stand: one for its page, and one for each dialog or menu over it. */
    val windows: Int get() = drawings().size

    // ---- the time ----

    /** [ms] milliseconds go by on the app's clock. Nothing is drawn meanwhile. */
    fun later(ms: Long) {
        clock[0] += ms
    }

    /** [n] seconds go by on the app's clock, each with the app's own tick. Nothing is drawn meanwhile. */
    fun seconds(n: Int) = repeat(n) {
        later(1_000)
        model.tick()
    }

    /**
     * Lets the frames run, then lays every window out and draws it, as the phone does: a press learns there that it moved.
     * All of it twice, for what the layout itself changes. The phone has each of these frames at once.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    fun settle() = repeat(2) {
        repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        drawings().filter { it.view.isLaidOut }.forEach { it.measureAndLayoutForTest() }
        drawings().forEach { window -> drawsTheFrameOf(window.view).forEach { it.run() } }
    }

    // ---- what is drawn ----

    /** Every text drawn now, in every window. */
    fun texts(): List<String> = drawings().flatMap { nodes(it) }.mapNotNull { textOf(it) }

    fun draws(line: String): Boolean = plain(line) in texts()

    /** The presses that read [label], in every window, from the top down. */
    fun presses(label: String): List<Press> = drawings().flatMap { window ->
        nodes(window).filter { textOf(it) == label }.mapNotNull { words ->
            generateSequence(words) { it.parent }.firstOrNull { SemanticsActions.OnClick in it.config }?.let { Press(window, it) }
        }
    }.sortedBy { it.middle.y }

    /** The one press that reads [label]. */
    fun press(label: String): Press {
        val found = presses(label)
        assertEquals(1, found.size, "bed: one press reads \"$label\"; drawn: ${texts()}")
        return found.single()
    }

    /** The press that reads [label] beside [line], or next under it. */
    fun pressOf(line: String, label: String): Press {
        val drawn = drawings().flatMap { nodes(it) }.firstOrNull { textOf(it) == plain(line) }
        val top = assertNotNull(drawn, "bed: \"$line\" is drawn; drawn: ${texts()}").boundsInRoot.top
        return assertNotNull(presses(label).firstOrNull { it.bounds.bottom > top }, "bed: \"$label\" stands with \"$line\"; drawn: ${texts()}")
    }

    /** The one press that reads [label] in the dialog over the page. */
    fun pressInTheDialog(label: String): Press {
        overThePage()
        val dialog = drawings().last()
        val found = presses(label).filter { it.window === dialog }
        assertEquals(1, found.size, "bed: one press in the dialog reads \"$label\"; drawn: ${texts()}")
        return found.single()
    }

    // ---- the person ----

    /** A finger lands on the middle of [press]. */
    fun lands(press: Press) {
        finger = press
        landedAt = SystemClock.uptimeMillis()
        touch(press.window.view, MotionEvent.ACTION_DOWN, press.middle)
    }

    /** The finger lifts where it landed. */
    fun lifts() {
        val on = assertNotNull(finger, "bed: a finger is on the screen")
        finger = null
        touch(on.window.view, MotionEvent.ACTION_UP, on.middle)
    }

    fun tap(press: Press) {
        lands(press)
        lifts()
    }

    /** A tap on the middle of [press], so short that the phone draws nothing between the finger's landing and its lifting. */
    fun shortTap(press: Press) {
        landedAt = SystemClock.uptimeMillis()
        touch(press.window.view, MotionEvent.ACTION_DOWN, press.middle, framesRun = false)
        touch(press.window.view, MotionEvent.ACTION_UP, press.middle)
    }

    /** A screen reader acts on [press], as the press was when it was asked for. */
    fun act(press: Press) {
        val action = assertNotNull(press.action, "bed: a screen reader can act on it")
        assertTrue(action(), "a press takes a screen reader's action, also where it does nothing")
        settle()
    }

    /** The phone's Back, with a dialog over the page. */
    @Suppress("DEPRECATION")
    fun back() {
        overThePage()
        assertNotNull(ShadowDialog.getLatestDialog(), "bed: the phone knows of the dialog").onBackPressed()
        settle()
    }

    /** The phone's Back, with nothing over the page. */
    fun backOnThePage() {
        assertEquals(1, windows, "bed: nothing lies over the page")
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
    }

    /** A finger lands on the page beside the dialog. The phone hands that touch to the dialog's window. */
    fun landsBesideTheDialog() {
        val over = overThePage()
        // A dialog's theme allows this on a phone. Set here, it holds under the theme of any test activity. Whether such a tap
        // closes the dialog is still for the app to say: its own dialog looks at that after the phone has.
        assertNotNull(ShadowDialog.getLatestDialog(), "bed: the phone knows of the dialog").setCanceledOnTouchOutside(true)
        landedAt = SystemClock.uptimeMillis()
        touch(over, MotionEvent.ACTION_DOWN, OUTSIDE)
    }

    /** That finger lifts where it landed. */
    fun liftsBesideTheDialog() = touch(overThePage(), MotionEvent.ACTION_UP, OUTSIDE)

    fun tapBesideTheDialog() {
        landsBesideTheDialog()
        liftsBesideTheDialog()
    }

    /** A touch outside the menu. The phone tells the menu's window that one came. */
    fun touchOutsideTheMenu() {
        landedAt = SystemClock.uptimeMillis()
        touch(overThePage(), MotionEvent.ACTION_OUTSIDE, OUTSIDE)
    }

    /** The page is scrolled [px] pixels towards its end. */
    fun scrolls(px: Float) {
        val page = nodes(drawings().first()).first { SemanticsProperties.VerticalScrollAxisRange in it.config && SemanticsActions.ScrollBy in it.config }
        assertTrue(assertNotNull(page.config[SemanticsActions.ScrollBy].action, "bed: the page scrolls").invoke(0f, px), "bed: the page takes the scroll")
        settle()
    }

    /** Another app stands in front for a moment, and this one comes back. */
    fun leavesAndComesBack() {
        controller.pause()
        settle()
        controller.resume()
        settle()
    }

    /**
     * Another app stands in front for longer, so the phone stops this one. Then this one comes back. It takes [frameTakes]
     * milliseconds to draw its page again. The phone has that frame another [thePhoneHasItAfter] milliseconds later, and
     * shows it only then.
     */
    fun isStoppedAndComesBack(frameTakes: Long, thePhoneHasItAfter: Long) {
        controller.pause().stop()
        settle()
        itsFrameTakes(frameTakes, thePhoneHasItAfter) {
            // restart() starts the activity, too.
            controller.restart().resume()
            hasThePageDrawnAnew()
        }
    }

    /** As the phone does where it waits for the app to draw. */
    private fun hasThePageDrawnAnew() = drawings().first().view.requestLayout()

    /** The phone ends the app's activity while another app stands in front, and makes it anew as this one comes back. */
    fun comesBackMadeAnew() {
        controller.recreate()
        drawTheApp()
    }

    /**
     * The phone ends the whole app while another one stands in front, and starts it anew as the person comes back, with what
     * its activity saved. This is the app as it was started anew, with a new model and a new clock. The shared code's
     * stand-in stays, for what the app keeps on the phone.
     */
    fun startedAnew(): WholeAppOnPhone {
        val saved = Bundle()
        controller.pause().stop().saveInstanceState(saved).destroy()
        opened -= controller
        return WholeAppOnPhone(api, saved, 0L, 0L)
    }

    /** The phone gives the focus to the topmost window of the app, as it does a little after the window opened. */
    fun topmostWindowGetsTheFocus() {
        drawings().last().view.rootView.dispatchWindowFocusChanged(true)
        settle()
    }

    /**
     * The phone is turned, and tells the page so. Here everything keeps its place and its size. The app takes [frameTakes]
     * milliseconds to draw the page for that, and the phone turns what it shows only after that.
     */
    fun turns(frameTakes: Long = 0L) {
        val page = drawings().first().view
        val turned = Configuration(page.resources.configuration)
        turned.orientation = if (turned.orientation == Configuration.ORIENTATION_LANDSCAPE) Configuration.ORIENTATION_PORTRAIT else Configuration.ORIENTATION_LANDSCAPE
        itsFrameTakes(frameTakes) {
            page.dispatchConfigurationChanged(turned)
            hasThePageDrawnAnew()
        }
    }

    /**
     * The phone gives the app's window another width, as it does where the app gets another part of the screen. The app takes
     * [frameTakes] milliseconds to draw the page in it, and the phone has that frame another [thePhoneHasItAfter]
     * milliseconds later.
     */
    fun getsAnotherWidth(frameTakes: Long, thePhoneHasItAfter: Long) {
        val page = drawings().first().view
        val before = page.width
        itsFrameTakes(frameTakes, thePhoneHasItAfter) {
            val drawnIn = page.parent as View
            drawnIn.layoutParams = drawnIn.layoutParams.apply { width = before - 8 }
        }
        assertEquals(before - 8, page.width, "bed: the page has another width")
    }

    /**
     * A window of the phone's own stands over the app for a moment, as its fingerprint prompt does. It takes the focus from
     * the topmost window of the app, the one that had it, and only that one is told.
     */
    fun aWindowOfThePhonesComesAndGoes() {
        val topmost = drawings().last().view.rootView
        for (inFront in listOf(false, true)) {
            topmost.dispatchWindowFocusChanged(inFront)
            settle()
        }
    }

    /** The phone's keyboard comes up and covers the page from [top] down. */
    fun keyboardCovers(top: Float) = keyboard(drawings().first().view.height - top.toInt())

    fun keyboardGoes() = keyboard(0)

    /** A keyboard that floats comes up. The phone tells the topmost window that it is there, and that it takes no room. */
    fun floatingKeyboardComes() = floatingKeyboard(true)

    fun floatingKeyboardGoes() = floatingKeyboard(false)

    /** The phone's keyboard comes up and covers the page from [top] down. The phone tells the window's outermost view first. */
    fun keyboardComesUpTo(top: Float) {
        floatingKeyboard(true)
        keyboardCovers(top)
    }

    /**
     * That keyboard starts to go. The phone tells the outermost view, and the page gets its room back at once. From Android
     * 11 on, the keyboard then slides off the page, and the phone says when it has gone ([keyboardHasGone]).
     */
    fun keyboardStartsToGo() {
        floatingKeyboard(false)
        keyboardGoes()
    }

    fun keyboardHasGone() {
        drawings().first().view.rootView.dispatchWindowInsetsAnimationEnd(WindowInsetsAnimation(WindowInsets.Type.ime(), null, 285L))
        settle()
    }

    /**
     * From now on, all that the topmost window draws stands [px] pixels further down the screen, with nothing in it laid
     * out anew. The phone's keyboard can move a dialog like this. With [drawn], the phone also draws the window there.
     */
    fun pushesTheTopmostWindow(px: Int, drawn: Boolean) {
        val window = drawings().last().view.rootView
        val before = topOnScreen(window)
        fun of(owner: Any, name: String) = generateSequence<Class<*>>(owner.javaClass) { it.superclass }
            .firstNotNullOf { type -> type.declaredFields.firstOrNull { it.name == name } }.apply { isAccessible = true }
        // The phone's own notes of where the window stands: what it hands out, and what it keeps through the next frames.
        val handsOut = assertNotNull(of(window, "mAttachInfo").get(window), "bed: the window is on show")
        of(handsOut, "mWindowTop").setInt(handsOut, before + px)
        val phone = window.parent
        (of(phone, "mWinFrame").get(phone) as android.graphics.Rect).offset(0, px)
        assertEquals(before + px, topOnScreen(window), "bed: the window stands further down")
        if (drawn) drawsTheFrameOf(window).forEach { it.run() }
    }

    private fun topOnScreen(window: View): Int = IntArray(2).also { window.getLocationOnScreen(it) }[1]

    /** The phone tells the topmost window's outermost view whether its keyboard is there, and that it takes no room. */
    private fun floatingKeyboard(up: Boolean) {
        val ime = WindowInsetsCompat.Type.ime()
        val insets = WindowInsetsCompat.Builder().setInsets(ime, Insets.NONE).setVisible(ime, up).build()
        ViewCompat.dispatchApplyWindowInsets(drawings().last().view.rootView, insets)
        settle()
    }

    // ---- the page's text field ----

    /** The text field takes the focus, as after a tap on it. */
    fun entersTheField() {
        act(Press(drawings().first(), textField()))
        assertTrue(textField().config.getOrNull(SemanticsProperties.Focused) == true, "bed: the text field has the focus")
    }

    /** A key of the phone's keyboard that sends the keyboard away. The keyboard asks the field what that key does. */
    fun pressesTheKeyThatSendsTheKeyboardAway() {
        val asked = EditorInfo()
        val typing = assertNotNull(drawings().first().view.onCreateInputConnection(asked), "bed: the phone's keyboard types into the field")
        assertEquals(EditorInfo.IME_ACTION_DONE, asked.imeOptions and EditorInfo.IME_MASK_ACTION, "bed: what the field says the key does")
        assertTrue(typing.performEditorAction(EditorInfo.IME_ACTION_DONE), "bed: the field takes the key")
        settle()
    }

    /** Something else in the page's window takes the focus from the text field. */
    fun leavesTheField() {
        val other = View(activity).apply { isFocusableInTouchMode = true }
        activity.addContentView(other, ViewGroup.LayoutParams(1, 1))
        assertTrue(other.requestFocus(), "bed: something else takes the focus")
        settle()
        assertTrue(textField().config.getOrNull(SemanticsProperties.Focused) != true, "bed: the text field lost it")
    }

    /**
     * A long press on the first text field of the topmost window, as a screen reader makes one, with a word to paste on the
     * clipboard. The phone's small window comes up by the field, with Paste and the like. The phone keeps it up only in a
     * window that has the focus, so this window is given it first, as if someone typed there.
     */
    fun longPressesItsField() {
        topmostWindowGetsTheFocus()
        val clipboard = assertNotNull(activity.getSystemService(ClipboardManager::class.java), "bed: the phone has a clipboard")
        clipboard.setPrimaryClip(ClipData.newPlainText("", "river"))
        val field = assertNotNull(nodes(drawings().last()).firstOrNull { SemanticsActions.SetText in it.config }, "bed: a text field is drawn: ${texts()}")
        val longPress = assertNotNull(field.config.getOrNull(SemanticsActions.OnLongClick)?.action, "bed: the field takes a long press")
        assertTrue(longPress(), "bed: the field took the long press")
        settle()
        smallWindow()
    }

    /** [label] is pressed in that small window. The phone hands the press to the field, and the window goes or comes up anew. */
    fun pressesByTheField(label: String) {
        val menu = smallWindow().menu
        val offers = (0 until menu.size()).map { menu.getItem(it) }
        val item = assertNotNull(offers.firstOrNull { it.title.toString() == label }, "bed: the phone offers \"$label\": ${offers.map { it.title }}")
        assertTrue(menu.performIdentifierAction(item.itemId, 0), "bed: the field takes \"$label\"")
        settle()
    }

    /** The phone's small window by a text field, read from where the topmost window keeps it. */
    private fun smallWindow(): ActionMode {
        val window = drawings().last().view.rootView
        val small = window.javaClass.getDeclaredField("mFloatingActionMode").apply { isAccessible = true }.get(window) as ActionMode?
        return assertNotNull(small, "bed: the phone's small window is up")
    }

    private fun textField(): SemanticsNode =
        assertNotNull(nodes(drawings().first()).singleOrNull { SemanticsActions.SetText in it.config }, "bed: the page has one text field; drawn: ${texts()}")

    /** The page is told of a keyboard [height] pixels high, as the phone tells it. */
    private fun keyboard(height: Int) {
        val ime = WindowInsetsCompat.Type.ime()
        val insets = WindowInsetsCompat.Builder().setInsets(ime, Insets.of(0, 0, 0, height)).setVisible(ime, height > 0).build()
        ViewCompat.dispatchApplyWindowInsets(drawings().first().view, insets)
        settle()
    }

    private fun touch(view: View, action: Int, at: Offset, framesRun: Boolean = true) {
        val window = IntArray(2).also { view.rootView.getLocationOnScreen(it) }
        val inWindow = IntArray(2).also { view.getLocationInWindow(it) }
        // Where the finger is on the screen. The event keeps that beside its place in the view.
        val event = MotionEvent.obtain(
            landedAt, SystemClock.uptimeMillis(), action, window[0] + (inWindow[0] + at.x) * drawnAt, window[1] + (inWindow[1] + at.y) * drawnAt, 0,
        )
        event.setLocation(at.x, at.y)
        view.dispatchTouchEvent(event)
        event.recycle()
        if (framesRun) settle()
    }

    // ---- the windows ----

    /** The window of the one dialog or menu that stands over the page. */
    private fun overThePage(): View {
        assertEquals(2, windows, "bed: one dialog or menu stands over the page; drawn: ${texts()}")
        return drawings().last().view.rootView
    }

    /** The drawings in every window of this activity: its own first, then a dialog's or a menu's over it. */
    private fun drawings(): List<ViewRootForTest> {
        val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
        val views = global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
        val mine = views.filterIsInstance<View>().filter { ofThisActivity(it.context) }
        return (listOf(activity.window.decorView) + mine).distinct().flatMap { roots(it) }
    }

    private fun ofThisActivity(context: Context?): Boolean = generateSequence(context) { (it as? ContextWrapper)?.baseContext }.any { it === activity }

    private fun roots(v: View): List<ViewRootForTest> = buildList {
        if (v is ViewRootForTest) add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
    }

    /** Every node of [window], unmerged: a press's words are a node of their own under the press. */
    private fun nodes(window: ViewRootForTest): List<SemanticsNode> = window.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)

    private fun textOf(n: SemanticsNode): String? = DrawnForReading.textOf(n)?.let { plain(it) }

    /** [text] without the marks that only say where a line may break. */
    private fun plain(text: String): String = text.filterNot { it in BREAK_MARKS }

    /**
     * What the app reads its words from: [EditorGenerateRig.LibraryWordsStandIn]'s, and the build's passkey switch. The
     * passkeys notice reads that switch as the window comes on show. It has the value that the tested build generated.
     */
    private class Words(base: Context) : ContextWrapper(base) {
        private val standIn = EditorGenerateRig.LibraryWordsStandIn(base).resources

        @Suppress("DEPRECATION")
        private val words = object : Resources(standIn.assets, standIn.displayMetrics, standIn.configuration) {
            override fun getText(id: Int): CharSequence = standIn.getText(id)
            override fun getString(id: Int): String = standIn.getString(id)
            override fun getBoolean(id: Int): Boolean = if (id == R.bool.passkeys_switch) passkeysSwitch() else super.getBoolean(id)
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) = standIn.getValue(id, outValue, resolveRefs)
            override fun getDrawable(id: Int, theme: Resources.Theme?): Drawable = standIn.getDrawable(id, theme)
        }

        override fun getResources(): Resources = words

        private fun passkeysSwitch(): Boolean {
            val values = assertNotNull(System.getProperty("andvari.testedResValues"), "bed: the test task names the tested build's resource values")
            val value = Regex("""<bool name="passkeys_switch">(true|false)</bool>""").find(File(values).readText())?.groupValues?.get(1)
            return assertNotNull(value, "bed: they hold the passkey switch").toBooleanStrict()
        }
    }

    companion object {
        /** A place outside every window that stands over the page. */
        private val OUTSIDE = Offset(-200f, -200f)

        /** A zero-width space and a word joiner. */
        private val BREAK_MARKS = setOf(Char(0x200B), Char(0x2060))

        /** The activities of the running test, until [closeAll]. */
        private val opened = mutableListOf<ActivityController<WordsActivity>>()

        /**
         * What draws in [activity], as the phone makes it, but work that has no end waits at its first step. An open menu
         * looks for its own place again in each frame. Here each frame comes at once, so they would never stop.
         */
        @OptIn(ExperimentalComposeUiApi::class)
        private fun withoutEndlessWork(activity: WordsActivity): CompositionContext {
            val waits = object : InfiniteAnimationPolicy {
                override suspend fun <R> onInfiniteOperation(block: suspend () -> R): R = awaitCancellation()
            }
            return activity.window.decorView.createLifecycleAwareWindowRecomposer(waits, activity.lifecycle)
        }

        /** Ends every drawing of the running test, then lets the frames run: nothing it started outlives the test. */
        fun closeAll() {
            try {
                opened.forEach { it.pause().stop().destroy() }
            } finally {
                opened.clear()
                repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            }
        }
    }
}
