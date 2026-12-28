package io.silencelen.andvari.desktop.trust

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forget this server" also deletes the vaults this computer keeps under Recently removed, which the account no longer has
 * at the server: the question names them, right after the changes not sent, also where nothing else goes, and only the
 * person's confirmation of that check forgets. What goes stands in the error color, and in a short window the question
 * scrolls to its last line.
 */
class ForgetNamesKeptVaultsTest {
    private class At(val api: FakeDesktopAppApi, val m: TrustModel) {
        val instance: InstanceSnapshot get() = assertNotNull(api.snapshot.instance)
    }

    private fun unlocked(): At {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return At(api, m)
    }

    /** A login saved while the server does not answer: it waits on this computer. */
    private fun At.savedOffline(name: String) {
        val c = assertNotNull(api.fakeContent)
        c.setOffline(true)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false), null) })
    }

    private fun At.checked(): ForgetServerCheck = assertNotNull(m.forgetCheck(instance), "the check")

    private fun At.question(): List<String> {
        val d = RestoreTestKit.Drawn { ForgetServerQuestion(m, instance) {} }
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    private val deletesLine get() = UiText.ph(Placeholder.FORGET_DELETES_COPY).shown()

    /** The question of [a] in a window of [width] x [height] pixels at density 1, whose lines can be read and scrolled. */
    @OptIn(InternalComposeUiApi::class)
    private class Window(width: Int, height: Int, a: At) {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
                    override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                        override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                            owners += semanticsOwner
                        }

                        override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                            owners -= semanticsOwner
                        }

                        override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                        override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
                    }
                }
            },
            {},
        )
        private val surface = SkiaSurface.makeRasterN32Premul(width, height)
        private var t = 0L

        /** The theme's error color. */
        var error: Color = Color.Unspecified
            private set

        init {
            scene.setContent {
                MaterialTheme {
                    error = MaterialTheme.colorScheme.error
                    ForgetServerQuestion(a.m, a.instance) {}
                }
            }
            frames()
        }

        fun frames() = repeat(12) {
            Settle.windowThread("ForgetNamesKeptVaultsTest.Window")
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        private fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { all(it) }

        /** The one node that draws [words]. */
        fun line(words: String): SemanticsNode {
            val found = owners.toList().flatMap { all(it.unmergedRootSemanticsNode) }
                .filter { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == words }
            assertEquals(1, found.size, "one node draws \"$words\"")
            return found.single()
        }

        fun colorOf(words: String): Color {
            val laid = ArrayList<TextLayoutResult>()
            val read = assertNotNull(line(words).config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "\"$words\" is laid out")
            assertTrue(read(laid), "\"$words\" is laid out")
            return laid.single().layoutInput.style.color
        }

        /** The scrolling area that holds [n], where there is one. */
        fun scrollerOf(n: SemanticsNode): SemanticsNode? = generateSequence(n.parent) { it.parent }.firstOrNull {
            it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null && it.config.getOrNull(SemanticsActions.ScrollBy) != null
        }

        fun close() = scene.close()
    }

    @Test
    fun withNothingElseToLoseTheQuestionSaysWhatForgettingDeletesThenNamesTheKeptVaults() {
        for (kept in listOf<Int?>(1, 3, null)) {
            val a = unlocked()
            a.api.script.heldCopiesAtForget(kept)
            val check = a.checked()
            assertTrue(check.needsConfirmation, "kept vaults alone ask ($kept)")
            assertEquals(0, check.unsentChanges, "nothing waits ($kept)")
            val held = UiText.of(assertNotNull(check.heldLine, "$kept")).shown()
            val lines = a.question()
            assertEquals(1, lines.count { it == held }, "the kept vaults are named once ($kept): $lines")
            assertEquals(1, lines.count { it == deletesLine }, "what forgetting deletes is said once ($kept): $lines")
            assertTrue(lines.indexOf(deletesLine) < lines.indexOf(held), "the kept vaults come after it ($kept)")
        }
    }

    @Test
    fun withChangesWaitingTheKeptVaultsComeRightAfterTheirCount() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.api.script.heldCopiesAtForget(2)
        val check = a.checked()
        val count = ForgetPart.Said(assertNotNull(check.countLine))
        val held = ForgetPart.Said(assertNotNull(check.heldLine))
        val parts = forgetParts(check, contentOpen = true)
        assertEquals(listOf(count.line.key, held.line.key), parts.takeLast(2).map { assertNotNull((it as? ForgetPart.Said)?.line?.key) }, "$parts")
        val lines = a.question()
        assertEquals(lines.indexOf(UiText.of(count.line).shown()) + 1, lines.indexOf(UiText.of(held.line).shown()), "$lines")
        assertFalse(deletesLine in lines, "the check's own lines stand in its place: $lines")
    }

    /** The line over the way to the backup has a second form, and neither form is drawn without that way under it. */
    @Test
    fun theLineOverTheBackupIsDrawnOnlyWithTheWayToItInBothItsForms() {
        for ((queue, key) in listOf(SaveQueueStore.None to CopyKey.FORGET_UNSENT_KEEP_BACKUP, NotListed to CopyKey.FORGET_UNSENT_KEEP_BACKUP_PASSKEYS)) {
            val a = unlocked()
            a.savedOffline("Bank")
            a.api.script.passkeyQueue = queue
            val check = a.checked()
            assertEquals(key, check.restoredLine?.key, "bed: the line's form")
            assertTrue(check.backupOffered, "bed: the way to the backup is offered")
            val drawn = forgetParts(check, contentOpen = true)
            assertEquals(key, (drawn.first() as? ForgetPart.Said)?.line?.key, "$drawn")
            assertEquals(ForgetPart.Backup, drawn[1], "the way to it right under its line: $drawn")
            val without = forgetParts(check, contentOpen = false)
            assertFalse(ForgetPart.Backup in without, "bed: no way to the backup is drawn: $without")
            assertFalse(without.any { (it as? ForgetPart.Said)?.line?.key == key }, "so no line points at one: $without")
        }
    }

    /** A store whose entries cannot be listed now. */
    private object NotListed : SaveQueueStore by SaveQueueStore.None {
        override fun entries(): Map<String, ByteArray> = throw IllegalStateException("not listed")
    }

    @Test
    fun withNoKeptVaultTheQuestionIsAsBefore() {
        val a = unlocked()
        assertNull(a.checked().heldLine)
        assertFalse(a.checked().needsConfirmation)
        assertEquals(1, a.question().count { it == deletesLine })
        a.savedOffline("Bank")
        val check = a.checked()
        assertNull(check.heldLine)
        assertEquals(assertNotNull(check.countLine).key, (forgetParts(check, contentOpen = true).last() as ForgetPart.Said).line.key, "the count stays last")
    }

    @Test
    fun onlyTheConfirmationOfTheCheckForgetsOverKeptVaults() {
        val a = unlocked()
        a.api.script.heldCopiesAtForget(1)
        var plain: PlainResult? = null
        a.m.forgetServer(a.instance) { plain = it }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, plain, "without the confirmation nothing is forgotten")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        var confirmed: PlainResult? = null
        a.m.forgetServerConfirmed(a.checked()) { confirmed = it }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(PlainResult.DONE, confirmed)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
    }

    @Test
    fun whatGoesStandsInTheErrorColorAndWhatForgettingDeletesStaysPlain() {
        val a = unlocked()
        a.savedOffline("Bank")
        a.api.script.heldCopiesAtForget(2)
        val check = a.checked()
        val w = Window(480, 900, a)
        try {
            for (line in listOf(check.restoredLine, check.countLine, check.heldLine)) {
                val words = UiText.of(assertNotNull(line)).shown()
                assertEquals(w.error, w.colorOf(words), "\"$words\"")
            }
        } finally {
            w.close()
        }
        val b = unlocked()
        b.api.script.heldCopiesAtForget(2)
        val alone = Window(480, 900, b)
        try {
            assertEquals(alone.error, alone.colorOf(UiText.of(assertNotNull(b.checked().heldLine)).shown()))
            assertNotEquals(alone.error, alone.colorOf(deletesLine), "it says what forgetting always deletes, not a loss of its own")
        } finally {
            alone.close()
        }
    }

    @Test
    fun inAShortWindowTheQuestionScrollsToItsLastLine() {
        // First with no kept vault, where the count is the last line, then with them.
        for (kept in listOf(0, 3)) {
            val a = unlocked()
            a.savedOffline("Bank")
            a.savedOffline("Mail")
            a.api.script.heldCopiesAtForget(kept)
            val check = a.checked()
            val last = UiText.of(assertNotNull(check.heldLine ?: check.countLine)).shown()
            val w = Window(480, 320, a)
            try {
                val scroller = assertNotNull(w.scrollerOf(w.line(last)), "the question's text scrolls ($kept)")
                val range = scroller.config[SemanticsProperties.VerticalScrollAxisRange]
                assertTrue(range.maxValue() > 0f, "bed: the text is longer than the window leaves it ($kept)")
                assertTrue(assertNotNull(scroller.config[SemanticsActions.ScrollBy].action)(0f, range.maxValue() - range.value()))
                w.frames()
                val line = w.line(last)
                assertTrue(line.size.height > 0 && line.boundsInRoot.height >= line.size.height - 0.5f, "scrolled to the end, its last line is whole ($kept): ${line.boundsInRoot}")
            } finally {
                w.close()
            }
        }
    }
}
