import Foundation
import GalleryImages
import Testing
import UIMotion
@testable import UITimeline

/// The numbers of spec 5 that the owner approved, read from the prototype's sources and not from the spec. A number that
/// moves there or here fails; a change is a change of feel and goes to the owner.
struct PinnedTests {
  struct Pin: CustomTestStringConvertible {
    let file: String
    /// Everything up to the number, and after it, as it stands in the prototype. `#` is the number.
    let code: String
    let value: Double
    var testDescription: String { "\(file): \(code)" }
  }

  static let pins: [Pin] = [
    Pin(file: "TimelineView", code: "private let PAGED = #", value: Double(Density.paged)),
    Pin(file: "TimelineView", code: "fast = pace > # ||", value: 5),
    Pin(file: "TimelineView", code: "if abs(lo - base) > #", value: 12000),
    Pin(file: "TimelineView", code: "private(set) var settled = #", value: Double(Density.initial)),
    Pin(file: "TimelineView", code: "private let last = #", value: Double(Density.last)),
    Pin(file: "TimelineView", code: "gap: l >= 4 ? # :", value: 1),
    Pin(file: "TimelineView", code: "gaps(l) ? # : group == .day", value: 68),
    Pin(file: "TimelineView", code: "group == .day ? # : group == .month", value: 54),
    Pin(
      file: "TimelineView", code: "deadline: .now() + #) { [weak self] in self?.rest() }\n      return",
      value: GridTimes.restRetry),
    Pin(file: "TimelineView", code: "deadline: .now() + #) { [weak self] in self?.rest() }\n    }", value: GridTimes.rest),
    Pin(file: "TimelineView", code: "Policy.reduced ? 0.02 : #)", value: GridTimes.zoomFade),
    Pin(file: "TimelineView", code: "dt / (Policy.reduced ? # :", value: GridTimes.zoomFadeReduced),
    Pin(file: "TimelineView", code: "|| waited > # ||", value: GridTimes.zoomWait),
    Pin(file: "TimelineView", code: "if t < # && !zooming", value: GridTimes.zoomWaitSettled),
    Pin(file: "TimelineView", code: "x.add(fadeIn(from: o, #)", value: GridTimes.zoomFade),
    Pin(file: "TimelineView", code: "on ? Motion.base : #)", value: GridTimes.datesOut),
    Pin(file: "TimelineView", code: "holder.minimumPressDuration = #", value: GridTimes.hold),
    Pin(file: "TimelineView", code: "presser.minimumPressDuration = #", value: GridTimes.press),
    Pin(file: "TimelineView", code: "let edge = #", value: 110),
    Pin(file: "TimelineView", code: "setOffset(offset + pulling * # * dt)", value: 1500),
    Pin(file: "TimelineView", code: "asyncAfter(deadline: .now() + #) {\n        was.opacity = 0", value: GridTimes.denseKeep),
    Pin(file: "Thumbs", code: "c.totalCostLimit = # << 20", value: Double(SmallSquares.budget >> 20)),
    Pin(file: "Thumbs", code: "private let budget = # << 20", value: 192),
    Pin(file: "Thumbs", code: "let c = Thumbs.context(64, #)", value: Double(SmallSquares.side)),
    Pin(file: "Overview", code: "c.totalCostLimit = # << 20", value: Double(Covers.budget >> 20)),
    Pin(file: "Pages", code: "max(2, Int(# / g.pitch))", value: 170),
    Pin(file: "Fingers", code: "CACurrentMediaTime() - endedAt < #", value: GridTimes.twoFingers),
    Pin(file: "Scrubber", code: "now - lastMove < #)", value: GridTimes.scrubHide),
    Pin(file: "Scrubber", code: "t - rolledAt < # {", value: GridTimes.rollEvery),
    Pin(file: "Scrubber", code: "a.duration = #\n", value: GridTimes.roll),
    Pin(file: "Scrubber", code: "UIView.animate(withDuration: #,", value: GridTimes.tint),
    Pin(file: "Scrubber", code: "private let count = #", value: 120),
    Pin(file: "Model", code: "now() + max(#, 1 -", value: GridTimes.titleRest),
    Pin(file: "Model", code: "now() + max(0.32, # -", value: GridTimes.titleApart),
    Pin(file: "Model", code: "CACurrentMediaTime() - rangeAt > # {", value: GridTimes.titleLong),
    Pin(file: "Model", code: "now - titleAt < # {", value: GridTimes.monthEvery),
    Pin(file: "Tiles", code: "a.duration = #\n          m.add", value: GridTimes.uploaded),
    Pin(file: "Viewer", code: "zoom.maximumZoomScale = #", value: Approved.Viewer.zoom),
    Pin(file: "Viewer", code: "let s = max(#, max(view.bounds.width", value: Approved.Viewer.doubleTap),
    Pin(file: "Viewer", code: "t.y > view.bounds.height * # ||", value: Approved.Viewer.closeAt),
    Pin(file: "Viewer", code: "* 0.12 || v.y > #)", value: Approved.Viewer.closeSpeed),
    Pin(file: "Viewer", code: "let on = v.y < -# ||", value: Approved.Viewer.detailsSpeed),
    Pin(file: "Viewer", code: "(info.value > # && v.y", value: Approved.Viewer.detailsAt),
    Pin(file: "Viewer", code: "view.bounds.height : view.bounds.height * # }", value: Approved.Viewer.panel),
    Pin(file: "Shell", code: "head: geo.safeAreaInsets.top + #, foot", value: Approved.Shell.head),
    Pin(file: "Shell", code: "geo.safeAreaInsets.bottom + # +", value: Approved.Shell.foot),
    Pin(file: "Shell", code: "overviewHead: geo.safeAreaInsets.top + #)", value: Approved.Shell.overviewHead),
    Pin(file: "Shell", code: "Scrim(height: geo.safeAreaInsets.top + #)", value: Approved.Shell.scrim),
    Pin(file: "Shell", code: ".frame(width: #, height: 48)", value: Approved.Shell.pillWidth),
    Pin(file: "Shell", code: ".frame(width: 412, height: #)", value: Approved.Shell.pillHeight),
    Pin(file: "Shell", code: "static let height: CGFloat = #", value: Approved.Shell.pill),
    Pin(file: "Shell", code: ".frame(width: #, height: 38)", value: Approved.Shell.avatar),
    Pin(file: "Shell", code: "Task.sleep(for: .seconds(#))\n      withAnimation", value: Approved.Shell.syncPatience),
    Pin(file: "Shell", code: ".padding(.bottom, #)\n  }\n}\n\nstruct Overlay", value: Approved.Shell.toastBottom),
    Pin(file: "Shell", code: "t.undo == nil ? # : 5", value: Approved.Toast.seconds),
    Pin(file: "Shell", code: "t.undo == nil ? 2.5 : #)", value: Approved.Toast.withUndo),
    Pin(file: "Lists", code: "surface.hero ? # : 0", value: Approved.Hero.height),
    Pin(file: "Lists", code: "max(0, y) * #)", value: Approved.Hero.parallax),
    Pin(file: "Memories", code: ".clamped(3, 15) : #", value: Approved.Memory.photo),
    Pin(file: "Memories", code: ".clamped(#, 15)", value: Approved.Memory.videoShortest),
    Pin(file: "Memories", code: ".clamped(3, #)", value: Approved.Memory.videoLongest)
  ]

  static func source(_ file: String) throws -> String {
    let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
      .deletingLastPathComponent()
    return try String(contentsOf: root.appendingPathComponent("prototypes/native-ios/Sources/\(file).swift"), encoding: .utf8)
  }

  /// The numbers that stand where `#` does.
  static func numbers(_ code: String, in text: String) throws -> [Double] {
    let parts = code.components(separatedBy: "#").map { NSRegularExpression.escapedPattern(for: $0) }
    let pattern = try NSRegularExpression(pattern: parts.joined(separator: "([0-9_]+(?:\\.[0-9]+)?)"))
    let all = NSRange(text.startIndex..., in: text)
    return pattern.matches(in: text, range: all).compactMap { m in
      Range(m.range(at: 1), in: text).flatMap { Double(text[$0].replacingOccurrences(of: "_", with: "")) }
    }
  }

  @Test(arguments: pins)
  func isThePrototypes(_ p: Pin) throws {
    let found = try Self.numbers(p.code, in: Self.source(p.file))
    #expect(!found.isEmpty, "not found in the prototype")
    #expect(found.allSatisfy { $0 == p.value }, "the prototype has \(found), here it is \(p.value)")
  }

  @Test func constantsThatTheGridUses() throws {
    #expect(Density.cells == [400, 132, 80, 57, 36, 27, 11])
    #expect(try Self.source("TimelineView").contains("private let cells: [Double] = [400, 132, 80, 57, 36, 27, 11]"))
    #expect(Density.groups == [.day, .day, .day, .month, .month, .year, .year])
    #expect(try Self.source("TimelineView").contains("[.day, .day, .day, .month, .month, .year, .year]"))
    #expect(ThumbTier.allCases.map(\.side) == [120, 320, 720])
    #expect(try Self.source("Thumbs").contains("sides: [CGFloat] = [120, 320, 720]"))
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

  @Test func theReaderCanFail() throws {
    #expect(try Self.numbers("edge = #", in: "let edge = 110.0").first == 110)
    #expect(try Self.numbers("edge = #", in: "let side = 110.0").isEmpty)
    #expect(try Self.numbers("a(#) ", in: "a(1) a(2) ") == [1, 2])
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
