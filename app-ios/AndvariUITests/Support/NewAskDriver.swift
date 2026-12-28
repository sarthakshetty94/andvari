import UIKit
import XCTest

/// The ask before a stored secret is shown or copied, as the new screens draw it: a sheet over the item's page with the
/// master password's field, its confirm press and its cancel press, answered here as the pictures of Settings' switch
/// answer it (the password typed into the field, then the confirm pressed). And the item's one-time code, which stands
/// hidden behind its Show press until the ask is answered. The general pasteboard is only ever looked at by its change
/// count: its text is never read.
extension UITestCase {
    var newAskField: XCUIElement { element("ask.password") }
    var newAskConfirm: XCUIElement { element("ask.confirm") }
    var newAskCancel: XCUIElement { element("ask.cancel") }

    /// The change count of the general pasteboard: it goes up at every write, whoever wrote.
    var pasteboardWrites: Int { UIPasteboard.general.changeCount }

    /// After a press that may ask, at [what]: where the ask comes before [done] does, [password] typed into its field,
    /// its confirm pressed, and the sheet waited out. Where [required], the ask must come; otherwise [done] coming first
    /// answers nothing (the ask's grace after an earlier yes). True when the ask was answered or rightly did not come;
    /// false, with the test failed, when neither came within [timeout] seconds or the sheet stayed. [seen] is asked at
    /// every look from the confirm on until it is true or the sheet has gone: for what the app says for a few seconds only,
    /// which can come and go while the sheet is waited out.
    @discardableResult
    func answerNewAsk(with password: String, at what: String, required: Bool, timeout: TimeInterval = 20, until done: () -> Bool, seen: () -> Bool = { false }, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        // Here the ask is waited for and answered: the watch for an ask nobody answers holds off until this ends.
        holdAskWatch()
        defer { releaseAskWatch() }
        let field = newAskField
        let came = waitUntil(timeout) { field.exists || (!required && done()) }
        if !came {
            dumpTree(app, as: "no-ask")
            XCTFail("\(what): no ask came within \(Int(timeout)) s; on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        if !field.exists {
            return true
        }
        enter(password, into: field, what: "\(what): the ask's password field", file: file, line: line)
        pressNew(newAskConfirm, "\(what): the ask's confirm press", file: file, line: line)
        if !waitUntil(30, { seen() || !field.exists }) || !waitUntil(30, { !field.exists }) {
            dumpTree(app, as: "ask-stayed")
            XCTFail("\(what): the ask still stood 30 s after its confirm; on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        return true
    }

    /// On an item's page: copies a stored secret ([what]) with the press of the id [pressId], answering the ask with
    /// [password], and looks from the answer on for [said], the line of the id [saidId] that says it was copied. The
    /// result is what the look saw that met the line: the words the press read, from the same snapshot, and whether the
    /// pasteboard had been written by then.
    ///
    /// The line stands for 3.5 s only, so the looks follow one another with no pause. Where two of them still lay 3 s or
    /// more apart, as they can on a slow runner, the line may have come and gone unseen: the copy is then made again, up
    /// to three in all, each after the 30 s in which the app does not ask again. Where the pasteboard was not written,
    /// or the looks lay close enough to meet the line, no copy is made again. Nil, with the test failed, where no look
    /// met it.
    func copyNewSecret(_ what: String, by pressId: String, answering password: String, said: String, id saidId: String, file: StaticString = #filePath, line: UInt = #line) -> (words: String, wrote: Bool)? {
        let press = element(pressId)
        let stands = element(saidId)
        // When the pasteboard was first seen written, and the longest time from the start of one look to the end of the next.
        var written: Date?
        var apart: TimeInterval = 0
        let gap = { () -> String in apart.isFinite ? String(format: "%.1f s", apart) : "an unknown time" }
        for attempt in 1...3 {
            let before = pasteboardWrites
            pressNew(press, "\(what) press", file: file, line: line)
            XCTAssertFalse(stands.exists, "\(said) stands before the ask was answered", file: file, line: line)
            var met: (words: String, wrote: Bool)?
            var lookBefore: Date?
            written = nil
            apart = 0
            // True once a look met the line, or once five seconds have passed since the pasteboard was seen written: the
            // line is gone by then.
            let told = { () -> Bool in
                let pause = Date().addingTimeInterval(6)
                while met == nil && Date() < pause {
                    if let written, Date().timeIntervalSince(written) > 5 { return true }
                    let began = Date()
                    // Where it was written before the first look, the line may have gone before it too.
                    if lookBefore == nil && self.pasteboardWrites != before { apart = .infinity }
                    let seen = self.newSeenAtOnce()
                    if seen.isEmpty { continue }
                    apart = max(apart, Date().timeIntervalSince(lookBefore ?? began))
                    lookBefore = began
                    let wrote = self.pasteboardWrites != before
                    if wrote && written == nil { written = Date() }
                    if seen.contains(where: { $0.identifier == saidId }),
                       let words = seen.first(where: { $0.identifier == pressId && !$0.label.isEmpty })?.label {
                        met = (words: words, wrote: wrote)
                    }
                }
                return met != nil
            }
            guard answerNewAsk(with: password, at: what, required: true, until: { stands.exists }, seen: told, file: file, line: line) else { return nil }
            let answered = Date()
            waitUntil(15, told)
            if let met { return met }
            if attempt == 3 || written == nil || apart < 3 { break }
            print("copyNewSecret: \(what) wrote the pasteboard, and \(said) may have stood unseen, as two looks lay \(gap()) apart; it is made once more")
            Thread.sleep(until: answered.addingTimeInterval(31))
        }
        dumpTree(app, as: "copy-not-said")
        let wrote = written == nil ? "not written" : "written"
        XCTFail("\(said) was not seen after the answered ask; the pasteboard was \(wrote), and the looks lay up to \(gap()) apart; on show: \(newScreenOnShow())", file: file, line: line)
        return nil
    }

    /// On an item's page: its hidden one-time code shown by its Show press, the ask answered with [password] where it
    /// asks. True once the shown code's Hide press stands; false, with the test failed, otherwise. Where [reading] is
    /// given, it is asked in place of the Hide press, and where it stays false after an answered ask, this answers false
    /// with no failure of its own, as the caller tells what it read.
    ///
    /// The app hides a shown code as its half minute ends, which can come before a look finds it, as an ask on the way
    /// takes its own time. Where the half minute of the press has ended and the Show press stands again, it is pressed
    /// again, up to three times in all: the next half minute runs by then, and the app does not ask again within 30 s of
    /// a yes.
    @discardableResult
    func showNewItemCode(answering password: String, reading: (() -> Bool)? = nil, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let show = newElement(beginningWith: "vault.item.code.show.")
        let hide = newElement(beginningWith: "vault.item.code.hide.")
        if !waitUntil(10, { show.exists }) {
            reachNewRow(show)
        }
        if !waitUntil(20, { show.exists }) {
            dumpTree(app, as: "no-code-show")
            XCTFail("the item's page drew no Show press of its hidden one-time code within 30 s; on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        let shown = reading ?? { hide.exists }
        for _ in 1...3 {
            let ends = Date().addingTimeInterval(Double(Authenticator.secondsLeft))
            pressNew(show, "the Show press of the hidden one-time code", file: file, line: line)
            guard answerNewAsk(with: password, at: "the code's Show press", required: false, until: shown, file: file, line: line) else {
                return false
            }
            if waitUntil(5, shown) { return true }
            if Date() < ends || !show.exists { break }
            print("showNewItemCode: the half minute of the press ended before a look found the code; it is shown once more")
        }
        if waitUntil(15, shown) { return true }
        if reading == nil {
            dumpTree(app, as: "code-not-shown")
            XCTFail("the one-time code was not shown within 15 s of its Show press and the ask; on show: \(newScreenOnShow())", file: file, line: line)
        }
        return false
    }
}
