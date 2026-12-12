import CoreAPI
import CoreModel
import Testing
@testable import UITimeline

struct LayoutTests {
  private func layout(
    _ index: TimelineIndex, _ l: Int, _ s: Screen, headings: Bool = false, rtl: Bool = false, lead: Int = 0
  ) -> GridLayout {
    Density(headings: headings).layout(l, index, width: s.width, top: s.head, bottom: s.foot, rtl: rtl, lead: lead)
  }

  @Test(arguments: [0, 1, 2, 3, 4, 5, 6], [false, true])
  func everyPhotoIsFoundWhereItIsDrawn(_ l: Int, _ headings: Bool) {
    let index = Make.days([3, 1, 40, 7, 260, 2, 19, 1, 1, 90])
    for s in Screen.all {
      for rtl in [false, true] {
        for lead in headings ? [0] : [0, 1, 5, 17, 100, 1000] {
          let g = layout(index, l, s, headings: headings, rtl: rtl, lead: lead)
          var lastY = -1e9
          for i in 0..<index.size {
            let x = g.left(i) + g.cell / 2, y = g.top(i) + g.cell / 2
            #expect(g.at(x, y, exact: true) == i)
            #expect(x > 0 && x < s.width && y >= lastY && y > s.head - 0.001 && y < g.height - s.foot)
            lastY = y
          }
          #expect(g.height - s.foot - (lastY + g.cell / 2) < g.pitch, "nothing is below the last row")
        }
      }
    }
  }

  /// One photo a row at its own shape when the list knows shapes, as the system's Photos has its nearest level; a pinch
  /// stretches it there from squares, and every point finds the photo drawn there, at every stretch.
  @Test(arguments: [false, true])
  func theNearestLevelShowsEachPhotoAtItsShape(_ headings: Bool) {
    let made = Make.days([3, 1, 4])
    let s = made.snapshot
    // Wide, tall, unknown (a square), and so on.
    let shapes: [UInt16] = (0..<s.count).map { [3072, 6144, 0, 4096][$0 % 4] }
    let index = TimelineIndex(IndexSnapshot(
      version: 1, keysLow: s.keysLow, days: s.days, colors: s.colors, flags: s.flags, sectionStarts: s.sectionStarts, shapes: shapes))
    let phone = Screen(name: "phone", width: 402, height: 874, head: 120, foot: 100)
    let g = layout(index, 0, phone, headings: headings)
    #expect(g.shaped && g.cols == 1 && g.stretch == 1)
    #expect((0..<4).map { g.cellHeight($0) } == [402 * 0.75, 402 * 1.5, g.cell, g.cell])
    for t in [0.0, 0.3, 1] {
      g.stretch(to: t)
      var below = -1e9
      for i in 0..<index.size {
        let top = g.top(i), tall = g.cellHeight(i)
        #expect(top >= below, "in order, never over the one before")
        #expect(g.at(g.cell / 2, top + tall / 2, exact: true) == i)
        below = top + tall
      }
      #expect(abs(g.height - phone.foot - (below + g.gap)) < 0.001, "the list ends below its last photo")
    }
    g.stretch(to: 0)
    #expect((0..<index.size).allSatisfy { g.cellHeight($0) == g.cell }, "squares at the start of the stretch")
    // Without shapes, or with more than one a row, nothing changes.
    #expect(!layout(made, 0, phone).shaped && !layout(index, 1, phone).shaped && !layout(index, 0, Screen.all.last!).shaped)
  }

  @Test func noTwoPhotosShareACell() {
    let index = Make.days([30, 4, 61])
    for l in 0...Density.last {
      let g = layout(index, l, Screen.all[0], lead: 9)
      var seen = Set<Int>()
      for i in 0..<index.size { #expect(seen.insert(g.slot(i)).inserted && g.slot(i) >= g.lead) }
    }
  }

  /// Every photo is in exactly one page, in order, and a page is a block of whole rows.
  @Test(arguments: [3, 4, 5], [false, true])
  func pagesCoverTheSectionOnce(_ l: Int, _ headings: Bool) {
    let index = Make.days([900, 2, 340])
    for lead in headings ? [0] : [0, 3, 60, 333] {
      let g = layout(index, l, Screen.all[0], headings: headings, lead: lead)
      var next = 0
      for s in 0..<g.sections {
        #expect(next == g.starts[s])
        var b = 0
        while b * g.rowsPerPage < g.rows(s) {
          let p = g.page(section: s, b)
          if p.until > p.first {
            #expect(p.first == next)
            #expect(abs(g.top(p.first) - p.top) < 0.001)
            #expect(p.skip == (b == 0 ? g.lead % g.cols : 0))
            next = p.until
          }
          b += 1
        }
        #expect(next == g.end(s))
      }
    }
  }

  @Test func startingElsewhereIsTheSameAsMakingItSo() {
    let index = Make.index(5000)
    for l in 0...Density.last {
      let a = layout(index, l, Screen.all[0])
      for n in [0, 1, a.cols - 1, a.cols, a.cols * a.rowsPerPage + 2, -3] {
        let b = a.starting(at: n), c = layout(index, l, Screen.all[0], lead: n)
        #expect(b.lead == c.lead && b.height == c.height)
        for i in stride(from: 0, to: 5000, by: 97) { #expect(b.top(i) == c.top(i) && b.left(i) == c.left(i)) }
      }
    }
  }

  @Test func anEmptyListHasNoPhotosAndNoHeight() {
    for l in 0...Density.last {
      for headings in [false, true] {
        let g = layout(.empty, l, Screen.all[0], headings: headings)
        #expect(g.at(10, 10) == -1 && g.sections == 0 && g.first == (headings && l == Density.last ? g.header : 0))
      }
    }
  }

  @Test func monthsAndYearsStartWhereTheyDo() {
    let index = Make.index(20_000)
    var months: [Int] = [], years: [Int] = []
    for i in 0..<index.size {
      if i == 0 || index.month(i) != index.month(i - 1) { months.append(i) }
      if i == 0 || index.month(i) / 12 != index.month(i - 1) / 12 { years.append(i) }
    }
    #expect(index.monthStarts == months && index.yearStarts == years)
  }

  @Test func keysAreFoundAndOnlyThose() {
    let high = IndexSnapshot(
      version: 1, keysHigh: [1, 2, 2], keysLow: [7, 7, 8], days: [3, 3, 2], colors: [0, 1, 2], flags: [0, 0, 0])
    let t = TimelineIndex(high)
    #expect(t.find(RowKey(high: 2, low: 7)) == 1 && t.find(RowKey(high: 1, low: 8)) == nil)
    #expect(high.position(of: RowKey(high: 2, low: 8)) == 2 && high.position(of: RowKey(low: 7)) == nil)
    // The same low word under many high ones, as after a reset.
    let alike = TimelineIndex(
      IndexSnapshot(
        version: 1, keysHigh: (1...8).map { $0 }, keysLow: [Int64](repeating: 5, count: 8), days: [Int32](repeating: 1, count: 8),
        colors: [UInt32](repeating: 0, count: 8), flags: [UInt32](repeating: 0, count: 8)
      ))
    for h in 1...400 { #expect(alike.find(RowKey(high: Int64(h), low: 5)) == (h <= 8 ? h - 1 : nil)) }
    let big = Make.index(200_000)
    for i in stride(from: 0, to: 200_000, by: 1371) { #expect(big.find(big.key(i)) == i) }
    #expect(big.find(RowKey(low: 200_001)) == nil && big.find(RowKey(high: 1, low: 1)) == nil)
    #expect(TimelineIndex.empty.find(RowKey(low: 1)) == nil)
  }

  @Test func otherTilesShareThePlaces() {
    let a = Make.index(1000), s = a.snapshot
    let b = TimelineIndex(s.with(version: 2, colors: s.colors, flags: s.flags.map { $0 ^ 4 }), after: a)
    #expect(b.find(a.key(500)) == 500 && b.dayStarts == a.dayStarts)
    let c = TimelineIndex(
      IndexSnapshot(version: 3, keysLow: s.keysLow.reversed(), days: s.days, colors: s.colors, flags: s.flags), after: a)
    #expect(c.find(a.key(500)) == 499)
  }

  @Test func days() {
    for d in stride(from: -40_000, to: 60_000, by: 13) {
      let c = Day.civil(d)
      #expect(Day.from(c.y, c.m, c.d) == d && (1...Day.length(c.y, c.m)).contains(c.d))
    }
    #expect(Day.weekday(Day.from(2026, 12, 1)) == 2)
  }

  /// Given the days on screen, then the line, the years under it and the whole line read in the language's own order and form,
  /// never put together by hand: American English puts the month first, German its day with a point, and a range across
  /// years names each year once, with its own day.
  @Test func theTimeOnScreen() {
    func words(_ locale: String) -> DateText { DateText(locale: .init(identifier: locale), today: Make.today) }
    // The languages' thin spaces around a dash, as plain spaces, so the expectations can be read.
    func plain(_ s: String) -> String { s.replacingOccurrences(of: "\u{2009}", with: " ").replacingOccurrences(of: "\u{202F}", with: " ") }
    func r(_ w: DateText, _ a: (Int, Int, Int), _ b: (Int, Int, Int), _ by: Grouping) -> [String] {
      let x = w.range(Day.from(a.0, a.1, a.2), Day.from(b.0, b.1, b.2), by)
      return [x.main, x.under, x.whole].map(plain)
    }
    let us = words("en_US")
    #expect(r(us, (2024, 3, 9), (2024, 3, 9), .day) == ["March 9", "2024", "March 9, 2024"], "no weekday: one day is as long as several")
    #expect(r(us, (2024, 3, 2), (2024, 3, 9), .day) == ["March 2 – 9", "2024", "March 2 – 9, 2024"])
    #expect(r(us, (2023, 12, 30), (2024, 1, 2), .day) == ["Dec 30, 2023 – Jan 2, 2024", "", "Dec 30, 2023 – Jan 2, 2024"])
    #expect(r(us, (2024, 1, 12), (2026, 1, 21), .day)[2] == "Jan 12, 2024 – Jan 21, 2026", "it read 12 Jan – 21 Jan 2024 – 2026")
    #expect(r(us, (2024, 3, 2), (2024, 3, 9), .month) == ["March", "2024", "March 2024"])
    #expect(r(us, (2024, 1, 2), (2024, 3, 9), .month) == ["Jan – Mar", "2024", "Jan – Mar 2024"])
    #expect(r(us, (2019, 1, 2), (2024, 3, 9), .year) == ["2019 – 2024", "", "2019 – 2024"])
    #expect(r(us, (2024, 3, 9), (2024, 1, 2), .month) == ["Jan – Mar", "2024", "Jan – Mar 2024"], "oldest first")
    #expect(us.long(Make.today) == "Tuesday, December 1" && us.long(Day.from(2025, 1, 5)) == "Sun, January 5, 2025")
    #expect(us.month(2026 * 12 + 10) == "November 2026")
    let de = words("de_DE")
    #expect(r(de, (2024, 3, 2), (2024, 3, 9), .day) == ["2.–9. März", "2024", "2.–9. März 2024"])
    #expect(r(de, (2024, 1, 12), (2026, 1, 21), .day)[2] == "12. Jan. 2024 – 21. Jan. 2026")
    #expect(de.long(Make.today) == "Dienstag, 1. Dezember" && de.long(Day.from(2025, 1, 5)) == "So., 5. Januar 2025")
  }
}
