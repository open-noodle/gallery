import CoreAPI
import CoreModel
import Testing
@testable import UITimeline

/// From three photos a row to one at its own shape: every row is one frame, in which one photo gives way to another.
struct MorphRowsTests {
  /// Wide, tall, unknown (a square), square, a panorama and twice as tall as wide.
  private static let index: TimelineIndex = {
    let s = Make.index(900).snapshot, shapes: [UInt16] = [3072, 6144, 0, 4096, 1024, 8192]
    return TimelineIndex(IndexSnapshot(
      version: 1, keysLow: s.keysLow, days: s.days, colors: s.colors, flags: s.flags, sectionStarts: s.sectionStarts,
      shapes: (0..<s.count).map { shapes[$0 % 6] }))
  }()
  private static let phone = Screen(name: "phone", width: 402, height: 874, head: 120, foot: 100)

  /// The two levels and the rows between them with the photo at `position` held `f` of the way to three a row.
  private func at(_ f: Double, _ position: Int, headings: Bool, rtl: Bool)
    -> (rows: MorphRows, near: GridLayout, pn: Pinch.Placed, far: GridLayout, pf: Pinch.Placed)
  {
    let s = Self.phone
    var leads = [Int](repeating: 0, count: Density.last + 1)
    let layout = { (l: Int) in
      Density(headings: headings).layout(l, Self.index, width: s.width, top: s.head, bottom: s.foot, rtl: rtl, lead: leads[l])
    }
    let g = layout(1), y = min(s.height / 2, g.top(position) + g.cell / 2)
    var p = Pinch(
      anchor: Self.index.key(position), position: position, y: y, fingerX: g.left(position) + g.cell / 2, topShowing: position < 3)
    leads = p.align(1, layout)
    let near = layout(0), far = layout(1), pitches = (0...Density.last).map { layout($0).pitch }, pitch = Pinch.pitch(f, pitches)
    let pn = p.place(f, near, 0, near, far, pitch, height: s.height, foot: s.foot)
    let pf = p.place(f, far, 1, near, far, pitch, height: s.height, foot: s.foot)
    return (MorphRows(near: near, pn, far: far, pf, anchor: position, f: f, height: s.height), near, pn, far, pf)
  }

  @Test(arguments: [false, true], [false, true])
  func noFrameReachesIntoAnother(_ headings: Bool, _ rtl: Bool) {
    for position in [0, 1, 450, 451, 899] {
      for f in [0.99, 0.6, 0.31, 0.29, 0.2, 0.12, 0.1, 0.05, 0.01, 0.001] {
        let m = at(f, position, headings: headings, rtl: rtl).rows, rows = m.rows.sorted { $0.top < $1.top }
        #expect(m.width < m.step && rows.contains { $0.comes == position })
        for (up, down) in zip(rows, rows.dropFirst()) { #expect(up.top + up.tall < down.top, "at \(f) around \(position)") }
        let held = rows.firstIndex { $0.comes == position } ?? 0
        for (k, row) in rows.enumerated() { if let i = row.comes { #expect(i == position + k - held) } }
        if rows.indices.contains(held) { #expect(rows[held].photos[m.middle] == position, "the pinched photo stays") }
      }
    }
  }

  /// The photos only fade: until they have, each frame is the stretching grid's, all of one size and evenly apart.
  @Test func framesStayWhilePhotosFade() {
    for f in [0.3, 0.25, 0.2, 0.15, 0.12] {
      let a = at(f, 451, headings: false, rtl: false), rows = a.rows.rows.sorted { $0.top < $1.top }
      #expect(abs(a.rows.fade - (0.3 - f) / 0.18) < 1e-9)
      #expect(Set(rows.map { Int(($0.tall * 100).rounded()) }).count == 1)
      let apart = zip(rows, rows.dropFirst()).map { $1.top - $0.top }
      #expect(apart.allSatisfy { abs($0 - apart[0]) < 1e-6 })
      #expect(abs(a.rows.width - a.far.cell * a.pf.scale) < 1e-9)
    }
    #expect(at(0.5, 451, headings: false, rtl: false).rows.fade == 0)
  }

  /// At the end every frame is the nearest level's own, so nothing moves when that takes over.
  @Test(arguments: [false, true], [false, true])
  func endsWhereTheNearestLevelHasThem(_ headings: Bool, _ rtl: Bool) {
    for position in [0, 1, 451, 899] {
      let a = at(0, position, headings: headings, rtl: rtl)
      #expect(a.rows.fade == 1)
      #expect(abs(a.rows.left - a.pn.x) < 1e-6 && abs(a.rows.width - a.near.cell * a.pn.scale) < 1e-6)
      for row in a.rows.rows {
        guard let i = row.comes else { continue }
        #expect(abs(row.top - (a.pn.y + a.near.top(i) * a.pn.scale)) < 1e-6)
        #expect(abs(row.tall - a.near.cellHeight(i) * a.pn.scale) < 1e-6)
      }
    }
  }
}
