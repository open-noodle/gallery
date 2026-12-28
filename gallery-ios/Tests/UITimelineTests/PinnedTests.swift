import Foundation
import GalleryImages
import Testing
import UIMotion
@testable import UITimeline

/// The motion numbers that were approved, as the prototype had them (recorded when it left the repository). A number
/// that moves here fails; a change is a change of feel and goes to the owner.
struct PinnedTests {
  struct Pin: CustomTestStringConvertible {
    let file: String
    /// Everything up to the number, and after it, as it stood in the prototype. `#` is the number.
    let code: String
    let value: Double
    let approved: Double
    var testDescription: String { "\(file): \(code)" }
  }

  static let pins: [Pin] = [
    Pin(file: "TimelineView", code: "private let PAGED = #", value: Double(Density.paged), approved: 3),
    Pin(file: "TimelineView", code: "fast = pace > # ||", value: 5, approved: 5),
    Pin(file: "TimelineView", code: "if abs(lo - base) > #", value: 12000, approved: 12000),
    Pin(file: "TimelineView", code: "private(set) var settled = #", value: Double(Density.initial), approved: 2),
    Pin(file: "TimelineView", code: "private let last = #", value: Double(Density.last), approved: 6),
    Pin(file: "TimelineView", code: "gap: l >= 4 ? # :", value: Density.gap(4), approved: 0),
    Pin(file: "TimelineView", code: "gaps(l) ? # : group == .day", value: 68, approved: 68),
    Pin(file: "TimelineView", code: "group == .day ? # : group == .month", value: 54, approved: 54),
    Pin(
      file: "TimelineView", code: "deadline: .now() + #) { [weak self] in self?.rest() }\n      return",
      value: GridTimes.restRetry, approved: 0.2),
    Pin(file: "TimelineView", code: "deadline: .now() + #) { [weak self] in self?.rest() }\n    }", value: GridTimes.rest, approved: 0.12),
    Pin(file: "TimelineView", code: "Policy.reduced ? 0.02 : #)", value: GridTimes.zoomFade, approved: 0.24),
    Pin(file: "TimelineView", code: "dt / (Policy.reduced ? # :", value: GridTimes.zoomFadeReduced, approved: 0.02),
    Pin(file: "TimelineView", code: "|| waited > # ||", value: GridTimes.zoomWait, approved: 0.45),
    Pin(file: "TimelineView", code: "if t < # && !zooming", value: GridTimes.zoomWaitSettled, approved: 0.5),
    Pin(file: "TimelineView", code: "x.add(fadeIn(from: o, #)", value: GridTimes.zoomFade, approved: 0.24),
    Pin(file: "TimelineView", code: "on ? Motion.base : #)", value: GridTimes.datesOut, approved: 0.1),
    Pin(file: "TimelineView", code: "holder.minimumPressDuration = #", value: GridTimes.hold, approved: 0.38),
    Pin(file: "TimelineView", code: "presser.minimumPressDuration = #", value: GridTimes.press, approved: 0.07),
    Pin(file: "TimelineView", code: "let edge = #", value: 110, approved: 110),
    Pin(file: "TimelineView", code: "setOffset(offset + pulling * # * dt)", value: 1500, approved: 1500),
    Pin(file: "TimelineView", code: "asyncAfter(deadline: .now() + #) {\n        was.opacity = 0", value: GridTimes.denseKeep, approved: 0.45),
    Pin(file: "Thumbs", code: "c.totalCostLimit = # << 20", value: Double(SmallSquares.budget >> 20), approved: 64),
    Pin(file: "Thumbs", code: "private let budget = # << 20", value: 192, approved: 192),
    Pin(file: "Thumbs", code: "let c = Thumbs.context(64, #)", value: Double(SmallSquares.side), approved: 64),
    Pin(file: "Overview", code: "c.totalCostLimit = # << 20", value: Double(Covers.budget >> 20), approved: 96),
    Pin(file: "Pages", code: "max(2, Int(# / g.pitch))", value: 170, approved: 170),
    Pin(file: "Fingers", code: "CACurrentMediaTime() - endedAt < #", value: GridTimes.twoFingers, approved: 0.3),
    Pin(file: "Scrubber", code: "now - lastMove < #)", value: GridTimes.scrubHide, approved: 1.2),
    Pin(file: "Scrubber", code: "t - rolledAt < # {", value: GridTimes.rollEvery, approved: 0.1),
    Pin(file: "Scrubber", code: "a.duration = #\n", value: GridTimes.roll, approved: 0.14),
    Pin(file: "Scrubber", code: "UIView.animate(withDuration: #,", value: GridTimes.tint, approved: 0.2),
    Pin(file: "Scrubber", code: "private let count = #", value: 120, approved: 120),
    Pin(file: "Model", code: "now() + max(#, 1 -", value: GridTimes.titleRest, approved: 0.32),
    Pin(file: "Model", code: "now() + max(0.32, # -", value: GridTimes.titleApart, approved: 1),
    Pin(file: "Model", code: "CACurrentMediaTime() - rangeAt > # {", value: GridTimes.titleLong, approved: 1.4),
    Pin(file: "Model", code: "now - titleAt < # {", value: GridTimes.monthEvery, approved: 0.12),
    Pin(file: "Tiles", code: "a.duration = #\n          m.add", value: GridTimes.uploaded, approved: 1.4),
    Pin(file: "Viewer", code: "zoom.maximumZoomScale = #", value: Approved.Viewer.zoom, approved: 5),
    Pin(file: "Viewer", code: "let s = max(#, max(view.bounds.width", value: Approved.Viewer.doubleTap, approved: 2.5),
    Pin(file: "Viewer", code: "t.y > view.bounds.height * # ||", value: Approved.Viewer.closeAt, approved: 0.12),
    Pin(file: "Viewer", code: "* 0.12 || v.y > #)", value: Approved.Viewer.closeSpeed, approved: 900),
    Pin(file: "Viewer", code: "let on = v.y < -# ||", value: Approved.Viewer.detailsSpeed, approved: 600),
    Pin(file: "Viewer", code: "(info.value > # && v.y", value: Approved.Viewer.detailsAt, approved: 0.35),
    Pin(file: "Viewer", code: "view.bounds.height : view.bounds.height * # }", value: Approved.Viewer.panel, approved: 0.56),
    Pin(file: "Shell", code: "head: geo.safeAreaInsets.top + #, foot", value: Approved.Shell.head, approved: 78),
    Pin(file: "Shell", code: "geo.safeAreaInsets.bottom + # +", value: Approved.Shell.foot, approved: 20),
    Pin(file: "Shell", code: "overviewHead: geo.safeAreaInsets.top + #)", value: Approved.Shell.overviewHead, approved: 88),
    Pin(file: "Shell", code: "Scrim(height: geo.safeAreaInsets.top + #)", value: Approved.Shell.scrim, approved: 92),
    Pin(file: "Shell", code: ".frame(width: #, height: 48)", value: Approved.Shell.pillWidth, approved: 412),
    Pin(file: "Shell", code: ".frame(width: 412, height: #)", value: Approved.Shell.pillHeight, approved: 48),
    Pin(file: "Shell", code: "static let height: CGFloat = #", value: Approved.Shell.pill, approved: 56),
    Pin(file: "Shell", code: ".frame(width: #, height: 38)", value: Approved.Shell.avatar, approved: 38),
    Pin(file: "Shell", code: "Task.sleep(for: .seconds(#))\n      withAnimation", value: Approved.Shell.syncPatience, approved: 0.4),
    Pin(file: "Shell", code: ".padding(.bottom, #)\n  }\n}\n\nstruct Overlay", value: Approved.Shell.toastBottom, approved: 128),
    Pin(file: "Shell", code: "t.undo == nil ? # : 5", value: Approved.Toast.seconds, approved: 2.5),
    Pin(file: "Shell", code: "t.undo == nil ? 2.5 : #)", value: Approved.Toast.withUndo, approved: 5),
    Pin(file: "Lists", code: "surface.hero ? # : 0", value: Approved.Hero.height, approved: 320),
    Pin(file: "Lists", code: "max(0, y) * #)", value: Approved.Hero.parallax, approved: 0.35),
    Pin(file: "Memories", code: ".clamped(3, 15) : #", value: Approved.Memory.photo, approved: 5),
    Pin(file: "Memories", code: ".clamped(#, 15)", value: Approved.Memory.videoShortest, approved: 3),
    Pin(file: "Memories", code: ".clamped(3, #)", value: Approved.Memory.videoLongest, approved: 15)
  ]

  @Test(arguments: pins)
  func isThePrototypes(_ p: Pin) {
    #expect(p.value == p.approved, "the prototype had \(p.approved), here it is \(p.value)")
  }

  @Test func constantsThatTheGridUses() {
    #expect(Density.cells == [400, 132, 80, 57, 36, 27, 11])
    #expect(Density.groups == [.day, .day, .day, .month, .month, .year, .year])
    #expect(ThumbTier.allCases.map(\.side) == [120, 320, 720])
    #expect(Thumbs.budget >> 20 == 192 && GridLayout.rowsPerPage(62) == 2 && GridLayout.rowsPerPage(23) == 7)
    #expect([0, 30, 43, 44, 133, 134].map { Density.tier($0, 3) } == [0, 0, 0, 1, 1, 2])
    #expect(Density.radius(48) == 0 && Density.radius(108) == 8 && Density.radius(300) == 8)
    let d = Density(), h = Density(headings: true)
    #expect(
      (0...6).map { d.flows($0) } == [true, true, true, true, true, true, true]
        && (0...6).map { d.chips($0) } == [false, false, false, true, true, true, true])
    #expect(
      (0...6).map { h.flows($0) } == [false, false, false, true, true, true, false]
        && (0...6).map { h.gaps($0) } == [false, false, false, false, false, false, true])
    #expect((0...6).map { h.chips($0) } == [false, false, false, true, true, true, false])
    // Always odd, so a pinch on the middle has a middle to go to at every level.
    #expect((0...Density.last).map { Density.columns($0, width: 402) } == [1, 3, 5, 7, 11, 15, 37])
    for w in [320.0, 375, 402, 440, 667, 820, 1024, 1366] {
      #expect((0...Density.last).allSatisfy { Density.columns($0, width: w) % 2 == 1 }, "\(w)")
    }
    #expect(Density.columns(0, width: 820) == 3 && Density.columns(1, width: 200) == 3)
  }
}

#if canImport(UIKit)
/// The same for what only exists with UIKit.
@MainActor struct PinnedGridTests {
  @Test func grid() {
    #expect(LevelLayer.reach == 12000 && GridView.readable == 5 && GridView.edge == 110 && GridView.pull == 1500)
  }
}
#endif
