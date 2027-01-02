import Testing
@testable import CoreModel

/// A drop over many layouts. The edits, the gap, resizing and autoscroll are the cases of
/// `gallery-android/fixtures/search_layout` (`SearchLayoutFixtureTests`).
struct SearchLayoutEditingTests {
  private let all: (SearchWidgetID) -> Bool = { _ in true }

  /// Given a drag that ends with no gap move since the last frame, then the dropped layout is the one the gap showed: the same
  /// frames, in packed reading order.
  @Test func aDropKeepsWhatTheGapShowed() {
    for seed in 0..<300 {
      var n = seed
      func random(_ m: Int) -> Int {
        n = (n &* 1_103_515_245 &+ 12_345) & 0x7FFF_FFFF
        return (n >> 4) % m
      }
      let entries = SearchWidgetID.allCases.mixed(&n).map { id in
        let sizes = id.descriptor.sizes
        return WidgetEntry(id, sizes[random(sizes.count)])
      }
      let lifted = random(entries.count), at = random(entries.count)
      let showed = SearchLayout.inserting(entries, lifted: lifted, at: at)
      var layout = SearchLayout(entries: entries)
      layout.arrange(showed, all)
      let frames = { (e: [WidgetEntry]) in Set(SearchLayout.pack(e).map { "\($0.id) \($0.row),\($0.column)" }) }
      #expect(frames(layout.drawn(all)) == frames(showed), "seed \(seed)")
    }
  }
}

extension Array {
  /// A deterministic shuffle for the property tests.
  fileprivate func mixed(_ seed: inout Int) -> [Element] {
    var copy = self
    for i in stride(from: copy.count - 1, to: 0, by: -1) {
      seed = (seed &* 1_103_515_245 &+ 12_345) & 0x7FFF_FFFF
      copy.swapAt(i, (seed >> 4) % (i + 1))
    }
    return copy
  }
}
