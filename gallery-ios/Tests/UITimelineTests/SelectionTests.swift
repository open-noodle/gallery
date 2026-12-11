import CoreModel
import Testing
@testable import UITimeline

struct SelectionTests {
  private let index = Make.index(3000)
  private func keys(_ r: Range<Int>) -> Set<RowKey> { Set(r.map { index.key($0) }) }

  @Test func aSweepSelectsWhatItCrossesAndGivesBackWhatItLeaves() {
    var s = GridSelection()
    _ = s.set(index.key(105), true)
    #expect(s.begin(100, on: true, index) == [index.key(100)])
    #expect(Set(s.sweep(to: 110, index) ?? []) == keys(101..<111).subtracting(keys(105..<106)))
    #expect(s.sweep(to: 110, index) == nil)
    #expect(Set(s.sweep(to: 103, index) ?? []) == keys(104..<111).subtracting(keys(105..<106)), "105 was selected before")
    #expect(s.chosen == keys(100..<104).union(keys(105..<106)))
    _ = s.sweep(to: 98, index)
    #expect(s.chosen == keys(98..<101).union(keys(105..<106)))
    s.end()
    #expect(s.sweep(to: 50, index) == nil)
  }

  @Test func aSweepFromASelectedPhotoTakesOut() {
    var s = GridSelection()
    _ = s.toggle(10..<30, index)
    _ = s.begin(15, on: false, index)
    _ = s.sweep(to: 40, index)
    #expect(s.chosen == keys(10..<15))
    _ = s.sweep(to: 20, index)
    #expect(s.chosen == keys(10..<15).union(keys(21..<30)), "40 was not selected before, 21 was")
    _ = s.cancel()
    #expect(s.chosen == keys(10..<30))
  }

  @Test func aSectionIsAllOrNothing() {
    var s = GridSelection()
    _ = s.set(index.key(3), true)
    #expect(s.toggle(0..<5, index).count == 4 && s.chosen == keys(0..<5))
    #expect(s.toggle(0..<5, index).count == 5 && s.chosen.isEmpty)
  }

  @Test func everythingHasNoLimit() {
    let big = SnapshotTests.full
    var s = GridSelection()
    s.all(big)
    #expect(s.chosen.count == 200_000)
  }

  @Test(arguments: Change.allCases)
  func survivesASnapshot(_ c: Change) {
    var s = GridSelection()
    _ = s.toggle(200..<260, index)
    let new = c.apply(index, at: 210)
    let r = s.adopt(new, from: index)
    let gone = Set((200..<260).map { index.key($0) }.filter { new.find($0) == nil })
    #expect(r.vanished == gone && r.flipped.isEmpty)
    #expect(s.chosen == keys(200..<260).subtracting(gone))
    if c == .reset { #expect(s.chosen.isEmpty) }
    if c == .deleteOnScreen { #expect(gone.count == 1) }
  }

  /// The finger stays down while the list changes: the sweep goes on from the photo it started at.
  @Test func aSweepGoesOnThroughASnapshot() {
    var s = GridSelection()
    _ = s.begin(300, on: true, index)
    _ = s.sweep(to: 320, index)
    let new = Change.insertMany.apply(index, at: 300)
    let r = s.adopt(new, from: index)
    #expect(r.vanished.isEmpty && r.flipped.isEmpty && s.sweeping && s.chosen == keys(300..<321))
    _ = s.sweep(to: 300 + 137 + 4, new)
    #expect(s.chosen == keys(300..<305))

    // A photo inside it goes, another comes into it.
    var t = GridSelection()
    _ = t.begin(300, on: true, index)
    _ = t.sweep(to: 310, index)
    var k = index.snapshot.keysLow, d = index.snapshot.days
    k[305] = 777_777
    d[305] = d[304]
    let other = Make.index(k, d)
    let q = t.adopt(other, from: index)
    #expect(q.vanished == [index.key(305)] && q.flipped == [RowKey(low: 777_777)])
    #expect(t.chosen == keys(300..<311).subtracting([index.key(305)]).union([RowKey(low: 777_777)]))

    // One in it gets another date: it stays selected, also when the finger goes on and comes back.
    var v = GridSelection()
    _ = v.begin(300, on: true, index)
    _ = v.sweep(to: 310, index)
    k = index.snapshot.keysLow
    d = index.snapshot.days
    let moved = k.remove(at: 305)
    d.remove(at: 305)
    k.append(moved)
    d.append(d[d.count - 1])
    let later = Make.index(k, d)
    _ = v.adopt(later, from: index)
    #expect(v.chosen == keys(300..<311))
    _ = v.sweep(to: 330, later)
    _ = v.sweep(to: 300, later)
    #expect(v.chosen == [index.key(300), RowKey(low: moved)])

    // The photo it reached, or the one it started at, gets another date: it never reaches across the library.
    for far in [310, 300] {
      var w = GridSelection()
      _ = w.begin(300, on: true, index)
      _ = w.sweep(to: 310, index)
      k = index.snapshot.keysLow
      d = index.snapshot.days
      let away = k.remove(at: far)
      d.remove(at: far)
      k.append(away)
      d.append(d[d.count - 1])
      _ = w.adopt(Make.index(k, d), from: index)
      #expect(w.chosen == keys(300..<311) && w.sweeping == (far == 310))
    }

    // The photo it started at changes places with one further on: nothing is taken out again.
    var x = GridSelection()
    _ = x.begin(300, on: true, index)
    _ = x.sweep(to: 302, index)
    k = index.snapshot.keysLow
    d = index.snapshot.days
    k.swapAt(300, 304)
    let swapped = Make.index(k, d)
    _ = x.adopt(swapped, from: index)
    #expect(x.chosen.isSuperset(of: keys(300..<303)))
    var y = GridSelection()
    _ = y.begin(349, on: true, index)
    _ = y.sweep(to: 348, index)
    k = index.snapshot.keysLow
    k.swapAt(344, 348)
    let other2 = Make.index(k, d)
    let was = y.chosen
    _ = y.adopt(other2, from: index)
    _ = y.sweep(to: 348, other2)
    #expect(y.chosen.isSuperset(of: was), "upwards, two photos")
    _ = x.sweep(to: 303, swapped)
    #expect(x.chosen.isSuperset(of: keys(300..<303)))

    // Upwards: a photo goes, the rest closes up, and another one is under the finger that did not move.
    var z = GridSelection()
    _ = z.begin(320, on: true, index)
    _ = z.sweep(to: 310, index)
    k = index.snapshot.keysLow
    d = index.snapshot.days
    k.remove(at: 305)
    d.remove(at: 305)
    let closed = Make.index(k, d)
    _ = z.adopt(closed, from: index)
    #expect(z.stand(at: 310, closed).isEmpty && z.chosen == keys(310..<321))
    _ = z.sweep(to: 308, closed)
    #expect(z.chosen == keys(309..<321))
    _ = z.sweep(to: 315, closed)
    #expect(z.chosen == keys(316..<321), "the finger came back over it")

    // Where it started goes: it ends, what it chose stays.
    var u = GridSelection()
    _ = u.begin(300, on: true, index)
    _ = u.sweep(to: 310, index)
    k = index.snapshot.keysLow
    k.remove(at: 300)
    d = index.snapshot.days
    d.remove(at: 300)
    _ = u.adopt(Make.index(k, d), from: index)
    #expect(!u.sweeping && u.chosen == keys(301..<311))
  }
}

@MainActor struct RollerTests {
  /// A clock that only goes when told to.
  final class Clock {
    var now = 100.0
    var due: [(Double, () -> Void)] = []
    func run(_ s: Double) {
      let end = now + s
      while let k = due.indices.filter({ due[$0].0 <= end }).min(by: { due[$0].0 < due[$1].0 }) {
        let d = due.remove(at: k)
        now = max(now, d.0)
        d.1()
      }
      now = end
    }
  }

  final class World {
    let clock = Clock()
    var at = 0
    var shown: [(Double, String)] = []
    lazy var roller = TitleRoller(
      now: { self.clock.now }, after: { s, f in self.clock.due.append((self.clock.now + s, f)) },
      read: { self.at < 0 ? nil : TimeRange(main: "\(self.at)", under: "", day: self.at) },
      show: { self.shown.append((self.clock.now, $0?.main ?? "-")) }
    )
    func scroll(_ to: Int) {
      at = to
      roller.update(force: false)
    }
  }

  @Test func rollsOnceItRests() {
    let w = World()
    w.roller.update(force: true)
    #expect(w.shown.map(\.1) == ["0"])
    w.clock.run(1.3)
    // Moving: each place replaces what was due.
    for k in 1...5 {
      w.scroll(k)
      w.clock.run(0.02)
    }
    #expect(w.shown.count == 1)
    w.clock.run(0.25)
    #expect(w.shown.count == 1)
    w.clock.run(0.1)
    #expect(w.shown.map(\.1) == ["0", "5"])
  }

  @Test func neverTwiceWithinASecond() {
    let w = World()
    w.roller.update(force: true)
    w.scroll(1)
    w.clock.run(0.95)
    #expect(w.shown.count == 1)
    w.clock.run(0.1)
    #expect(w.shown.map(\.1) == ["0", "1"])
  }

  @Test func inALongScrollNowAndThen() {
    let w = World()
    w.roller.update(force: true)
    for k in 1...400 {
      w.scroll(k)
      w.clock.run(0.016)
    }
    let gaps = zip(w.shown, w.shown.dropFirst()).map { $1.0 - $0.0 }
    #expect(gaps.count >= 3 && gaps.allSatisfy { $0 > 1.4 && $0 < 1.45 })
  }

  @Test func nothingToSayIsSaidAtOnce() {
    let w = World()
    w.roller.update(force: true)
    w.scroll(-1)
    #expect(w.shown.map(\.1) == ["0", "-"])
  }

  @Test func monthsAtMostEightASecond() {
    let clock = Clock()
    var at = 0, shown: [Double] = []
    let r = MonthRoller(
      now: { clock.now }, after: { s, f in clock.due.append((clock.now + s, f)) }, read: { at },
      show: { _ in shown.append(clock.now) })
    for k in 1...125 {
      at = k
      r.update(force: false)
      clock.run(0.008)
    }
    #expect((7...9).contains(shown.count) && r.shown >= 124 - 15)
    clock.run(1)
    #expect(r.shown == 125, "the last one always comes")
  }
}

@MainActor struct PeriodTests {
  final class Details: TimelineDetails {
    func detail(_ key: RowKey) -> TileDetail? {
      var d = TileDetail()
      d.place = key.low % 3 == 0 ? "Berlin" : key.low % 3 == 1 ? "Oslo" : nil
      return d
    }
  }

  @Test func everyPhotoIsInOneMonthAndOneYear() {
    let index = Make.index(20_000), details = Details()
    let p = Periods(index, details) { _ in nil }
    for list in [p.months, p.years] {
      #expect(list.first?.start == 0 && list.last?.end == index.size)
      for (a, b) in zip(list, list.dropFirst()) { #expect(a.end == b.start) }
      for x in list {
        #expect(
          (x.start..<x.end).allSatisfy { index.month($0) / (list == p.years ? 12 : 1) == x.month / (list == p.years ? 12 : 1) })
      }
    }
    let m = p.months[3]
    #expect(p.highlights(m, 4).allSatisfy { m.contains($0) } && p.places(m) == "Berlin · Oslo")
  }

  @Test func theSamePictureIsNotTwiceInACard() {
    let index = Make.days([40])
    let p = Periods(index, nil) { _ in [1, 2, 3] }
    #expect(p.highlights(p.months[0], 4).count == 1)
    let q = Periods(index, nil) { [UInt8($0.low)] }
    #expect(q.highlights(q.months[0], 4).count == 4)
  }

  final class Late: TimelineDetails {
    var isKnown = false
    func detail(_ key: RowKey) -> TileDetail? {
      guard isKnown else { return nil }
      var d = TileDetail()
      d.place = "Berlin"
      d.wide = key.low == 0
      return d
    }
  }

  /// What a card shows may come after it was first asked for.
  @Test func whatWasNotKnownYetIsNotKeptAsIfItWere() {
    let index = Make.days([40]), details = Late()
    let p = Periods(index, details) { _ in nil }
    #expect(p.places(p.months[0]) == "" && p.isWaiting)
    _ = p.highlights(p.months[0], 1)
    details.isKnown = true
    p.restart()
    #expect(!p.isWaiting && p.places(p.months[0]) == "Berlin")
    let first = index.key(p.highlights(p.months[0], 1)[0])
    #expect(!p.isWaiting && details.detail(first)?.place == "Berlin")
    // Now it is kept.
    details.isKnown = false
    #expect(p.places(p.months[0]) == "Berlin" && !p.isWaiting)
  }

  @Test func anEmptyListHasNone() {
    let p = Periods(.empty, nil) { _ in nil }
    #expect(p.months.isEmpty && p.years.isEmpty)
  }
}
