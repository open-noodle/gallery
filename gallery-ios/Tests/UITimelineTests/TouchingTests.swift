import CoreModel
import Testing
@testable import UITimeline

/// Past seven a row photos touch each other, as in the system's Photos.
struct TouchingTests {
  private func layout(_ index: TimelineIndex, _ l: Int, _ s: Screen, rtl: Bool = false, lead: Int = 0) -> GridLayout {
    Density().layout(l, index, width: s.width, top: s.head, bottom: s.foot, rtl: rtl, lead: lead)
  }

  @Test func photosTouchPastSevenARow() {
    let index = Make.index(500), phone = Screen.all[0]
    for l in 0...Density.last {
      let g = layout(index, l, phone)
      #expect(g.gap == (g.cols > 7 ? 0 : 2), "\(g.cols) a row")
      #expect(abs(Double(g.cols) * g.pitch - g.gap - phone.width) < 1e-9, "both edges meet the screen's")
    }
  }

  /// Every pixel of a page belongs to one photo: none shows what is behind, and no two share one, as cells are drawn at once.
  @Test(arguments: [4, 5, 6], [2.0, 3])
  func aPageHasNoLineBetweenPhotos(_ l: Int, _ scale: Double) {
    let index = Make.index(4000)
    for s in Screen.all {
      for (rtl, lead) in [(false, 0), (true, 3)] {
        let g = layout(index, l, s, rtl: rtl, lead: lead), p = Page(g, g.page(section: 0, 1), scale)
        var drawn = [UInt8](repeating: 0, count: p.width * p.height)
        for n in p.keys.indices {
          let r = p.pixels(n)
          for y in r.y..<r.y + r.height { for x in r.x..<r.x + r.width { drawn[y * p.width + x] += 1 } }
        }
        // A width that rounding made a pixel wider ends off the screen.
        let across = Int((s.width * scale).rounded())
        #expect((0..<p.height).allSatisfy { y in (0..<across).allSatisfy { drawn[y * p.width + $0] == 1 } }, "\(s.name)")
      }
    }
  }
}
