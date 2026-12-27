import Foundation
import Testing

@testable import CoreModel

/// The same as `MarkupDraftTest` of the Android app.
struct MarkupDraftTests {
  private let plain = MarkupCanvas(MarkupView(width: 600, height: 400)) { text, _, size in Double(text.count) * size / 2 }
  private let whole = MarkupBox(x: 0, y: 0, width: 600, height: 400)

  private func p(_ x: Double, _ y: Double) -> MarkupPoint { MarkupPoint(x, y) }

  private func drew(_ draft: inout MarkupDraft, _ points: [MarkupPoint], _ canvas: MarkupCanvas? = nil) {
    draft.press(points[0], slack: 8, reach: 18, canvas ?? plain)
    for point in points.dropFirst() { draft.drag(point, slack: 8, canvas ?? plain) }
    draft.release()
  }

  @Test func aLineKeepsTheToolsColourThicknessAndOpacity() {
    var draft = MarkupDraft()
    draft.choose(.highlighter)
    draft.setColor("#112233")
    draft.setWidth(40)
    drew(&draft, [p(60, 40), p(300, 200)])
    #expect(draft.marks == [
      MarkupMark(.highlighter, points: [0.1, 0.1, 0.5, 0.5], color: "#112233", width: 40, opacity: 45)
    ])
    draft.choose(.pen)
    #expect(draft.shownWidth == 6)
  }

  @Test func aTapIsADotAndTinyMovesAreLeftOut() {
    var draft = MarkupDraft()
    drew(&draft, [p(60, 40), p(61, 41)])
    #expect(draft.marks.map(\.points) == [[0.1, 0.1]])
  }

  @Test func aSecondFingerTakesTheLineBack() {
    var draft = MarkupDraft()
    draft.press(p(60, 40), slack: 8, reach: 18, plain)
    draft.drag(p(200, 100), slack: 8, plain)
    #expect(!draft.canUndo)
    draft.cancel()
    #expect(draft.marks.isEmpty)
    // The finger that is still down draws nothing more.
    draft.drag(p(300, 100), slack: 8, plain)
    draft.release()
    #expect(draft.marks.isEmpty)
    #expect(!draft.canUndo)
  }

  @Test func theRulerDrawsStraightInStepsOf15Degrees() {
    var draft = MarkupDraft()
    draft.toggleRuler()
    drew(&draft, [p(100, 100), p(150, 180), p(200, 104)])
    let ends = MarkupMark.places(draft.marks[0].points).map(plain.view.toFrame)
    #expect(ends.count == 2)
    #expect(abs(ends[1].y - 100) < 0.01)
    #expect(abs(ends[1].x - 200.08) < 0.01)
    draft.choose(.eraser)
    #expect(!draft.isRuler)
    draft.toggleRuler()
    #expect(draft.tool == .pen)
  }

  @Test func aLineThatRestsBecomesTheShapeItLooksLike() {
    let circle = (0...24).map { i in p(200 + 80 * cos(Double(i) / 12 * .pi), 150 + 60 * sin(Double(i) / 12 * .pi)) }
    for (tool, kind) in [(MarkupTool.pen, MarkupKind.oval), (.highlighter, .highlighter)] {
      var draft = MarkupDraft()
      draft.choose(tool)
      draft.press(circle[0], slack: 8, reach: 18, plain)
      for point in circle.dropFirst() { draft.drag(point, slack: 8, plain) }
      let isNeat = draft.neaten(plain)
      #expect(isNeat == (tool == .pen))
      // What comes after it does not spoil it.
      let grew = draft.drag(p(200, 90), slack: 8, plain)
      #expect(grew == (tool == .highlighter))
      draft.release()
      #expect(draft.marks.map(\.kind) == [kind])
    }
  }

  @Test func theEraserTakesWholeMarksAndOneSwipeIsOneStep() {
    var draft = MarkupDraft([
      MarkupMark(.line, points: [0.1, 0.1, 0.1, 0.9]), MarkupMark(.line, points: [0.5, 0.1, 0.5, 0.9]), MarkupMark(.line, points: [0.9, 0.1, 0.9, 0.9]),
    ])
    draft.choose(.eraser)
    drew(&draft, [p(60, 200), p(200, 200), p(300, 200)])
    #expect(draft.marks.map(\.points) == [[0.9, 0.1, 0.9, 0.9]])
    draft.undo()
    #expect(draft.marks.count == 3)
    #expect(!draft.canUndo)
    draft.redo()
    #expect(draft.marks.count == 1)
  }

  @Test func whatIsAddedLiesInTheMiddleOfTheCropAndIsSelected() {
    let crop = MarkupBox(x: 300, y: 0, width: 300, height: 200)
    for kind in MarkupDraft.added where kind != .signature {
      var draft = MarkupDraft()
      draft.add(kind, text: "Hello", in: crop, plain)
      let mark = draft.selected
      #expect(mark?.kind == kind)
      let box = plain.box(draft.marks.last!)
      #expect(abs(box.x + box.width / 2 - 450) < 0.1, "\(kind)")
      #expect(abs(box.y + box.height / 2 - 100) < 0.1, "\(kind)")
      if kind == .text { #expect(mark?.width == 40) }
      if kind == .magnifier { #expect(mark?.color == "#ffffff") }
    }
  }

  @Test func whatIsAddedNextLiesBesideWhatIsThere() {
    var draft = MarkupDraft()
    let crop = MarkupBox(x: 300, y: 0, width: 300, height: 200)
    for kind in MarkupDraft.added where kind != .signature { draft.add(kind, text: "Hello", in: crop, plain) }
    let middles = draft.marks.map { plain.box($0) }.map { p($0.x + $0.width / 2, $0.y + $0.height / 2) }
    #expect(abs(middles[1].x - 462) < 0.1 && abs(middles[1].y - 130) < 0.1)
    for (i, one) in middles.enumerated() {
      for other in middles.dropFirst(i + 1) { #expect(one.distance(to: other) > 9, "\(one) \(other)") }
    }
  }

  @Test func whatIsAddedToATurnedPhotoIsUpright() {
    var draft = MarkupDraft()
    let turned = MarkupCanvas(MarkupView(width: 600, height: 400, rotation: 90)) { _, _, size in size }
    draft.add(.bubble, in: whole, turned)
    let box = turned.box(draft.marks[0])
    // As wide on screen as it is high in the frame.
    #expect(abs(box.height - 200) < 0.1)
    #expect(abs(box.width - 144) < 0.1)
    draft.add(.arrow, in: whole, turned)
    let ends = MarkupMark.places(draft.marks[1].points).map(turned.view.toFrame)
    // A quarter turn clockwise shows (x, y) at (-y, x): up to the right.
    #expect(-(ends[1].y - ends[0].y) > 0)
    #expect(ends[1].x - ends[0].x < 0)
  }

  @Test func aSignatureIsMadeOnceAndKeepsItsShape() throws {
    var draft = MarkupDraft()
    draft.add(.signature, in: whole, plain)
    #expect(draft.isSigning)
    #expect(draft.marks.isEmpty)
    #expect(Signature(drawn: []) == nil)
    #expect(Signature(drawn: [[p(4, 4)]]) == nil)
    let signature = try #require(Signature(drawn: [[p(10, 20), p(110, 70)], [p(60, 45)]]))
    #expect(signature == Signature(strokes: [[0, 0, 1, 1], [0.5, 0.5]], ratio: 2))
    draft.stopSigning()
    draft.add(.signature, signature: signature, in: whole, plain)
    let box = plain.box(draft.marks[0])
    #expect(abs(box.width - 240) < 0.1)
    #expect(abs(box.height - 120) < 0.1)
    draft.signAgain()
    #expect(draft.marks.isEmpty)
    #expect(draft.isSigning)
  }

  @Test func aMarkIsMovedAndPulledByItsHandles() {
    var draft = MarkupDraft([MarkupMark(.box, points: [0.2, 0.2, 0.4, 0.4])])
    draft.choose(.select)
    drew(&draft, [p(180, 120), p(240, 160)])
    #expect(draft.marks[0].points.map { ($0 * 1000).rounded() } == [300, 300, 500, 500])
    #expect(draft.handles(plain).map { p($0.place.x.rounded(), $0.place.y.rounded()) } == [p(180, 120), p(300, 200)])
    drew(&draft, [p(302, 203), p(420, 280)])
    #expect(draft.marks[0].points.map { ($0 * 1000).rounded() } == [300, 300, 700, 700])
    // Past the other corner it stops.
    drew(&draft, [p(180, 120), p(600, 400)])
    let box = plain.box(draft.marks[0])
    #expect(abs(box.width - 4) < 0.01)
    drew(&draft, [p(20, 20)])
    #expect(draft.selected == nil)
    #expect(draft.handles(plain).isEmpty)
    draft.undo()
    draft.undo()
    draft.undo()
    #expect(draft.marks[0].points == [0.2, 0.2, 0.4, 0.4])
  }

  @Test func theEndsOfAnArrowAndTheEdgeOfAMagnifierAreHandles() {
    var draft = MarkupDraft([MarkupMark(.arrow, points: [0.1, 0.1, 0.5, 0.5]), MarkupMark(.magnifier, points: [0.7, 0.7, 0.8, 0.7])])
    draft.choose(.select)
    drew(&draft, [p(180, 120)])
    #expect(draft.handles(plain).map(\.index) == [0, 1])
    drew(&draft, [p(60, 40), p(60, 200)])
    #expect(draft.marks[0].points == [0.1, 0.5, 0.5, 0.5])
    drew(&draft, [p(420, 280)])
    #expect(draft.handles(plain).map(\.index) == [1])
    drew(&draft, [p(480, 280), p(540, 280)])
    #expect(draft.marks[1].points == [0.7, 0.7, 0.9, 0.7])
  }

  @Test func aSliderIsOneStepAndATextWithoutAWordIsNone() {
    var draft = MarkupDraft()
    draft.add(.text, text: "Your text", in: whole, plain)
    for width in [50.0, 60, 70] { draft.setWidth(width) }
    draft.undo()
    #expect(draft.marks[0].width == 80)
    draft.redo()
    #expect(draft.marks[0].width == 70)
    // Going back lets go of the selection.
    #expect(draft.selected == nil)
    drew(&draft, [p(300, 200)])
    draft.setText("Hi")
    draft.finishText()
    draft.setText("  \n")
    draft.choose(.pen)
    #expect(draft.marks.isEmpty)
    draft.undo()
    #expect(draft.marks[0].text == "Hi")
  }

  @Test func theArrowKeysMoveAsTheScreenShowsIt() {
    var draft = MarkupDraft([MarkupMark(.box, points: [0.2, 0.2, 0.4, 0.4])])
    let turned = MarkupCanvas(MarkupView(width: 600, height: 400, rotation: 90)) { _, _, _ in 0 }
    draft.choose(.select)
    drew(&draft, [p(180, 120)], turned)
    draft.nudge(right: 40, down: 0, turned)
    // To the right on screen is up in a frame that is turned a quarter clockwise.
    #expect(draft.marks[0].points.map { ($0 * 1000).rounded() } == [200, 100, 400, 300])
  }

  @Test func clearCanBeUndone() {
    let marks = [MarkupMark(.box, points: [0.2, 0.2, 0.4, 0.4])]
    var draft = MarkupDraft(marks)
    draft.clear()
    #expect(draft.marks.isEmpty)
    draft.undo()
    #expect(draft.marks == marks)
  }

  @Test func aLongLineKeepsEveryOtherPlace() {
    let full = (0..<4000).map(Double.init)
    #expect(MarkupMark.extended(full, by: p(1, 2)).count == 2002)
    #expect(MarkupMark.extended([1, 2], by: p(3, 4)) == [1, 2, 3, 4])
  }
}
