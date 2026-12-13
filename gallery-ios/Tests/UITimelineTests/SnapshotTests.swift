import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import UITimeline

/// The first-day test of the timeline without a screen: at 20,000 photos (200,000 with `GALLERY_BENCHMARK`), at every density,
/// whatever happens to the list, what stands on screen stands still.
struct SnapshotTests {
  /// Laid out a dozen times in each of 147 cases: at 200,000 that alone took 87 s of the suite. Nothing in the rules depends on
  /// the count once pages, months and years repeat, which they do long before 20,000.
  static let size = ProcessInfo.processInfo.environment["GALLERY_BENCHMARK"] == nil ? 20_000 : 200_000
  static let big = Make.index(size)
  /// The library of the first-day test, for what is about its cost.
  static let full = Make.index(200_000)

  struct Case: CustomTestStringConvertible {
    let change: Change, level: Int, headings: Bool, rtl: Bool
    var testDescription: String { "\(change) at \(level)\(headings ? " with headings" : "")\(rtl ? " right to left" : "")" }
  }

  static let cases = Change.allCases.flatMap { c in
    (0...Density.last).flatMap { l in
      [
        Case(change: c, level: l, headings: false, rtl: false), Case(change: c, level: l, headings: true, rtl: false),
        Case(change: c, level: l, headings: false, rtl: true)
      ]
    }
  }

  private struct Seen {
    let x: Double, y: Double, at: Int
  }

  private func onScreen(_ g: GridLayout, _ offset: Double, _ s: Screen) -> [RowKey: Seen] {
    var out: [RowKey: Seen] = [:]
    let a = g.at(0, offset), b = g.at(s.width - 1, offset + s.height)
    for i in a...b where g.top(i) + g.cell > offset { out[g.index.key(i)] = Seen(x: g.left(i), y: g.top(i) - offset, at: i) }
    return out
  }

  @Test(arguments: cases)
  func whatIsOnScreenStaysThere(_ c: Case) {
    for s in Screen.all {
      let d = Density(headings: c.headings)
      func layout(_ i: TimelineIndex, _ lead: Int) -> GridLayout {
        d.layout(c.level, i, width: s.width, top: s.head, bottom: s.foot, rtl: c.rtl, lead: lead)
      }
      // Whole years under their headings: 20,000 photos are three of them, all on screen with the one that changes.
      let big = !d.flows(c.level) && Density.groups[c.level] == .year ? Self.full : Self.big
      for (lead, at) in [(0, 0.31), (5, 0.5), (2, 0.97), (333, 0.6)] {
        let old = layout(big, c.headings ? 0 : lead)
        let offset = ((old.height - s.height) * at).rounded() + 0.25
        let top = old.at(0, offset + s.head)
        let new = c.change.apply(big, at: top)
        let p = Place.plan(old, new, offset: offset, head: s.head, height: s.height) { layout(new, $0) }
        let g = layout(new, p.lead)
        let was = onScreen(old, offset, s), now = onScreen(g, p.offset, s)

        if c.change == .reset {
          // No key is left; the time on screen is.
          #expect(abs(new.day(g.at(0, p.offset + s.head)) - big.day(top)) <= 1)
          #expect(p.lead == old.lead, "pages stay cut where they were")
          continue
        }
        let held = try! #require(p.held.flatMap { k in was[k].map { (k, $0) } })
        let then = try! #require(now[held.0])
        #expect(abs(then.y - held.1.y) < 0.001, "the held photo keeps its height")
        if !c.headings || !old.flow == false { #expect(abs(then.x - held.1.x) < 0.001, "and its cell") }

        var still = 0, moved = 0
        for (k, b) in was {
          guard let n = now[k] else { continue }
          if abs(n.x - b.x) < 0.001 && abs(n.y - b.y) < 0.001 { still += 1 } else { moved += 1 }
        }
        switch c.change {
        case .insertOne, .insertMany, .merge, .deleteAbove:
          if old.flow || c.change == .merge {
            #expect(moved == 0 && still > was.count * 9 / 10, "\(s.name) \(at): \(moved) moved, \(still) stood")
          }
          // Sections that the change did not touch stand too.
          if !old.flow { #expect(moved == 0, "\(s.name)") }
        case .deleteOnScreen, .reorder:
          // What comes before the photo that went stands; the rest closes up by one cell.
          for (k, b) in was where b.at < top + 7 && b.at >= top {
            if let n = now[k] { #expect(abs(n.x - b.x) < 0.001 && abs(n.y - b.y) < 0.001) }
          }
          #expect(still >= 7 || was.count < 12)
        case .reset: break
        }
      }
    }
  }

  /// A dense page is a picture. When it shows the same photos in the same cells it must not be drawn again.
  @Test(arguments: [3, 4, 5], [Change.insertOne, .insertMany, .merge, .deleteAbove])
  func pagesSurvive(_ l: Int, _ change: Change) {
    let s = Screen.all[0], d = Density()
    func layout(_ i: TimelineIndex, _ lead: Int) -> GridLayout {
      d.layout(l, i, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: lead)
    }
    let old = layout(Self.big, 7), offset = old.height * 0.4
    let new = change.apply(Self.big, at: old.at(0, offset + s.head))
    let g = layout(new, Place.plan(old, new, offset: offset, head: s.head, height: s.height) { layout(new, $0) }.lead)
    let first = old.slot(old.at(0, offset)) / old.cols / old.rowsPerPage,
      last = old.slot(old.at(0, offset + s.height)) / old.cols / old.rowsPerPage
    #expect(last > first)
    for b in first...last {
      let span = old.page(section: 0, b), page = Page(old, span, 3)
      let i = try! #require(new.find(page.keys[0]))
      let there = g.page(section: 0, g.slot(i) / g.cols / g.rowsPerPage)
      #expect(there.first == i && page.shows(new, there))
    }
  }

  @Test func theTopStaysTheTop() {
    let s = Screen.all[0], d = Density(),
      old = d.layout(2, Self.big, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: 0)
    for offset in [0.0, 1, -60] {
      let new = Change.insertMany.apply(Self.big, at: 0)
      let p = Place.plan(old, new, offset: offset, head: s.head, height: s.height) {
        d.layout(2, new, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: $0)
      }
      #expect(p == Place(held: nil, lead: 0, offset: offset))
    }
  }

  /// Near the top the first row is on screen and starts at the edge; what is held keeps its height.
  @Test func nearTheTopTheFirstRowIsWhole() {
    let s = Screen.all[0], d = Density()
    func layout(_ i: TimelineIndex, _ lead: Int) -> GridLayout {
      d.layout(2, i, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: lead)
    }
    let old = layout(Self.big, 0), new = Change.insertOne.apply(Self.big, at: 0)
    let p = Place.plan(old, new, offset: 40, head: s.head, height: s.height) { layout(new, $0) }
    #expect(p.lead == 0)
    let g = layout(new, 0), k = try! #require(p.held.flatMap { new.find($0) })
    #expect(abs((g.top(k) - p.offset) - (old.top(Self.big.find(new.key(k))!) - 40)) < 0.001)
  }

  @Test func bothEndsStayInsideAndStretchIsKept() {
    let s = Screen.all[0], d = Density()
    func layout(_ i: TimelineIndex, _ lead: Int) -> GridLayout {
      d.layout(2, i, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: lead)
    }
    let old = layout(Self.big, 0), end = old.height - s.height
    let keys = Array(Self.big.snapshot.keysLow.prefix(Self.size * 3 / 4)), days = Array(Self.big.snapshot.days.prefix(Self.size * 3 / 4))
    let new = Make.index(keys, days, version: 2)
    let p = Place.plan(old, new, offset: end, head: s.head, height: s.height) { layout(new, $0) }
    #expect(p.offset <= layout(new, p.lead).height - s.height)
    let q = Place.plan(old, Self.big, offset: end + 33, head: s.head, height: s.height) { layout(Self.big, $0) }
    #expect(abs(q.offset - end - 33) < 0.001)
  }

  /// The photo at the top goes: its neighbor in the same row keeps its own cell, one from further down takes the place.
  @Test func theHeldPhotoGoes() {
    let s = Screen.all[0], d = Density()
    func layout(_ i: TimelineIndex, _ lead: Int) -> GridLayout {
      d.layout(2, i, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: lead)
    }
    let old = layout(Self.big, 3), offset = old.height * 0.5, top = old.at(0, offset + s.head)
    for (n, cell) in [(1, top + 1), (old.cols * 3, top)] {
      var keys = Self.big.snapshot.keysLow, days = Self.big.snapshot.days
      keys.removeSubrange(top..<top + n)
      days.removeSubrange(top..<top + n)
      let new = Make.index(keys, days, version: 2)
      let p = Place.plan(old, new, offset: offset, head: s.head, height: s.height) { layout(new, $0) }
      let g = layout(new, p.lead), i = new.find(Self.big.key(top + n))!
      #expect(p.held == Self.big.key(top + n))
      #expect(abs(g.left(i) - old.left(cell)) < 0.001 && abs(g.top(i) - p.offset - (old.top(cell) - offset)) < 0.001, "\(n)")
    }
    // Nothing after it is left: the one before stays where it is.
    let keys = Array(Self.big.snapshot.keysLow.prefix(top)), days = Array(Self.big.snapshot.days.prefix(top))
    let new = Make.index(keys, days, version: 2)
    let p = Place.plan(old, new, offset: offset, head: s.head, height: s.height) { layout(new, $0) }
    #expect(p.held == Self.big.key(top - 1))
  }

  /// The same photos shifted by a cell are another picture.
  @Test func aPageIsItsPhotosInTheirCells() {
    let s = Screen.all[0], small = Make.days([400])
    func layout(_ lead: Int) -> GridLayout {
      Density().layout(3, small, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: lead)
    }
    let g = layout(2), page = Page(g, g.page(section: 0, 0), 3)
    let same = g.page(section: 0, 0)
    #expect(page.shows(small, same))
    #expect(!page.shows(small, .init(first: same.first, until: same.until, skip: 1, top: same.top)))
    #expect(!page.shows(small, .init(first: same.first, until: same.until - 1, skip: same.skip, top: same.top)))
    #expect(!page.shows(small, .init(first: same.first + 1, until: same.until + 1, skip: same.skip, top: same.top)))
  }

  /// A photo whose date changes leaves the screen; the screen does not go with it.
  @Test func theHeldPhotoLeavesAlone() {
    let s = Screen.all[0], d = Density()
    func layout(_ i: TimelineIndex, _ lead: Int) -> GridLayout {
      d.layout(2, i, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: lead)
    }
    let old = layout(Self.big, 0), offset = old.height * 0.5, top = old.at(0, offset + s.head)
    var keys = Self.big.snapshot.keysLow, days = Self.big.snapshot.days
    let k = keys.remove(at: top)
    days.remove(at: top)
    keys.insert(k, at: 0)
    days.insert(days[0], at: 0)
    let new = Make.index(keys, days, version: 2)
    let p = Place.plan(old, new, offset: offset, head: s.head, height: s.height) { layout(new, $0) }
    #expect(abs(p.offset - offset) < old.pitch * 2)
    // The one open in the viewer is followed.
    let f = Place.plan(old, new, offset: offset, head: s.head, height: s.height, prefer: Self.big.key(top)) { layout(new, $0) }
    #expect(f.held == Self.big.key(top) && f.offset < s.height)
  }

  @Test func emptyAndTiny() {
    let s = Screen.all[0], d = Density()
    for n in [1, 2, 5] {
      let small = Make.index(n)
      for l in 0...Density.last {
        let old = d.layout(l, small, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: 0)
        for c in Change.allCases {
          let new = c.apply(small, at: 0)
          let p = Place.plan(old, new, offset: 0, head: s.head, height: s.height) {
            d.layout(l, new, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: $0)
          }
          #expect(p.offset == 0)
        }
      }
    }
    #expect(Place.survivor(of: 0, .empty, Self.big).position == 0 && Place.survivor(of: 9, Self.big, .empty).found == false)
  }

  // MARK: pinching

  @Test(arguments: Change.allCases, [0.2, 0.5, 0.8])
  func thePinchedPhotoKeepsItsPlace(_ change: Change, _ part: Double) {
    var news: [TimelineIndex] = []
    for s in Screen.all {
      for settled in 0...Density.last {
        for rtl in [false, true] {
          let d = Density()
          var leads = [Int](repeating: 0, count: Density.cells.count)
          func layout(_ l: Int, _ i: TimelineIndex) -> GridLayout {
            d.layout(l, i, width: s.width, top: s.head, bottom: s.foot, rtl: rtl, lead: leads[l])
          }
          let g = layout(settled, Self.big), offset = g.height * 0.4
          let at = g.at(s.width * part, offset + s.height * 0.45)
          // From where this level has the fingers: built from another level's place, the photo that goes can be this one's.
          news = [change.apply(Self.big, at: at - 10)]
          var p = Pinch(
            anchor: Self.big.key(at), position: at, y: g.top(at) - offset + g.cell / 2, fingerX: s.width * part, topShowing: false
          )
          leads = p.align(settled) { layout($0, Self.big) }
          let before = (0...Density.last).map { layout($0, Self.big) }
          let pitches = before.map(\.pitch)
          let new = news[settled % news.count]
          for zoom in stride(from: 0.0, through: Double(Density.last), by: 0.37) {
            let a = Int(zoom), b = min(Density.last, a + 1)
            let pitch = Pinch.pitch(zoom, pitches)
            func center(_ p: Pinch, _ g: [GridLayout], _ l: Int) -> (Double, Double) {
              let q = p.place(zoom, g[l], l, g[a], g[b], pitch, height: s.height, foot: s.foot)
              return (
                q.x + (g[l].left(p.position) + g[l].cell / 2) * q.scale, q.y + (g[l].top(p.position) + g[l].cell / 2) * q.scale
              )
            }
            let ca = center(p, before, a), cb = center(p, before, b)
            // The same photo, in the same place, at the same size, in both densities.
            #expect(abs(ca.1 - p.y) < 0.001 && abs(cb.1 - p.y) < 0.001)
            // Columns are counted from the left, so centers agree to the gaps between the photos.
            #expect(abs(ca.0 - cb.0) < 1.01, "\(s.name) \(settled) \(zoom)")

            // The list changes under the fingers.
            var q = p
            let was = leads
            leads = q.move(to: new, from: Self.big) { before[$0] }
            let after = (0...Density.last).map { layout($0, new) }
            leads = was
            for l in [a, b] {
              let x = center(p, before, l), y = center(q, after, l)
              #expect(abs(x.0 - y.0) < 0.001 && abs(x.1 - y.1) < 0.001, "\(s.name) \(settled) \(zoom) \(l)")
            }
            if change != .reset { #expect(q.anchor == p.anchor) }
          }
        }
      }
    }
  }

  @Test func aPinchNeverPullsTheEndsOffTheEdge() {
    let s = Screen.all[0], d = Density()
    for (where_, offset) in [("top", 0.0), ("bottom", 1.0)] {
      var leads = [Int](repeating: 0, count: Density.cells.count)
      func layout(_ l: Int) -> GridLayout {
        d.layout(l, Self.big, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: leads[l])
      }
      let g = layout(2), at = (g.height - s.height) * offset
      let i = g.at(200, at + s.height * 0.5)
      var p = Pinch(anchor: Self.big.key(i), position: i, y: g.top(i) - at + g.cell / 2, fingerX: 200, topShowing: offset == 0)
      leads = p.align(2, layout)
      let all = (0...Density.last).map(layout), pitches = all.map(\.pitch)
      for zoom in stride(from: 0.0, through: Double(Density.last), by: 0.31) {
        let a = Int(zoom), b = min(Density.last, a + 1), pitch = Pinch.pitch(zoom, pitches)
        for l in [a, b] {
          let q = p.place(zoom, all[l], l, all[a], all[b], pitch, height: s.height, foot: s.foot)
          if where_ == "top" {
            #expect(q.y + all[l].first * q.scale <= s.head + 0.001)
          } else {
            #expect(q.y + (all[l].height - s.foot) * q.scale >= s.height - s.foot - 0.001)
          }
        }
      }
      if where_ == "top" { #expect(leads.allSatisfy { $0 == 0 }) }
    }
  }

  @Test func zoomAndPitchAreEachOthersInverse() {
    let pitches = [402.0, 134, 81, 62, 37, 23, 12]
    for z in stride(from: 0.0, through: 6, by: 0.13) { #expect(abs(Pinch.zoom(Pinch.pitch(z, pitches), pitches) - z) < 1e-9) }
    #expect(Pinch.zoom(500, pitches) == 0 && Pinch.zoom(1, pitches) == 6)
    #expect(
      Pinch.target(1.4, 0) == 1 && Pinch.target(1.4, 12) == 2 && Pinch.target(1.4, -12) == 1 && Pinch.target(0, -12) == 0
        && Pinch.target(6, 12) == 6)
    #expect(Pinch.speed(1, 2, pitches) < 0 && Pinch.speed(1e9, 2, pitches) == -12 && Pinch.speed(.nan, 2, pitches) == 0)
  }

  // MARK: cost

  /// Numbers of this Mac in a debug build, only to see when something becomes a thousand times slower.
  @Test func aNewSnapshotCostsLittle() {
    let s = Screen.all[0], d = Density(), clock = ContinuousClock()
    let old = d.layout(2, Self.full, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: 0)
    let new = Change.insertOne.apply(Self.full, at: 0)
    let t = clock.measure {
      _ = Place.plan(old, new, offset: 200_000, head: s.head, height: s.height) {
        d.layout(2, new, width: s.width, top: s.head, bottom: s.foot, rtl: false, lead: $0)
      }
    }
    #expect(t < .milliseconds(50))
  }
}
