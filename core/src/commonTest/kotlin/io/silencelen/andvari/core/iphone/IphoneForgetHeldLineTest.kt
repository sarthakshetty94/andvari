package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScript
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Forgetting a server or an account, and removing an operator's account, also delete the vaults this phone keeps under
 * Recently removed. The iPhone's question says so after the changes not sent, in the look of its other lines. Where
 * nothing else is lost, the line stands alone, and a question about a server moves a screen reader's focus to it.
 */
class IphoneForgetHeldLineTest {
    private val label = InstanceLabel("Server", LossBed.HOME, ServerKind.PUBLIC_SERVER, false)

    private fun shown(vararg lines: CopyLine?): List<String> = lines.filterNotNull().map { IphoneText.of(it).shown() }

    /** The question "Forget this server", over [check]. */
    private fun forgettingThisServer(check: ForgetServerCheck): LossBed = LossBed(FakeScene.SERVER_STOPPED, wrap = { engine ->
        object : AppApi by engine {
            override val instance: InstanceApi = object : InstanceApi by engine.instance {
                override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck = check
            }
        }
    }).also { it.tap("${LossBed.FORGET_SERVER}.forget") }

    /** The question "Forget the server at the new address", over [check]: this phone already knows a server there. */
    private fun forgettingTheServerThere(check: ForgetServerCheck): LossBed = LossBed(FakeScene.SERVER_CHANGED, wrap = { engine ->
        object : AppApi by engine {
            override val instance: InstanceApi = object : InstanceApi by engine.instance {
                override fun forgetServerAtNewAddressCheck(card: InstanceCardState.Moved): ForgetServerCheck = check
            }
        }
    }) { LossBed.aServerIsKnownThere(it) }.also { it.tap("${LossBed.FORGET_THERE}.forget") }

    private fun LossBed.lines(id: String): List<IphoneRow.Line> = all().filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith("$id.line.") }

    /** Each of the two questions about a server, over a check of its address with these losses. */
    private fun bothQuestions(unsent: Int?, held: Int?, then: (LossBed, String, ForgetServerCheck) -> Unit) {
        val here = ForgetServerCheck(LossBed.HOME, false, unsent, false, heldCopies = held)
        then(forgettingThisServer(here), LossBed.FORGET_SERVER, here)
        val there = ForgetServerCheck(LossBed.THERE, false, unsent, false, heldCopies = held)
        then(forgettingTheServerThere(there), LossBed.FORGET_THERE, there)
    }

    @Test
    fun forgettingAServerSaysTheKeptVaultsAfterTheUnsentChanges() = bothQuestions(unsent = 2, held = 1) { b, at, check ->
        assertEquals(2, shown(check.countLine, check.heldLine).size, "the bed: two lines")
        assertEquals(shown(check.countLine, check.heldLine), b.lines(at).map { it.text.shown() }, at)
        assertEquals(setOf(IphoneLineLook.PLAIN), b.lines(at).map { it.look }.toSet(), "$at: one look")
        b.crashes.none()
    }

    @Test
    fun keptVaultsAloneAreSaidAndTakeTheFocus() {
        for (held in listOf(1, 3, null)) bothQuestions(unsent = 0, held = held) { b, at, check ->
            val line = b.lines(at).singleOrNull()
            assertEquals(shown(assertNotNull(check.heldLine, "the bed: kept vaults")), listOfNotNull(line?.text?.shown()), "$at, kept: $held")
            assertNotNull(line?.focusKey, "$at, kept: $held: the focus goes to it")
            b.crashes.none()
        }
    }

    @Test
    fun forgettingAnAccountWhoseDeletionGotNoAnswerSaysThemAfterTheUnsentChanges() {
        fun check(held: Int?) = ForgetUnknownDeletion("ada@example.com", label, LossBed.HOME, "u1", 2, heldCopies = held)
        fun said(check: ForgetUnknownDeletion) = assertNotNull(IphoneSentences.forgetUnknownAsk(ForgetUnknownAsk(check))).lines.map { it.shown() }
        val kept = check(1)
        assertEquals(shown(kept.confirmLine, kept.unsentLine, assertNotNull(kept.heldLine, "the bed: a kept vault")), said(kept))
        val none = check(0)
        assertEquals(shown(none.confirmLine, none.unsentLine), said(none), "no kept vault")
    }

    @Test
    fun removingAnOperatorsAccountSaysThemAfterTheUnsentChanges() {
        fun account(held: Int?) = HeldOperatorAccount("ada@example.com", label, 2, heldCopies = held)
        fun said(account: HeldOperatorAccount) = assertNotNull(IphoneSentences.removeHeldAsked(true, account)).lines.map { it.shown() }
        val kept = account(1)
        assertEquals(shown(kept.removeLine, assertNotNull(kept.heldLine, "the bed: a kept vault")), said(kept))
        val none = account(0)
        assertEquals(shown(none.removeLine), said(none), "no kept vault")
    }

    /** A stopped copy may hold saves the server no longer has. The question says so right after what the removal deletes. */
    @Test
    fun removingAnOperatorsAccountSaysWhatAStoppedCopyMayHoldBeforeTheKeptVaults() {
        fun account(stopped: Boolean, keptNoCopy: Boolean = false) =
            HeldOperatorAccount("ada@example.com", label, 2, keptNoCopy = keptNoCopy, heldCopies = 1, stopped = stopped)
        fun said(account: HeldOperatorAccount) = assertNotNull(IphoneSentences.removeHeldAsked(true, account)).lines.map { it.shown() }
        val stopped = account(stopped = true)
        val line = assertNotNull(stopped.stoppedLine, "the bed: a stopped copy")
        assertEquals(shown(stopped.removeLine, line, assertNotNull(stopped.heldLine, "the bed: a kept vault")), said(stopped))
        // The twins: a copy that is not stopped, and a phone that kept no copy.
        for (other in listOf(account(stopped = false), account(stopped = true, keptNoCopy = true))) {
            assertEquals(shown(other.removeLine, other.heldLine), said(other), "kept no copy: ${other.keptNoCopy}")
        }
    }

    /** A yes kept from a question that named another count finds no press of its id. */
    @Test
    fun theYesOfAnOperatorsAccountStandsForTheKeptVaultsItsQuestionNamed() {
        fun yes(held: Int?): String {
            val b = LossBed(FakeScene.FIRST_RUN) {
                it.script.heldAsOperator = FakeScript.HeldOperator("held@example.com", "Held", "https://held.example.com", 0)
                it.script.heldCopiesAtForget(held)
            }
            b.tap(b.all().filterIsInstance<IphoneRow.Press>().single { it.id.startsWith("firstRun.heldOperator.remove.") }.id)
            val id = b.all().filterIsInstance<IphoneRow.Press>().single { it.id.startsWith("firstRun.heldOperator.ask.remove.") }.id
            b.crashes.none()
            return id
        }
        assertEquals(yes(1), yes(1), "the bed: the same words, the same mark")
        assertNotEquals(yes(1), yes(3))
    }

    @Test
    fun twin_noKeptVaultAddsNoLine() = bothQuestions(unsent = 2, held = 0) { b, at, check ->
        assertNull(check.heldLine, "the bed: no kept vault")
        assertEquals(shown(check.countLine), b.lines(at).map { it.text.shown() }, at)
        b.crashes.none()
    }
}
