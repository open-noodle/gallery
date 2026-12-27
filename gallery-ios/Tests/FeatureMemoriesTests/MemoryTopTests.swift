import Testing
import UIMotion
@testable import FeatureMemories

/// When the marks and the close button go and come back.
struct MemoryTopTests {
  private func pass(_ top: inout MemoryTop, _ seconds: Double, isQuiet: Bool = true) {
    for _ in 0..<Int((seconds * 60).rounded()) { top.step(1 / 60, isQuiet: isQuiet) }
  }

  @Test func theyGoAfterTwoSecondsWithoutATouch() {
    var top = MemoryTop()
    pass(&top, 1.9)
    #expect(top.isShown)
    pass(&top, 0.2)
    #expect(!top.isShown)
    pass(&top, 30)
    #expect(!top.isShown, "the next photo does not bring them back")
  }

  @Test func aTouchBringsThemBackForAsLongAgain() {
    var top = MemoryTop()
    pass(&top, 3)
    top.wake()
    #expect(top.isShown)
    pass(&top, 1.9)
    #expect(top.isShown)
    pass(&top, 0.2)
    #expect(!top.isShown)
  }

  @Test func whileItStandsStillOrMovesTheyStay() {
    var top = MemoryTop()
    pass(&top, 1.5)
    pass(&top, 10, isQuiet: false)
    #expect(top.isShown)
    pass(&top, 1.9)
    #expect(top.isShown, "time before that does not count")
    pass(&top, 0.2)
    #expect(!top.isShown)
    pass(&top, 0.1, isQuiet: false)
    #expect(top.isShown, "held or paused, they are back")
  }

  @Test func aStallTakesNothingAway() {
    var top = MemoryTop()
    top.step(60, isQuiet: true)
    #expect(top.isShown)
  }
}
