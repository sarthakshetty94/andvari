package io.silencelen.andvari.core.ios

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The list names the rows to meet that stand in the place of presses that are gone (`IphoneRowList.meets`). If one of those
 * presses was the one in use, by a finger or by VoiceOver, the iPhone app sends VoiceOver to the row, as to every line it has
 * to meet, and shows a notice from its first line, with VoiceOver on or off. `RowVoiceOverTarget` decides when that is so,
 * and the app's own tests check it on a Mac. This test can't compile Swift, so it reads the sources that use it, leaving out
 * every line that is wholly a comment.
 */
class IphoneNoticesMetSwiftTest {
    private val root: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 64) {
            if (File(dir, "app-ios/project.yml").isFile && File(dir, "core/src").isDirectory) return@run dir
            dir = dir.parentFile
            steps++
        }
        fail("no app-ios/project.yml with core/src above ${File("").absolutePath}")
    }

    /** [name] among the rows' views holds each of [parts], in this order; white space and comment lines do not count. */
    private fun assertHolds(name: String, vararg parts: String) {
        val file = File(root, "app-ios/Andvari/Views/Rows/$name")
        assertTrue(file.isFile, "$file is there")
        val code = bare(file.readLines().filterNot { it.trimStart().startsWith("//") }.joinToString("\n"))
        var from = 0
        for (part in parts) {
            val at = code.indexOf(bare(part), from)
            assertTrue(at >= 0, "$name does not hold this where it belongs: $part")
            from = at + bare(part).length
        }
    }

    private fun bare(text: String): String = text.filterNot { it.isWhitespace() }

    /** Every row that the list names gets to the list's view, with the presses in whose place it stands. */
    @Test
    fun theListsShapeHoldsTheRowsInThePlaceOfAPress() {
        assertHolds(
            "RowDesk.swift",
            "let inPlace = Dictionary(list.meets.map { ($0.row, $0) }, uniquingKeysWith: { first, _ in first })",
            "guard let named = inPlace[RowNames.id(row)] else { return }",
            "meets.append(RowVoiceOverTarget.Line(id: id, key: named.key, after: named.presses))",
            "case let line as IphoneRow.Line:",
            "if line.focusKey == nil { meet(line, by: RowNames.id(line), line.text) }",
            "case let naming as IphoneRow.Naming: meet(naming, by: RowNames.firstLineId(naming), naming.spokenAccount ?? naming.spokenServer)",
            "case let notice as IphoneRow.Notice: meet(notice, by: RowNames.wordsId(notice), notice.text)",
        )
    }

    /** The press in use is the one that VoiceOver stands on, or the one that was pressed last. */
    @Test
    fun theAppKnowsWhichPressIsInUse() {
        assertHolds("RowListView.swift", ".onChange(of: spoken) { _, now in", "desk.voiceOver.heard(now, on: list.pageMark, drawn: Set(shape.presses.keys), closes: shape.closes)")
        assertHolds("RowPressView.swift", ".modifier(RowSpokenFocus(focus: ctx.spoken, id: RowNames.id(row)))")
        assertHolds("RowDesk.swift", "func press(_ row: IphoneRow.Press, shape: RowShape) {", "voiceOver.press(RowNames.id(row), on: shape.page)")
    }

    /** Two pages can draw the same Close, and VoiceOver can stay on it from one page to the other. */
    @Test
    fun afterAChangeOfPageTheAppAsksWhereVoiceOverStands() {
        assertHolds(
            "RowListView.swift",
            ".onChange(of: RowListView.page(list)) { before, now in",
            "desk.voiceOver.change(from: before, to: now, drawn: Set(shape.presses.keys))",
            "desk.voiceOver.heard(spoken, on: list.pageMark, drawn: Set(shape.presses.keys), closes: shape.closes) }",
            ".onChange(of: spoken) { _, now in",
        )
    }

    /** With VoiceOver on a notice's words, the press that goes with the notice is the one in use. */
    @Test
    fun theWordsOfANoticeStandForItsPress() {
        assertHolds(
            "RowDesk.swift",
            "if let close = list.closes[RowNames.id(line)] { closes[RowNames.id(line)] = close }",
            "if let close = list.closes[RowNames.id(notice)] { closes[RowNames.wordsId(notice)] = close }",
            "self.closes = closes",
        )
        assertHolds("RowVoiceOverTarget.swift", "if let id { inUse = closes[id] ?? id }")
    }

    /** Each element is drawn under the id that the focus is sent to. */
    @Test
    fun theRowsTakeTheFocusUnderTheirIds() {
        assertHolds(
            "RowWordViews.swift",
            "struct RowLineView: View {",
            ".accessibilityIdentifier(RowNames.id(row))",
            ".modifier(RowSpokenFocus(focus: row.focusKey == nil && takes ? spoken : nil, id: RowNames.id(row))) .modifier(RowFromTop(",
            "struct RowNamingView: View {",
            ".accessibilityIdentifier(RowNames.id(row) + \".account\")",
            ".modifier(RowSpokenFocus(focus: spoken, id: RowNames.accountId(row)))",
            ".accessibilityIdentifier(RowNames.id(row) + \".server\")",
            ".modifier(RowSpokenFocus(focus: spoken, id: RowNames.serverId(row)))",
            "struct RowNoticeView: View {",
            ".accessibilityIdentifier(RowNames.wordsId(row))",
            ".modifier(RowSpokenFocus(focus: ctx.spoken, id: RowNames.wordsId(row)))",
        )
        assertHolds(
            "RowListView.swift",
            "case let r as IphoneRow.Line: RowLineView(row: r, spoken: ctx.spoken).taking(ctx.shape.takesVoiceOver(RowNames.id(r)))",
            "case let r as IphoneRow.Naming: RowNamingView(row: r).focused(by: ctx.spoken)",
        )
        assertHolds("RowDesk.swift", "func takesVoiceOver(_ id: String) -> Bool { closes[id] != nil || meets.contains { $0.id == id && !$0.after.isEmpty } }")
        assertHolds(
            "RowNames.swift",
            "static func wordsId(_ row: IphoneRow.Notice) -> String { id(row) + \".words\" }",
            "static func accountId(_ row: IphoneRow.Naming) -> String { id(row) + \".account\" }",
            "static func serverId(_ row: IphoneRow.Naming) -> String { id(row) + \".server\" }",
            "static func firstLineId(_ row: IphoneRow.Naming) -> String { row.account == nil ? serverId(row) : accountId(row) }",
        )
    }

    /** When a notice comes up in the place of a press, the page is shown from the notice's top. */
    @Test
    fun aNoticeThatComesUpIsShownFromItsTop() {
        assertHolds("RowDesk.swift", "meetTops[RowNames.id(line)] = RowNames.top(line)", "meetTops[RowNames.wordsId(notice)] = RowNames.top(notice)")
        assertHolds(
            "RowListView.swift",
            "ScrollViewReader { scroller in",
            ".onChange(of: RowListView.heard(list, shape).stand) { before, now in",
            "if let line = desk.voiceOver.comesUp(from: before, to: now), let top = shape.meetTops[line.id] { scroller.scrollTo(top) }",
        )
        assertHolds(
            "RowWordViews.swift",
            "struct RowLineView: View {",
            ".modifier(RowFromTop(id: row.onceKey == nil ? nil : RowNames.top(row)))",
            "struct RowNoticeView: View {",
            ".modifier(RowFromTop(id: RowNames.top(row)))",
            "struct RowFromTop: ViewModifier {",
            "VStack(alignment: .leading, spacing: 0) { Color.clear .frame(height: 1)",
            ".id(id) .padding(.bottom, -1) content }",
        )
    }

    /** Once VoiceOver stands on the first line of the vault's own notice, that line counts as said. */
    @Test
    fun aNoticesLineThatVoiceOverReadIsNotSaidAgain() {
        assertHolds("RowDesk.swift", "onceLines[RowNames.id(line)] = RowToldOnce.Line(key: once, words: RowNames.words(line.text))", "onceLines = now.onceLines")
        assertHolds("RowListView.swift", "RowHeard( stand:", "onceLines: shape.onceLines")
        assertHolds(
            "RowDesk.swift",
            "func voiceOverStands(on element: Any?) {", "met(",
            "private func met(_", "if UIAccessibility.isVoiceOverRunning",
        )
    }

    /** Where VoiceOver isn't reported on a notice's first line in time, all its lines are said, and those told once count as said. */
    @Test
    fun whereVoiceOverDoesNotGetThereAllTheLinesOfTheNoticeAreSaid() {
        assertHolds(
            "RowDesk.swift",
            "let meetRows = Dictionary(list.meets.map { ($0.row, $0.rows) }, uniquingKeysWith: { first, _ in first })",
            "let inNotices = Set(list.meets.flatMap { $0.rows })",
            "if inNotices.contains(RowNames.id(line)) { meetWords[RowNames.id(line)] = RowNames.words(line.text) }",
            "self.meetRows = meetRows",
            "func hears(from before: RowHeard, to now: RowHeard) -> RowVoiceOverTarget.Line? {",
            "for (first, rows) in now.meetRows where rows.count > 1 { meetWords[first] = rows.compactMap { now.meetWords[$0] }.joined(separator: \"\\n\") }",
            "meetRows = now.meetRows",
            "case .say:",
            "met(meetRows[line.id] ?? [line.id]) case .letGo:",
        )
        assertHolds("RowListView.swift", "RowHeard( stand:", "meetRows: shape.meetRows )")
        assertHolds(
            "RowDesk.swift",
            "func voiceOverStands(on element: Any?) {",
            "met([line.id])",
            "private func met(_ ids: [String]) { if UIAccessibility.isVoiceOverRunning { _ = RowDesk.told.next(of: ids.compactMap { onceLines[$0] }) } }",
        )
    }
}
