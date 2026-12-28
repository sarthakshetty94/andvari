package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.LateRecoveryNotice
import io.silencelen.andvari.core.app.LateRecoveryResult
import io.silencelen.andvari.core.app.RecoveryRoute
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The first screen after the person chose Forget this server while an editor held work that wasn't saved
 * ([EntryScreen.FirstRun.editorNotKeptAtForget]). The notice about it is plain, stands first above the Mark, and has a
 * Dismiss of its own, alone or beside other notices.
 */
class IphoneFirstRunEditorNotKeptTest {
    private val own = "firstRun.editorNotKept"
    private val forgot = IphoneText.of(CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT).shown()
    private val label = InstanceLabel("Example", "https://example.com", ServerKind.PUBLIC_SERVER, false)

    private class Bed {
        val b = RowsBed(FakeScene.FIRST_RUN)
        val form = IphoneForm(b.m, null, {}, {})
        val base: EntryScreen.FirstRun = assertIs(b.api.snapshot.entry, "the bed: the first screen is on show")
        private var set: AppSnapshot? = null

        fun show(screen: EntryScreen.FirstRun) {
            val s = b.api.snapshot
            set = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, false)
        }

        fun rows(): List<IphoneRow> {
            val list = IphoneEntryRows.firstRun(form, "case", { set ?: b.api.snapshot }, b.screens.actions)
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        }

        fun notices(): List<IphoneRow.Notice> = rows().filterIsInstance<IphoneRow.Notice>()

        fun dismisses(): List<String> = rows().map { it.id }.filter { it.endsWith(".dismiss") }
    }

    private fun Bed.screen(notice: FirstRunNotice? = null, late: LateRecoveryResult? = null, forgotWords: String? = null) =
        EntryScreen.FirstRun(
            signup = base.signup,
            takesSetupLinks = base.takesSetupLinks,
            operatorHelpWaiting = base.operatorHelpWaiting,
            offersPublicInstance = base.offersPublicInstance,
            notice = notice,
            lateRecovery = late?.let { LateRecoveryNotice("ada@example.com", label, RecoveryRoute.OPERATOR_HELP, it) },
            editorNotKeptAtForget = forgotWords,
        )

    /** What the notice [id] says on [screen]. */
    private fun Bed.wordsOf(screen: EntryScreen.FirstRun, id: String): String {
        show(screen)
        return assertNotNull(notices().singleOrNull { it.id == id }, "the bed: $id stands").text.shown()
    }

    /** Attack: the paragraph unsaid with no other notice, below the Mark, in an error tone, or with no Dismiss. */
    @Test
    fun aloneItIsItsOwnPlainNoticeAboveTheMarkWithOneDismiss() {
        val bed = Bed()
        bed.show(bed.screen(forgotWords = forgot))
        // Before this change: no row firstRun.editorNotKept is drawn, so this singleOrNull is null.
        val n = assertNotNull(bed.notices().singleOrNull { it.id == own }, "its own notice: ${bed.rows().map { it.id }}")
        assertEquals(listOf(own), bed.notices().map { it.id }, "the only notice")
        assertEquals(forgot, n.text.shown(), "its words, naming nothing")
        assertEquals(IphoneTone.PLAIN, n.tone, "plain")
        assertTrue(n.announce, "announced")
        assertEquals("$own.dismiss", assertNotNull(n.dismiss, "a Dismiss").id)
        assertEquals(listOf("$own.dismiss"), bed.dismisses(), "one Dismiss")
        val ids = bed.rows().map { it.id }
        assertTrue(ids.indexOf(own) in 0 until ids.indexOf("firstRun.mark"), "above the Mark: $ids")
        bed.b.crashes.none()
    }

    /** Attack: the two joined, so that one Dismiss takes both; the plain notice first, or its words changed. */
    @Test
    fun besideAPlainNoticeItStandsFirstWithADismissOfItsOwn() {
        val bed = Bed()
        val other = bed.wordsOf(bed.screen(notice = FirstRunNotice.SIGNED_OUT_BY_SERVER), "firstRun.notice")
        bed.show(bed.screen(notice = FirstRunNotice.SIGNED_OUT_BY_SERVER, forgotWords = forgot))
        assertEquals(listOf(own to forgot, "firstRun.notice" to other), bed.notices().map { it.id to it.text.shown() }, "each with its own words")
        assertEquals(listOf("$own.dismiss", "firstRun.notice.dismiss"), bed.dismisses(), "and each with its own Dismiss")
        assertTrue(bed.notices().all { it.tone == IphoneTone.PLAIN }, "both plain")
        bed.b.crashes.none()
    }

    /** Attack: the paragraph joined to an error notice, or the error's words changed. */
    @Test
    fun itNeverJoinsAnErrorNotice() {
        val bed = Bed()
        val late = "firstRun.lateRecovery"
        val error = bed.wordsOf(bed.screen(late = LateRecoveryResult.REFUSED), late)
        bed.show(bed.screen(late = LateRecoveryResult.REFUSED, forgotWords = forgot))
        val e = assertNotNull(bed.notices().singleOrNull { it.id == late }, "the bed: the late recovery's notice")
        assertEquals(IphoneTone.ERROR, e.tone, "the bed: a refused recovery is an error")
        assertEquals(error, e.text.shown(), "the error's words alone")
        // Before this change: no row firstRun.editorNotKept is drawn.
        val n = assertNotNull(bed.notices().singleOrNull { it.id == own }, "the paragraph stands alone: ${bed.notices().map { it.id }}")
        assertEquals(forgot, n.text.shown())
        assertEquals(IphoneTone.PLAIN, n.tone)
        assertEquals(listOf(own, late), bed.notices().map { it.id }, "first, before the error")
        assertEquals(1, bed.notices().count { forgot in it.text.shown() }, "said once")
        bed.b.crashes.none()
    }

    /** Attack: with a plain and an error notice, the paragraph joined to one of them, or said twice. */
    @Test
    fun withAPlainAndAnErrorNoticeItStandsFirstToo() {
        val bed = Bed()
        bed.show(bed.screen(notice = FirstRunNotice.SIGNED_OUT_BY_SERVER, late = LateRecoveryResult.REFUSED, forgotWords = forgot))
        assertEquals(listOf(own, "firstRun.notice", "firstRun.lateRecovery"), bed.notices().map { it.id }, "the first of three")
        assertEquals(listOf(own), bed.notices().filter { forgot in it.text.shown() }.map { it.id }, "said once")
        bed.b.crashes.none()
    }
}
