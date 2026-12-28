import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import UIEditing
@testable import FeatureEditor

/// Every change is a step that can be undone and gone back to, whichever tool made it; and the histogram with its switches.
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
    m.drawing.press(MarkupPoint(x, 50), canvas)
    m.drawing.drag(MarkupPoint(x + 60, 90), canvas)
    m.drawing.release()
  }

  @Test func openingIsNoStep() async {
    let (m, _) = await opened { $0.adjust = ImageAdjust(exposure: 30, straighten: 2) }
    #expect(m.history.steps == [nil] && !m.canUndo && !m.canRedo)
  }

  @Test func everyToolMakesStepsOfOneHistory() async {
    let (m, _) = await opened()
    m.choose(.film)
    m.set(.exposure, 12)
    m.transform?.rotate(clockwise: true)
    m.shownDegrees = 1.5
    draw(m, 40)
    m.applyAuto()
    #expect(m.history.steps.count == 7)
    #expect(Array(m.history.steps.prefix(6)) == [
      nil, .look(AppliedLook(.film, strength: 100)), .amount(.exposure, 12), .rotate(clockwise: true), .straighten(1.5), .mark(.pen),
    ])
    #expect(m.history.steps.last == .some(.auto))
    let all = m.history.present
    for _ in 0..<6 { m.undo() }
    #expect(!m.hasChanges && !m.canUndo && m.canRedo && m.look == nil && m.markup.marks.isEmpty)
    m.redo()
    #expect(m.look == .film && m.lookStrength == 100)
    m.jump(to: 6)
    #expect(m.history.present == all && m.markup.marks.count == 1 && m.transform?.turn.quarterTurns == 1 && !m.canRedo)
  }

  @Test func aDragIsOneStep() async {
    let (m, _) = await opened()
    m.hold(true)
    for value in 1...30 { m.set(.shadows, Double(value)) }
    #expect(m.history.steps == [nil], "still under the finger")
    m.hold(false)
    #expect(m.history.steps == [nil, .amount(.shadows, 30)])
    m.isStraightening = true
    m.shownDegrees = 2
    m.shownDegrees = 3
    m.isStraightening = false
    #expect(m.history.steps.last == .some(.straighten(3)) && m.history.steps.count == 3)
    // Back at where it started is nothing.
    m.hold(true)
    m.set(.shadows, 80)
    m.set(.shadows, 30)
    m.hold(false)
    #expect(m.history.steps.count == 3)
    // A finger that never seemed to leave does not swallow what comes after.
    m.hold(true)
    m.set(.shadows, 50)
    m.tool = .transform
    m.transform?.flip(.horizontal)
    #expect(m.history.steps.suffix(2) == [.amount(.shadows, 50), .flip(.horizontal)])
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
    #expect(m.history.steps == [nil, .amount(.exposure, 10), .amount(.fade, 5)] && !m.canRedo)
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
    #expect(m.markup.marks.count == 2 && m.history.steps.count == 3 && !m.canRedo)
  }

  @Test func aLineStillBeingDrawnIsNoStep() async {
    let (m, _) = await opened()
    m.drawing.press(MarkupPoint(40, 50), canvas)
    m.drawing.drag(MarkupPoint(140, 90), canvas)
    #expect(m.history.steps == [nil])
    m.drawing.cancel()
    #expect(m.history.steps == [nil] && m.markup.marks.isEmpty)
  }

  @Test func aSliderOfTheDrawingMovedFurtherIsOneStep() async {
    let (m, _) = await opened()
    m.drawing.add(.arrow)
    m.drawing.draft.setWidth(10)
    m.drawing.draft.setWidth(20)
    #expect(m.history.steps == [nil, .mark(.arrow), .markChanged])
    // Something else in between makes it another one, and that something stays.
    m.set(.exposure, 10)
    m.drawing.draft.setWidth(30)
    #expect(m.history.steps == [nil, .mark(.arrow), .markChanged, .amount(.exposure, 10), .markChanged])
    m.undo()
    #expect(m.adjust.exposure == 10 && m.markup.marks.first?.width == 20)
  }

  @Test func typingIsAStepOnceItIsDone() async {
    let (m, _) = await opened()
    m.drawing.add(.text)
    m.drawing.draft.setText("Hel")
    m.drawing.draft.setText("Hello")
    #expect(m.history.steps.count == 2 && m.canUndo)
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
    #expect(m.history.steps == [nil, .mark(.pen), .rotate(clockwise: false), .reset] && !m.canReset)
    m.undo()
    #expect(m.adjust.exposure == 30 && m.markup.marks.count == 1 && m.transform?.turn.quarterTurns == 3)
    m.jump(to: 0)
    #expect(!m.hasChanges)
    m.jump(to: 3)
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
    #expect(m.history.steps == [nil, .light(.studio), .blur(40), .focus(m.adjust.portrait.focus)])
    m.jump(to: 0)
    #expect(!m.adjust.portrait.isActive)
  }

  @Test func aTrimIsUndoneToo() async {
    let (m, _) = await opened(F.asset(.video, seconds: 9)) { $0.trim = TrimRead(start: 0, end: 9, originalDuration: 9) }
    m.hold(true)
    m.trim?.setStart(1)
    m.trim?.setStart(2)
    m.hold(false)
    #expect(m.history.steps == [nil, .trim])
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

  // MARK: The histogram

  @Test func theHistogramIsOfThePhotoInItsColours() async throws {
    let (m, _) = await opened()
    let plain = try #require(await m.tones(.neutral)), brighter = try #require(await m.tones(ImageAdjust(exposure: 60)))
    #expect(plain.red.reduce(0, +) == 12, "every pixel of the four by three")
    let was = try #require(plain.brightness.firstIndex { $0 > 0 }), now = try #require(brighter.brightness.firstIndex { $0 > 0 })
    #expect(now > was)
  }

  @Test func aColourIsOnlyMissingWhileItsSwitchShows() async {
    let (m, _) = await opened()
    m.tool = .adjust
    m.toggle(.red)
    #expect(m.missingTones.isEmpty, "the histogram is closed")
    m.showsTones = true
    #expect(m.missingTones == [.red])
    #expect(!m.hasChanges && m.history.steps == [nil], "nothing of it is saved")
    m.tool = .looks
    #expect(m.missingTones.isEmpty)
    m.tool = .adjust
    m.toggle(.red)
    #expect(m.missingTones.isEmpty)
  }

  // MARK: Words

  @Test func theListSaysWhatWasDoneAndHowMuch() {
    let tr = StringCatalog.shared.strings(.english)
    func said(_ step: EditStep?) -> [String] { [StepWords(step, tr).name, StepWords(step, tr).amount] }
    #expect(said(nil) == ["Opened", ""])
    #expect(said(.amount(.exposure, 12)) == ["Exposure", "+12"])
    #expect(said(.amount(.exposure, 0)) == ["Exposure", "0"])
    #expect(said(.look(AppliedLook(.noir, strength: 60))) == ["Noir", "60%"])
    #expect(said(.straighten(-1.5)) == ["Straighten", "-1.5°"])
    #expect(said(.crop(.r16x9)) == ["Crop", "16:9"])
    #expect(said(.crop(.free)) == ["Crop", ""])
    #expect(said(.blur(100)) == ["Blur", "ƒ/1.4"])
    #expect(said(.light(.studio)) == ["Portrait light", "Studio"])
    #expect(said(.sticker) == ["Sticker", ""])
  }
}
