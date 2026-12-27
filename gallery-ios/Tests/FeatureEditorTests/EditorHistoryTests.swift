import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureEditor

/// Every change is a step that can be undone and gone back to, whichever tool made it.
@MainActor struct EditorHistoryTests {
  typealias F = EditorFixtures

  private func opened(_ asset: EditableAsset = F.asset(), _ change: (inout EditorServerFake.State) -> Void = { _ in }) async -> (EditorModel, EditorServerFake) {
    let server = EditorServerFake(asset)
    server.set {
      $0.support = AdjustSupport(looks: true, straighten: true, portrait: true)
      $0.markup = MarkupRead()
      change(&$0)
    }
    let model = EditorModel(F.services(server, wait: .milliseconds(10)).0, id: F.photo)
    await model.load()
    return (model, server)
  }

  private let canvas = MarkupDrawing.canvas(MarkupView(width: 400, height: 300))

  private func draw(_ m: EditorModel, _ x: Double) {
    m.pressMarkup(MarkupPoint(x, 50), canvas)
    m.dragMarkup(MarkupPoint(x + 60, 90), canvas)
    m.releaseMarkup()
  }

  @Test func openingIsNoStep() async {
    let (m, _) = await opened { $0.adjust = ImageAdjust(exposure: 30, straighten: 2) }
    #expect(m.history.drafts.count == 1 && !m.canUndo && !m.canRedo)
  }

  @Test func everyToolMakesStepsOfOneHistory() async {
    let (m, _) = await opened()
    m.choose(.film)
    m.set(.exposure, 12)
    m.transform?.rotate(clockwise: true)
    m.shownDegrees = 1.5
    draw(m, 40)
    m.applyAuto()
    #expect(m.history.drafts.count == 7)
    let all = m.history.present
    for _ in 0..<6 { m.undo() }
    #expect(!m.hasChanges && !m.canUndo && m.canRedo && m.look == nil && m.markup.marks.isEmpty)
    m.redo()
    #expect(m.look == .film && m.lookStrength == 100)
    for _ in 0..<5 { m.redo() }
    #expect(m.history.present == all && m.markup.marks.count == 1 && m.transform?.turn.quarterTurns == 1 && !m.canRedo)
  }

  @Test func aDragIsOneStep() async {
    let (m, _) = await opened()
    m.hold(true)
    for value in 1...30 { m.set(.shadows, Double(value)) }
    #expect(m.history.drafts.count == 1, "still under the finger")
    m.hold(false)
    #expect(m.history.drafts.count == 2 && m.history.present.adjust[.shadows] == 30)
    m.isStraightening = true
    m.shownDegrees = 2
    m.shownDegrees = 3
    m.isStraightening = false
    #expect(m.adjust.straighten == 3 && m.history.drafts.count == 3)
    // Back at where it started is nothing.
    m.hold(true)
    m.set(.shadows, 80)
    m.set(.shadows, 30)
    m.hold(false)
    #expect(m.history.drafts.count == 3)
    // A finger that never seemed to leave does not swallow what comes after.
    m.hold(true)
    m.set(.shadows, 50)
    m.tool = .transform
    m.transform?.flip(.horizontal)
    #expect(m.history.drafts.count == 5 && m.history.drafts[3].adjust[.shadows] == 50)
  }

  @Test func undoWhileAFingerIsDownTakesBackThatMove() async {
    let (m, _) = await opened()
    m.set(.exposure, 10)
    m.hold(true)
    m.set(.exposure, 40)
    m.undo()
    #expect(m.adjust.exposure == 10)
    m.redo()
    #expect(m.adjust.exposure == 40)
  }

  @Test func aNewChangeDropsWhatWasUndone() async {
    let (m, _) = await opened()
    m.set(.exposure, 10)
    m.set(.contrast, 10)
    m.undo()
    m.set(.fade, 5)
    #expect(m.history.drafts.count == 3 && m.adjust.contrast == 0 && !m.canRedo)
  }

  @Test func theDrawingHasNoWayBackOfItsOwn() async {
    let (m, _) = await opened()
    draw(m, 40)
    draw(m, 140)
    m.set(.exposure, 10)
    m.undo()
    #expect(m.markup.marks.count == 2 && m.adjust.exposure == 0)
    m.undo()
    #expect(m.markup.marks.count == 1)
    draw(m, 240)
    #expect(m.markup.marks.count == 2 && m.history.drafts.count == 3 && !m.canRedo)
  }

  @Test func aLineStillBeingDrawnIsNoStep() async {
    let (m, _) = await opened()
    m.pressMarkup(MarkupPoint(40, 50), canvas)
    m.dragMarkup(MarkupPoint(140, 90), canvas)
    #expect(m.history.drafts.count == 1)
    m.cancelMarkup()
    #expect(m.history.drafts.count == 1 && m.markup.marks.isEmpty)
  }

  @Test func aSliderOfTheDrawingMovedFurtherIsOneStep() async {
    let (m, _) = await opened()
    m.add(.arrow)
    m.markup.setWidth(10)
    m.markup.setWidth(20)
    #expect(m.history.drafts.count == 3)
    // Something else in between makes it another one, and that something stays.
    m.set(.exposure, 10)
    m.markup.setWidth(30)
    #expect(m.history.drafts.count == 5)
    m.undo()
    #expect(m.adjust.exposure == 10 && m.markup.marks.first?.width == 20)
  }

  @Test func typingIsAStepOnceItIsDone() async {
    let (m, _) = await opened()
    m.add(.text)
    m.markup.setText("Hel")
    m.markup.setText("Hello")
    #expect(m.history.drafts.count == 2 && m.canUndo)
    m.undo()
    #expect(m.markup.marks.first?.text != "Hello" && m.canRedo)
    m.redo()
    #expect(m.markup.marks.first?.text == "Hello")
  }

  @Test func resetIsAStepThatCanBeUndone() async {
    let (m, server) = await opened { $0.adjust = ImageAdjust(exposure: 30) }
    draw(m, 40)
    m.transform?.rotate(clockwise: false)
    m.reset()
    #expect(m.history.drafts.count == 4 && !m.canReset)
    m.undo()
    #expect(m.adjust.exposure == 30 && m.markup.marks.count == 1 && m.transform?.turn.quarterTurns == 3)
    m.undo()
    m.undo()
    #expect(!m.hasChanges)
    for _ in 0..<3 { m.redo() }
    #expect(await m.save())
    #expect(server.calls.last == "removeAdjust")
  }

  @Test func aPortraitIsStepsToo() async {
    let (m, _) = await opened()
    m.tool = .portrait
    await m.loadDepth()
    m.choose(.studio)
    m.set(\.blur, to: 40)
    m.tap(UnitPoint2(x: 0.8, y: 0.5))
    #expect(m.history.drafts.count == 4)
    for _ in 0..<3 { m.undo() }
    #expect(!m.adjust.portrait.isActive)
  }

  @Test func aTrimIsUndoneToo() async {
    let (m, _) = await opened(F.asset(.video, seconds: 9)) { $0.trim = TrimRead(start: 0, end: 9, originalDuration: 9) }
    m.hold(true)
    m.trim?.setStart(1)
    m.trim?.setStart(2)
    m.hold(false)
    #expect(m.history.drafts.count == 2)
    m.undo()
    #expect(m.trim?.start == 0 && m.focus == 0 && !m.hasChanges)
  }

  @Test func nothingMovesWhileItSaves() async {
    let (m, server) = await opened { $0.holdReady = true }
    m.set(.exposure, 10)
    let saving = Task { await m.save() }
    await until { server.calls.contains("setAdjust 10") }
    #expect(!m.canUndo)
    m.undo()
    #expect(m.adjust.exposure == 10)
    _ = await saving.value
  }

  @Test func twoFingersDrawAndMoveNothing() async {
    let (m, _) = await opened()
    m.add(.star)
    m.add(.text)
    let marks = m.markup.marks, text = m.markup.selection
    // On the star, which one finger would take along.
    m.pressMarkup(MarkupPoint(200, 150), canvas)
    m.dragMarkup(MarkupPoint(240, 190), canvas)
    m.isPinching = true
    m.dragMarkup(MarkupPoint(300, 220), canvas)
    m.releaseMarkup()
    m.pressMarkup(MarkupPoint(200, 150), canvas)
    m.dragMarkup(MarkupPoint(300, 220), canvas)
    m.releaseMarkup()
    #expect(m.markup.marks == marks && m.markup.selection == text && m.history.drafts.count == 3)
    m.isPinching = false
    m.markup.choose(.pen)
    draw(m, 40)
    #expect(m.markup.marks.count == 3)
  }
}
