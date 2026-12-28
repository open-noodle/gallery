import CoreModel
import Testing

struct EditHistoryTests {
  private func exposed(_ value: Double) -> EditDraft { EditDraft(adjust: ImageAdjust(exposure: value)) }

  @Test func goesBackAndForth() {
    var h = EditHistory(EditDraft())
    #expect(!h.canUndo && !h.canRedo)
    h.changed(to: exposed(10))
    h.changed(to: exposed(20))
    h.changed(to: exposed(20))
    #expect(h.drafts.count == 3)
    h.jump(to: 0)
    #expect(h.present == EditDraft() && !h.canUndo && h.canRedo)
    h.jump(to: 7)
    #expect(h.position == 0)
    h.jump(to: 1)
    #expect(h.present == exposed(10))
  }

  @Test func aNewStepTakesThePlaceOfTheUndoneOnes() {
    var h = EditHistory(EditDraft())
    h.changed(to: exposed(10))
    h.changed(to: exposed(20))
    h.jump(to: 0)
    h.changed(to: exposed(30))
    #expect(h.drafts == [EditDraft(), exposed(30)])
    #expect(h.steps == [nil, .amount(.exposure, 30)])
  }

  @Test func theShownStepGoesOn() {
    var h = EditHistory(EditDraft())
    // The photo as it was opened stays.
    h.went(on: exposed(5))
    h.went(on: exposed(6))
    #expect(h.drafts == [EditDraft(), exposed(6)])
  }

  @Test func aLongHistoryKeepsWhatWasOpenedAndTheNamesOfItsSteps() {
    var h = EditHistory(EditDraft())
    for i in 1...30 {
      h.changed(to: exposed(Double(i)))
      var next = exposed(Double(i))
      next.adjust.contrast = Double(i)
      h.changed(to: next)
      h.changed(to: EditDraft())
    }
    #expect(h.drafts.count == EditHistory.limit + 1)
    #expect(h.drafts.first == EditDraft())
    #expect(h.position == EditHistory.limit)
    #expect(h.steps.first == .some(nil))
    // Every step is still named by what came right before it, also the oldest one.
    #expect(h.steps.dropFirst().allSatisfy { step in
      switch step {
      case .amount(.exposure, _), .amount(.contrast, _), .original: true
      default: false
      }
    })
    let names = h.steps.dropFirst().compactMap(\.self)
    #expect(names[0] == .original || names[0] == .amount(.exposure, 14) || names[0] == .amount(.contrast, 14))
    h.jump(to: 0)
    h.changed(to: exposed(3))
    #expect(h.steps == [nil, .amount(.exposure, 3)])
  }
}
