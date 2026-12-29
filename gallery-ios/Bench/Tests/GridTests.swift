import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
@testable import GalleryBench
@testable @_spi(Bench) import UITimeline
import SwiftUI
import UIMotion
import XCTest

/// The grid in a window of its own, over 200,000 photos, with what the layers really show.
@MainActor class GridCase: XCTestCase {
  static let account = Account.big(200_000)
  static let source = FixtureSource(account)
  static let first = TimelineIndex(account.snapshot(personal: true))
  var window: UIWindow!
  var grid: GridView!
  let details = FixtureDetails(GridCase.account)

  override func setUp() async throws {
    let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    window = UIWindow(windowScene: scene)
    let c = UIViewController()
    window.rootViewController = c
    window.isHidden = false
    grid = GridView(Thumbs(GridCase.source))
    grid.details = details
    grid.head = 140
    grid.foot = 130
    c.view.backgroundColor = .systemBackground
    c.view.addSubview(grid)
    grid.frame = c.view.bounds
    grid.show(GridCase.first)
    c.view.layoutIfNeeded()
  }

  override func tearDown() async throws {
    GridView.motion = nil
    grid.removeFromSuperview()
    window.isHidden = true
    window = nil
    grid = nil
  }

  func wait(_ s: Double) async { try? await Task.sleep(for: .seconds(s)) }

  /// Somewhere in the middle at a density, everything drawn.
  func settle(_ level: Int, at i: Int = 90_000) async {
    grid.start(at: level)
    grid.jump(i)
    grid.setOffset(grid.offset + 13)
    for _ in 0..<400 where !grid.finished { await wait(0.05) }
    await wait(0.45)
    XCTAssertTrue(grid.finished, "drawn within twenty seconds, on a busy Mac")
  }

  func after(_ move: Change, _ index: TimelineIndex? = nil) -> TimelineIndex {
    move.apply(index ?? grid.index, at: grid.topPosition)
  }

  func picture() -> [UInt8] {
    let f = UIGraphicsImageRendererFormat()
    f.scale = 1
    let img = UIGraphicsImageRenderer(bounds: grid.bounds, format: f).image { _ in
      grid.drawHierarchy(in: grid.bounds, afterScreenUpdates: true)
    }
    guard let d = img.cgImage?.dataProvider?.data, let p = CFDataGetBytePtr(d) else { return [] }
    return Array(UnsafeBufferPointer(start: p, count: CFDataGetLength(d)))
  }

  /// Share of bytes that differ visibly.
  func differ(_ a: [UInt8], _ b: [UInt8], _ by: Int = 12) -> Double {
    guard a.count == b.count, !a.isEmpty else { return 1 }
    var n = 0
    for k in a.indices where abs(Int(a[k]) - Int(b[k])) > by { n += 1 }
    return Double(n) / Double(a.count)
  }
}

/// As in the tests without a screen.
enum Change: String, CaseIterable {
  case insertOne, insertMany, merge, deleteAbove, deleteOnScreen, remove24, reset, reorder

  /// Each photo keeps its shape, as the database's next snapshot says it (the nearest level draws it).
  func apply(_ old: TimelineIndex, at: Int) -> TimelineIndex {
    let s = old.snapshot
    var keys = s.keysLow, high = s.keysHigh ?? [Int64](repeating: 0, count: s.count), days = s.days, colors = s.colors,
      flags = s.flags, shapes = s.shapes
    func remove(_ r: Range<Int>) {
      keys.removeSubrange(r)
      high.removeSubrange(r)
      days.removeSubrange(r)
      colors.removeSubrange(r)
      flags.removeSubrange(r)
      shapes?.removeSubrange(r)
    }
    switch self {
    case .insertOne, .insertMany:
      let n = self == .insertOne ? 1 : 137
      for k in 0..<n {
        keys.insert(Account.fresh(k + 1).low, at: 0)
        high.insert(Int64(s.version), at: 0)
        days.insert(days[0], at: 0)
        colors.insert(colors[0], at: 0)
        flags.insert(TileFlags.onDevice.rawValue, at: 0)
        if let shape = shapes?.first { shapes?.insert(shape, at: 0) }
      }
    case .merge:
      for i in at..<min(s.count, at + 80) { flags[i] = TileFlags([.onServer, .onDevice]).rawValue }
      return TimelineIndex(s.with(version: s.version + 1, colors: colors, flags: flags), after: old)
    case .deleteAbove: remove(5..<28)
    case .deleteOnScreen: remove(at + 11..<at + 12)
    case .remove24: remove(at + 3..<at + 27)
    case .reset: high = high.map { $0 + 1 }
    case .reorder:
      let i = at + 7, k = keys[i], c = colors[i], f = flags[i], shape = shapes?[i]
      remove(i..<i + 1)
      keys.append(k)
      high.append(0)
      days.append(days.last ?? 0)
      colors.append(c)
      flags.append(f)
      if let shape { shapes?.append(shape) }
    }
    let next = IndexSnapshot(
      version: s.version + 1, keysHigh: high, keysLow: keys, days: days, colors: colors, flags: flags, shapes: shapes)
    return TimelineIndex(next, after: old)
  }
}

final class MovingTests: GridCase {
  /// At rest: the held photo does not move by a hair, no layer is made again, no pixel changes.
  func testNothingMovesAtRest() async {
    for level in 0...Density.last {
      for c in [Change.insertOne, .insertMany, .merge, .deleteAbove] {
        await settle(level)
        let next = after(c)
        let spots = grid.spots(), ids = grid.layerIds(), before = picture()
        let tiles = Dictionary(grid.levels[level]!.tiles.values.map { ($0.key, ObjectIdentifier($0)) }) { a, _ in a }
        grid.adopt(next)
        let now = grid.spots(), shown = picture()
        XCTAssertEqual(spots.map(\.key), now.map(\.key), "\(c) \(level)")
        for (a, b) in zip(spots, now) {
          XCTAssertLessThan(hypot(a.center.x - b.center.x, a.center.y - b.center.y), 0.02, "\(c) \(level)")
          XCTAssertTrue(b.pictured || !a.pictured)
        }
        XCTAssertTrue(
          ids.isSubset(of: grid.layerIds()),
          "\(ids.subtracting(grid.layerIds()).count) of \(ids.count) layers were made again: \(c) \(level)")
        for t in grid.levels[level]!.tiles.values where tiles[t.key] != nil {
          XCTAssertEqual(tiles[t.key], ObjectIdentifier(t), "a photo got another layer")
        }
        // A merge changes the marks of the large levels.
        XCTAssertLessThan(differ(before, shown), c == .merge && level < 3 ? 0.02 : 0.0005, "\(c) \(level)")
        await wait(0.3)
        XCTAssertLessThan(differ(before, picture()), c == .merge && level < 3 ? 0.02 : 0.0005, "later: \(c) \(level)")
        XCTAssertTrue(grid.finished)
      }
    }
  }

  /// Something on screen goes or moves: what stands before it stands, the rest is never without a picture.
  func testADeletionClosesUp() async {
    for level in 0...Density.last {
      for c in [Change.deleteOnScreen, .reorder] {
        await settle(level)
        let top = grid.topPosition
        let before = grid.spots()
        let first = (0..<7).map { grid.index.key(top + $0) }
        grid.adopt(after(c))
        let now = grid.spots()
        for k in first {
          guard let a = before.first(where: { $0.key == k }), let b = now.first(where: { $0.key == k }) else { continue }
          XCTAssertLessThan(hypot(a.center.x - b.center.x, a.center.y - b.center.y), 0.02, "\(c) \(level)")
        }
        XCTAssertEqual(
          now.filter { s in !s.pictured && before.contains { $0.key == s.key && $0.pictured } }.count, 0, "\(c) \(level)")
        await wait(1)
        XCTAssertTrue(grid.spots().allSatisfy(\.pictured))
      }
    }
  }

  /// Every key is another one. The first frame shows what was there, and it dissolves; there is never an empty one.
  func testAResetDissolves() async {
    for level in 0...Density.last {
      await settle(level)
      let day = grid.index.day(grid.topPosition), before = picture()
      grid.adopt(after(.reset))
      XCTAssertEqual(grid.index.day(grid.topPosition), day, "the time on screen stays")
      XCTAssertLessThan(differ(before, picture(), 40), 0.1, "first frame at \(level)")
      for _ in 0..<12 {
        await wait(0.06)
        XCTAssertTrue(grid.spots().allSatisfy(\.pictured), "\(level)")
        // The photos are the same ones under new keys, so at no moment may much of the screen look different.
        XCTAssertLessThan(differ(before, picture(), 60), 0.35, "\(level)")
      }
      await wait(1.5)
      XCTAssertTrue(grid.finished)
    }
  }

  /// The scroll view moves on by itself; the list changes under it.
  func testWhileScrolling() async {
    for level in [0, 2, 3, 5] {
      for c in Change.allCases where c != .reset {
        await settle(level)
        for step in 0..<12 {
          grid.scroll.contentOffset.y += 37
          if step == 6 {
            let raw = grid.scroll.contentOffset.y, a = grid.spots()
            grid.adopt(after(c))
            XCTAssertTrue(grid.scroll.contentOffset.y == raw || abs(grid.offset - Double(grid.scroll.contentOffset.y)) < 0.01)
            let b = grid.spots()
            guard let k = grid.heldKey, let x = a.first(where: { $0.key == k }), let y = b.first(where: { $0.key == k }) else {
              XCTFail("nothing held: \(c) \(level)")
              continue
            }
            XCTAssertLessThan(hypot(x.center.x - y.center.x, x.center.y - y.center.y), 0.05, "\(c) \(level)")
          }
          await wait(0.008)
        }
      }
    }
  }

  func testWhilePinching() async {
    for (from, scale) in [(2, 0.7), (4, 1.5), (3, 0.6), (1, 0.5)] {
      for c in Change.allCases {
        await settle(from)
        grid.begin(pinchAt: CGPoint(x: 150, y: 480))
        for _ in 0..<6 {
          grid.pinch(by: pow(scale, 1.0 / 6))
          await wait(0.016)
        }
        await wait(0.4)
        let a = grid.spots(), key = grid.heldKey
        let next = after(c)
        grid.adopt(next)
        let b = grid.spots()
        XCTAssertTrue(grid.zooming)
        if c != .reset, let key, next.find(key) != nil {
          XCTAssertEqual(grid.heldKey, key)
          if let x = a.first(where: { $0.key == key }), let y = b.first(where: { $0.key == key }) {
            XCTAssertLessThan(hypot(x.center.x - y.center.x, x.center.y - y.center.y), 0.05, "\(c) from \(from)")
          } else {
            XCTFail("the pinched photo is not on screen: \(c) from \(from)")
          }
        }
        XCTAssertEqual(
          b.filter { s in !s.pictured && a.contains { $0.key == s.key && $0.pictured } }.count, 0, "\(c) from \(from)")
        // And the pinch goes on.
        for _ in 0..<4 {
          grid.pinch(by: 0.97)
          await wait(0.016)
        }
        grid.endPinch()
        await wait(0.9)
        XCTAssertFalse(grid.zooming)
        XCTAssertTrue(grid.scroll.isScrollEnabled)
        XCTAssertEqual(grid.offset, Double(grid.scroll.contentOffset.y), accuracy: 0.01)
      }
    }
  }

  func testSelectionAndOpenPhotoSurvive() async {
    for level in [2, 4] {
      for c in Change.allCases {
        await settle(level)
        let top = grid.topPosition
        grid.clearSelection()
        for i in [3, 9, 11, 14] { grid.select(grid.index.key(top + i)) }
        let chosen = grid.chosen, open = grid.index.key(top + 6)
        grid.open = open
        var told: Vanished?
        grid.onVanished = { told = $0 }
        let next = after(c)
        grid.adopt(next)
        let gone = chosen.filter { next.find($0) == nil }
        XCTAssertEqual(grid.chosen, chosen.subtracting(gone))
        XCTAssertEqual(told?.selected ?? [], gone, "\(c)")
        // A reset makes every row again; two dozen removed take the open one with them.
        let lost = next.find(open) == nil
        XCTAssertEqual(told?.open, lost ? open : nil, "\(c)")
        if lost { XCTAssertNotNil(told?.instead, "\(c)") }
        if level < Density.paged, c != .reset {
          for t in grid.levels[level]!.tiles.values {
            XCTAssertEqual(t.selected, grid.chosen.contains(t.key))
            XCTAssertEqual(t.isHidden, t.key == open)
          }
        }
        grid.open = nil
      }
    }
  }

  func testASweepGoesOn() async {
    await settle(3)
    let top = grid.topPosition
    let selection = grid.selection
    XCTAssertTrue(selection.chosen.isEmpty)
    _ = grid.selection.begin(top + 20, on: true, grid.index)
    _ = grid.selection.sweep(to: top + 60, grid.index)
    let keys = grid.chosen
    grid.adopt(after(.insertMany))
    XCTAssertEqual(grid.chosen, keys)
    XCTAssertTrue(grid.sweeping)
  }

  /// One finger holds the scrubber; its handle stays under it.
  func testTheScrubberStaysUnderTheFinger() async {
    await settle(2)
    grid.hold(scrubber: true, at: 0.4)
    let at = grid.offset, y = grid.scrubber.fingerY
    grid.adopt(after(.insertMany))
    XCTAssertGreaterThan(grid.offset, at)
    let held = grid.offset
    // The finger did not move, so neither does the place.
    grid.scrubber.finger(.changed, y)
    XCTAssertEqual(grid.offset, held, accuracy: 1)
    XCTAssertTrue(grid.scrubbing)
    grid.hold(scrubber: false)
    XCTAssertFalse(grid.scrubbing)
  }

  func testTheScrollViewsOwnOffsetIsThePlaceAgainAtRest() async {
    await settle(2)
    grid.scroll.setContentOffset(CGPoint(x: 0, y: grid.scroll.contentOffset.y + 300), animated: true)
    await wait(0.1)
    grid.adopt(after(.insertMany))
    await wait(0.8)
    XCTAssertEqual(grid.offset, Double(grid.scroll.contentOffset.y), accuracy: 0.01)
    XCTAssertEqual(grid.scroll.contentInset.top, 0)
    XCTAssertEqual(Double(grid.scroll.contentSize.height), grid.grid.height, accuracy: 0.01)
  }

  /// Far from the top the first row may start part-way; on the way back up it straightens.
  func testTheFirstRowStraightens() async {
    await settle(2)
    grid.adopt(after(.insertOne))
    XCTAssertNotEqual(grid.grid.lead % grid.grid.cols, 0)
    grid.setOffset(0)
    grid.wake()
    for _ in 0..<40 where grid.grid.lead % grid.grid.cols != 0 { await wait(0.1) }
    XCTAssertEqual(grid.grid.lead % grid.grid.cols, 0)
  }

  func testTheTopTakesNewPhotosIn() async {
    grid.start(at: 2)
    await wait(0.6)
    XCTAssertEqual(grid.offset, 0)
    grid.adopt(after(.insertOne))
    XCTAssertEqual(grid.offset, 0)
    XCTAssertEqual(grid.topPosition, 0)
    let flows = grid.levels[2]!.tiles.values.filter { $0.animation(forKey: "flow") != nil || $0.animation(forKey: "in") != nil }
    XCTAssertGreaterThan(flows.count, 8, "the others make room")
  }

  func testEmptyAndBack() async {
    await settle(2)
    grid.select(grid.index.key(90_010))
    var told: Vanished?
    grid.onVanished = { told = $0 }
    grid.adopt(.empty)
    XCTAssertEqual(told?.selected.count, 1)
    XCTAssertTrue(grid.levels.isEmpty && grid.chosen.isEmpty && grid.timeRange == nil && grid.place == nil)
    _ = grid.accessibilityElements
    grid.zoomTo(4)
    grid.jump(3)
    grid.toTop()
    grid.adopt(GridCase.first)
    await wait(0.3)
    XCTAssertGreaterThan(grid.spots().count, 5)
  }

  func testOneTwoThreePhotos() async {
    for n in [1, 2, 3, 7] {
      let s = GridCase.first.snapshot
      let small = TimelineIndex(
        IndexSnapshot(
          version: 1, keysLow: Array(s.keysLow.prefix(n)), days: Array(s.days.prefix(n)), colors: Array(s.colors.prefix(n)),
          flags: Array(s.flags.prefix(n))
        ))
      for headings in [false, true] {
        if headings && n > 3 { continue }
        grid.headings = headings
        grid.show(small)
        for level in 0...Density.last {
          grid.start(at: level)
          await wait(0.02)
          // One a row at the nearest (2d10e6804b4): a phone's screen holds two of them, as it held six of seven two a row.
          XCTAssertTrue(grid.spots().count == n || level == 0 && grid.spots().count == 2, "\(n) at \(level): \(grid.spots().count)")
          _ = grid.accessibilityElements
          _ = grid.timeRange
          _ = grid.yearStarts()
          _ = grid.items(0.99, 1)
        }
        grid.zoomTo(0)
        await wait(0.6)
      }
    }
  }

  /// Nothing the grid started keeps it: not its workers, not its clock.
  func testGoesAway() async {
    weak var gone: GridView?
    weak var pages: Pages?
    weak var thumbs: Thumbs?
    do {
      let t = Thumbs(GridCase.source)
      thumbs = t
      let g = GridView(t)
      g.frame = grid.frame
      grid.superview?.addSubview(g)
      g.show(GridCase.first)
      await wait(0.3)
      gone = g
      pages = g.pageStore
      g.removeFromSuperview()
    }
    for _ in 0..<40 where gone != nil || pages != nil || thumbs != nil { await wait(0.1) }
    XCTAssertNil(gone)
    XCTAssertNil(thumbs)
    XCTAssertNil(pages)
  }

  func testAMemoryWarningLetsThePicturesGo() async {
    await settle(2)
    XCTAssertGreaterThan(grid.thumbs.bytes, 0)
    NotificationCenter.default.post(name: UIApplication.didReceiveMemoryWarningNotification, object: nil)
    XCTAssertEqual(grid.thumbs.bytes, 0)
    await wait(1)
    XCTAssertTrue(grid.spots().allSatisfy(\.pictured), "what is on screen comes back")
  }

  func testRestoresItsPlace() async throws {
    await settle(3)
    let place = try XCTUnwrap(grid.place)
    let g = GridView(Thumbs(GridCase.source))
    g.head = 140
    g.foot = 130
    g.show(GridCase.first, at: place, density: 3)
    g.frame = grid.frame
    grid.superview?.addSubview(g)
    g.layoutIfNeeded()
    XCTAssertEqual(g.place, place)
    XCTAssertEqual(g.settled, 3)
    g.removeFromSuperview()
  }

  /// The safe area comes after the first layout, and a title may grow.
  func testAnotherHeadLeavesPhotosOnTheirSpot() async throws {
    await settle(2)
    let key = grid.index.key(grid.grid.at(0, grid.offset + grid.bounds.height / 3))
    let before = try XCTUnwrap(grid.rect(key))
    grid.head = 201
    XCTAssertEqual(try XCTUnwrap(grid.rect(key)).minY, before.minY, accuracy: 0.5)
    grid.head = 140
    XCTAssertEqual(try XCTUnwrap(grid.rect(key)).minY, before.minY, accuracy: 0.5)
  }

  /// Pictures that could not be had.
  final class Flaky: ThumbnailSource {
    private let lock = NSLock()
    private nonisolated(unsafe) var up = false
    var isUp: Bool {
      get { lock.withLock { up } }
      set { lock.withLock { up = newValue } }
    }

    func square(_ key: RowKey, side: Int) -> ThumbAnswer { isUp ? GridCase.source.square(key, side: side) : .unavailable }
    func hash(_ key: RowKey) -> [UInt8]? { nil }
    func picture(_ key: RowKey, short: Int) async -> CGImage? { nil }
  }

  func testDenseCellsThatFailedAreDrawnWhenTheServerIsBack() async {
    let flaky = Flaky()
    grid.show(GridCase.first, Thumbs(flaky))
    await settle(4)
    let without = picture()
    flaky.isUp = true
    grid.thumbs.retry()
    for _ in 0..<60 where differ(without, picture()) < 0.3 { await wait(0.1) }
    XCTAssertGreaterThan(differ(without, picture()), 0.3)
  }

  func testTilesThatFailedComeWhenTheServerIsBack() async {
    let flaky = Flaky()
    grid.show(GridCase.first, Thumbs(flaky))
    grid.start(at: 2)
    await wait(0.8)
    XCTAssertFalse(grid.spots().contains(where: \.pictured))
    flaky.isUp = true
    grid.thumbs.retry()
    for _ in 0..<60 where !grid.spots().allSatisfy(\.pictured) { await wait(0.1) }
    XCTAssertTrue(grid.spots().allSatisfy(\.pictured))
  }

  /// Knows what it was told of the screen.
  final class Told: ThumbnailSource {
    private let lock = NSLock()
    private nonisolated(unsafe) var said: ([ThumbJob], [ThumbJob]) = ([], [])
    private nonisolated(unsafe) var first: RowKey?
    /// Pages say what is on screen from another thread, a moment after they asked for their first cells.
    private nonisolated(unsafe) var isWatching = true
    func watch(_ on: Bool) { lock.withLock { isWatching = on } }
    var screen: [RowKey] { lock.withLock { said.0.map(\.key) } }
    var then: [RowKey] { lock.withLock { said.1.map(\.key) } }
    /// Asked for before anything was said of the screen it is on.
    var early: RowKey? { lock.withLock { first } }

    func order(_ screen: [ThumbJob], then: [ThumbJob]) { lock.withLock { said = (screen, then) } }
    func square(_ key: RowKey, side: Int) -> ThumbAnswer {
      lock.withLock {
        // Dense pages ask for their cells themselves, and squares for the next density are for later.
        if isWatching, ThumbTier.allCases.contains(where: { $0.side == side }), first == nil, !said.0.contains(where: { $0.key == key }), !said.1.contains(where: { $0.key == key }) { first = key }
      }
      return GridCase.source.square(key, side: side)
    }

    func hash(_ key: RowKey) -> [UInt8]? { nil }
    func picture(_ key: RowKey, short: Int) async -> CGImage? { nil }
  }

  /// What is in view first, as it is read: at every density, after a jump, right to left, and when places shift under it.
  func testTheScreenIsToldAsItIsRead() async throws {
    for rtl in [false, true] {
      let told = Told()
      grid.rtl = rtl
      grid.show(GridCase.first, Thumbs(told))
      for level in 0...Density.last {
        told.watch(level < Density.paged)
        await settle(level)
        func check(_ what: String) async throws {
          let x = try XCTUnwrap(grid.levels[level])
          let keys = (x.first...x.last).map { grid.index.key($0) }
          for _ in 0..<40 where told.screen != keys { await wait(0.05) }
          XCTAssertEqual(told.screen, keys, "\(what) at \(level), right to left: \(rtl)")
        }
        try await check("at rest")
        grid.jump(150_000)
        try await check("after a jump")
        grid.adopt(after(.deleteOnScreen))
        try await check("after a photo on screen went")
        grid.jump(0)
        grid.adopt(after(.insertMany))
        try await check("after photos came at the top")
      }
      XCTAssertNil(told.early, "nothing is asked for before it is said what is on screen")
    }
  }

  /// Only the grid in front answers the status bar.
  func testStatusBar() async {
    grid.inFront = false
    XCTAssertFalse(grid.scroll.scrollsToTop)
    grid.inFront = true
    XCTAssertTrue(grid.scroll.scrollsToTop)
    await settle(2)
    XCTAssertFalse(grid.scrollViewShouldScrollToTop(grid.scroll))
    for _ in 0..<30 where grid.offset > 0 { await wait(0.1) }
    XCTAssertEqual(grid.offset, 0)
  }

  func testPinchKeepsThePhotoUnderTheFingers() async {
    for rtl in [false, true] {
      grid.rtl = rtl
      for (from, to) in [(2, 0.45), (2, 2.2), (4, 2.5), (3, 0.4), (5, 3)] {
        await settle(from)
        let p = CGPoint(x: 120, y: 500)
        grid.begin(pinchAt: p)
        let key = try! XCTUnwrap(grid.heldKey)
        let a = try! XCTUnwrap(grid.spots().first { $0.key == key })
        for _ in 0..<10 {
          grid.pinch(by: pow(to, 0.1))
          if let b = grid.spots().first(where: { $0.key == key }) {
            XCTAssertLessThan(abs(b.center.y - a.center.y), 0.6, "\(from) \(to)")
          }
        }
        grid.endPinch()
        await wait(0.8)
        let i = try! XCTUnwrap(grid.index.find(key))
        XCTAssertEqual(grid.grid.top(i) + grid.grid.cell / 2 - grid.offset, Double(a.center.y), accuracy: 0.6)
        XCTAssertTrue((0.0...Double(grid.bounds.width)).contains(grid.grid.left(i)))
      }
    }
  }

  /// Its base follows the screen, so positions stay small (12,000 points).
  func testLayersStayNearTheScreen() async {
    grid.start(at: 0)
    for f in [0.0, 0.2, 0.9, 1, 0.4] {
      grid.scrub(to: f)
      await wait(0.05)
      for l in grid.levels.values { for t in l.tiles.values { XCTAssertLessThan(abs(t.position.y), 12_000 + 3000) } }
    }
  }
}

final class ModelTests: GridCase {
  /// Search results stand in the page's grid: the page's own lists keep coming and wait, Years, Months and
  /// All read the results, and the page's latest own list comes back at the end.
  func testResultsCoverThePageUntilTheyEnd() {
    let m = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    func index(_ n: Int, from: Int) -> TimelineIndex {
      TimelineIndex(IndexSnapshot(
        version: Int64(from + n), keysLow: (0..<n).map { Int64(from + $0) }, days: (0..<n).map { Int32(20_000 - $0 * 40) },
        colors: Array(repeating: 0, count: n), flags: Array(repeating: 0, count: n)))
    }
    let own = index(10, from: 0), results = index(3, from: 100), newer = index(11, from: 0)
    m.update(own)
    XCTAssertFalse(m.isCovered)
    m.cover(results, fresh: true)
    XCTAssertTrue(m.isCovered && m.index === results)
    XCTAssertEqual(m.index.starts(.month).count, 3, "the results' months")
    m.update(newer)
    XCTAssertTrue(m.index === results, "the page's own list waits")
    m.uncover()
    XCTAssertFalse(m.isCovered)
    XCTAssertTrue(m.index === newer, "the page's latest own list")
    m.update(own)
    XCTAssertTrue(m.index === own)
  }

  /// Results open at the photo the user is at, or the closest in time, under the bar though the page has a tall cover; none
  /// found keeps the place, and at the very top there is none.
  func testResultsOpenWhereTheUserIs() throws {
    func index(_ rows: [Int]) -> TimelineIndex {
      TimelineIndex(IndexSnapshot(
        version: Int64(rows.count), keysLow: rows.map(Int64.init), days: rows.map { Int32(20_000 - $0 / 10) },
        colors: Array(repeating: 0, count: rows.count), flags: Array(repeating: 0, count: rows.count)))
    }
    let m = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    m.attach(grid)
    m.scrubHead = 100
    grid.head = 400
    let own = index(Array(0..<6000))
    m.update(own)
    grid.setOffset(0)
    XCTAssertNil(m.stand, "at the very top")
    grid.setOffset(grid.grid.top(3005) - 90)
    let place = try XCTUnwrap(m.stand), key = place.key
    let y = try XCTUnwrap(grid.rect(key)).minY
    XCTAssertEqual(place.day, 20_000 - 300, "the photos under the bar, not those under the cover's height")

    // Nothing of days 250 to 319: the closest is the last of day 320.
    let results = index(Array(0..<6000).filter { !(2500..<3200).contains($0) })
    m.cover(results, fresh: true, at: place)
    let near = try XCTUnwrap(place.position(in: results))
    XCTAssertEqual(results.day(near), 20_000 - 320)
    XCTAssertEqual(try XCTUnwrap(grid.rect(results.key(near))).minY, 104, accuracy: 40)

    m.cover(index([]), fresh: true, at: place)
    XCTAssertEqual(m.pageSize, 6000)
    m.cover(index(Array(3000..<6000)), fresh: true, at: place)
    m.cover(index(Array(0..<5000)), fresh: true, at: place)
    XCTAssertEqual(try XCTUnwrap(grid.rect(key)).minY, y, accuracy: 0.5, "the photo itself, at its height")
    m.uncover()
    XCTAssertEqual(try XCTUnwrap(grid.rect(key)).minY, y, accuracy: 0.5)
  }

  /// The system folds the tab bar on the way down and opens it only at the top. A way back up by hand asks for it, once it went
  /// a turn in that direction, and only until the system says it is open, the user turns down again or the grid rests: the
  /// next drag down must find the system's own behaviour, or the system ignores that drag. A tremble, a jump, the spring back
  /// from the end and the top ask nothing.
  func testScrollingBackUpByHandOpensTheBar() {
    let m = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    // Every fold long over by the next look (`testTheBarOpensOnlyOnceItHasFolded` has the time).
    var now = 0.0
    m.clock = {
      now += 10
      return now
    }
    m.scrolled(to: 100, byHand: true)
    m.scrolled(to: 900, byHand: true)
    m.barPlaced(folded: true)
    XCTAssertFalse(m.opensBar)
    m.scrolled(to: 890, byHand: true)
    XCTAssertFalse(m.opensBar, "a tremble")
    m.scrolled(to: 860, byHand: true)
    XCTAssertTrue(m.opensBar, "back up by more than a turn")
    m.scrolled(to: 700, byHand: true)
    XCTAssertTrue(m.opensBar)
    m.barPlaced(folded: false)
    XCTAssertFalse(m.opensBar, "open: the system has it again")
    m.scrolled(to: 500, byHand: true)
    XCTAssertFalse(m.opensBar, "nothing asked of a bar that is open")

    m.scrolled(to: 900, byHand: true)
    m.barPlaced(folded: true)
    m.scrolled(to: 860, byHand: true)
    XCTAssertTrue(m.opensBar)
    m.scrolled(to: 870, byHand: true)
    XCTAssertTrue(m.opensBar, "a tremble the other way")
    m.scrolled(to: 900, byHand: true)
    XCTAssertFalse(m.opensBar, "down again: the system folds it")

    m.scrolled(to: 860, byHand: true)
    XCTAssertTrue(m.opensBar)
    m.scrollEnded()
    XCTAssertFalse(m.opensBar, "at rest: whatever comes next is a drag of its own")

    m.scrolled(to: 200, byHand: false)
    XCTAssertFalse(m.opensBar, "a jump up is nobody's way back")
    m.scrolled(to: 180, byHand: true)
    XCTAssertFalse(m.opensBar, "nor the start of one")

    m.scrolled(to: 5000, byHand: true)
    m.scrolled(to: 4900, byHand: true, atEnd: true)
    XCTAssertFalse(m.opensBar, "the spring back from the end")

    m.scrollEnded()
    m.scrolled(to: 2000, byHand: false)
    m.scrolled(to: 600, byHand: false)
    XCTAssertFalse(m.opensBar, "the status bar's way to the top")
    m.scrolled(to: 0, byHand: false)
    XCTAssertTrue(m.opensBar, "at the top it is open, which the system leaves to a drag there")
    m.barPlaced(folded: false)
    m.scrollEnded()

    m.scrolled(to: 0, byHand: true)
    m.scrolled(to: 20, byHand: true)
    m.barPlaced(folded: true)
    m.scrolled(to: 28, byHand: true)
    XCTAssertFalse(m.opensBar, "folded by the system on the way down from the top: left to it")
    m.scrolled(to: 10, byHand: true)
    XCTAssertTrue(m.opensBar, "back up to the top")

    let alone = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    alone.scrolled(to: 900, byHand: true)
    alone.scrolled(to: 1000, byHand: true)
    alone.scrolled(to: 960, byHand: true)
    XCTAssertTrue(alone.opensBar, "without the row nothing says where the bar is: asked anyway, harmless when it is open")
    alone.scrollEnded()
    alone.scrolled(to: 0, byHand: false)
    XCTAssertFalse(alone.opensBar, "but not at the top, where the next drag down would find the bar held open")
  }

  /// Opened while the system still folds it, the bar jumps open and the row of Years, Months and All folds on over it: a way
  /// back up during the fold waits for its end, and is forgotten when the user turns down again or the bar opens anyway.
  func testTheBarOpensOnlyOnceItHasFolded() {
    let m = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    var now = 100.0
    m.clock = { now }
    m.scrolled(to: 600, byHand: true)
    m.scrolled(to: 900, byHand: true)
    m.barPlaced(folded: true)
    now += GridTimes.barFold / 4
    m.scrolled(to: 860, byHand: true)
    XCTAssertFalse(m.opensBar, "still folding")
    m.scrolled(to: 800, byHand: true)
    XCTAssertFalse(m.opensBar)
    now += GridTimes.barFold
    m.foldEnded()
    XCTAssertTrue(m.opensBar, "folded: now it opens")
    m.barPlaced(folded: false)

    m.scrolled(to: 1000, byHand: true)
    m.barPlaced(folded: true)
    m.scrolled(to: 960, byHand: true)
    m.scrolled(to: 1000, byHand: true)
    m.foldEnded()
    XCTAssertFalse(m.opensBar, "turned down again during the fold")

    now += GridTimes.barFold * 2
    m.scrolled(to: 1200, byHand: true)
    m.barPlaced(folded: false)
    m.barPlaced(folded: true)
    m.scrolled(to: 1150, byHand: true)
    m.scrollEnded()
    m.foldEnded()
    XCTAssertTrue(m.opensBar, "a way back up that came to rest during the fold still opens it")

    m.barPlaced(folded: false)
    m.barPlaced(folded: true)
    m.scrolled(to: 1100, byHand: true)
    m.scrolled(to: 1000, byHand: true)
    m.barPlaced(folded: false)
    m.foldEnded()
    XCTAssertFalse(m.opensBar, "opened by the system meanwhile: nothing more")
    now += GridTimes.barFold * 2
    m.barPlaced(folded: true)
    now += GridTimes.barFold * 2
    m.scrolled(to: 900, byHand: true)
    XCTAssertTrue(m.opensBar, "after the fold, at once")
  }

  /// Years, Months and All share a place: a photo, which stays it when the list changes.
  func testThePlaceIsAPhoto() async {
    let m = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    m.update(GridCase.first)
    m.top = 70_000
    let key = m.index.key(70_000)
    m.update(Change.insertMany.apply(m.index, at: 0))
    XCTAssertEqual(m.top, 70_137)
    m.update(Change.deleteAbove.apply(m.index, at: 0))
    XCTAssertEqual(m.index.key(m.top), key)
    let day = m.index.day(m.top)
    m.update(Change.reset.apply(m.index, at: 0))
    XCTAssertEqual(m.index.day(m.top), day, "its photo went: the same day")
    m.update(.empty)
    XCTAssertEqual(m.top, 0)
    XCTAssertNil(m.titleRange)
    XCTAssertEqual(m.titleMonth, -1)
    m.go(.months)
    XCTAssertEqual(m.mode, .all, "there is nothing to group")
    m.update(GridCase.first)
    XCTAssertNotEqual(m.titleMonth, -1)
  }

  /// A timeline opens at the zoom last settled on in any timeline, not at the one kept when the app last went to the
  /// background (albums and spaces once opened far out after Photos had been zoomed in).
  func testATimelineOpensAtTheZoomLastSettledOnAnywhere() async throws {
    let m = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    m.attach(grid)
    m.update(GridCase.first)
    await settle(2)
    grid.zoomTo(4)
    for _ in 0..<100 where grid.zooming || grid.settled != 4 { await wait(0.05) }
    XCTAssertEqual(grid.settled, 4)
    XCTAssertEqual(TimelineModel.openingDensity(kept: 1), 4, "the zoom just settled on, not the kept one")
    grid.zoomTo(1)
    for _ in 0..<100 where grid.zooming || grid.settled != 1 { await wait(0.05) }
    XCTAssertEqual(TimelineModel.openingDensity(kept: 4), 1, "zooming back in counts too")
  }

  func testRestores() async throws {
    let m = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    let place = GridPlace(key: GridCase.first.key(5000), y: 200)
    m.restore(.init(place: place, density: 4, mode: .all))
    m.attach(grid)
    m.update(GridCase.first)
    XCTAssertEqual(grid.settled, 4)
    XCTAssertEqual(try XCTUnwrap(grid.rect(place.key)).minY, 200, accuracy: 0.5)
    // The list came before the screen.
    let n = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    n.restore(.init(place: place, density: 3, mode: .all))
    n.update(GridCase.first)
    n.attach(grid)
    XCTAssertEqual(grid.settled, 3)
    XCTAssertEqual(try XCTUnwrap(grid.rect(place.key)).minY, 200, accuracy: 0.5)
    m.attach(grid)
    let data = try JSONEncoder().encode(m.saved)
    XCTAssertEqual(try JSONDecoder().decode(TimelineModel.Saved.self, from: data), m.saved)
  }
}

extension ModelTests {
  /// Months keep their place and what was selected, of what is still there.
  func testRestoresMonthsAndTheSelection() async throws {
    let key = GridCase.first.key(5000), gone = RowKey(high: 77, low: 1)
    let m = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    m.restore(.init(place: GridPlace(key: key, y: 144), density: 2, mode: .months, selected: [key, gone, GridCase.first.key(5003)]))
    m.update(GridCase.first)
    m.attach(grid)
    XCTAssertEqual(m.mode, .months)
    XCTAssertEqual(m.top, 5000)
    XCTAssertEqual(grid.chosen, [key, GridCase.first.key(5003)])
    XCTAssertEqual(m.selected, 2)
    XCTAssertEqual(m.saved.place?.key, key)
    XCTAssertEqual(m.saved.selected.count, 2)
    grid.selectAll()
    XCTAssertEqual(m.saved.selected, [], "too many to keep")
    // Another list starts from its top, and the next start does not come back to the old one's selection.
    m.update(TimelineIndex(GridCase.account.snapshot(personal: false)), fresh: true)
    XCTAssertEqual(m.selected, 0)
  }
}

final class AccessTests: GridCase {
  private func photos() -> [PhotoElement] { (grid.accessibilityElements ?? []).compactMap { $0 as? PhotoElement } }
  private func headings() -> [HeadingElement] { (grid.accessibilityElements ?? []).compactMap { $0 as? HeadingElement } }

  func testEveryPhotoAtEveryDensity() async {
    for level in 0...Density.last {
      await settle(level)
      let list = photos(), onScreen = grid.spots().filter { $0.center.y > 140 && $0.center.y < grid.bounds.height }
      XCTAssertGreaterThanOrEqual(list.count, onScreen.count * 9 / 10, "\(level)")
      let order = list.compactMap { grid.index.find($0.key) }
      XCTAssertEqual(order, order.sorted(), "in reading order")
      for e in list.prefix(40) {
        XCTAssertTrue(
          e.accessibilityLabel?.hasPrefix("Photo, ") == true || e.accessibilityLabel?.hasPrefix("Video, ") == true
            || e.accessibilityLabel?.hasPrefix("Live Photo, ") == true, e.accessibilityLabel ?? "-")
        XCTAssertTrue(
          e.accessibilityTraits.contains(.image) && e.accessibilityTraits.contains(.button)
            && !e.accessibilityTraits.contains(.selected))
        // About its level's cell: at the furthest (b5082e54a21) 37 to a row on a phone, 9.9 points wide with their gaps.
        XCTAssertGreaterThan(e.accessibilityFrame.width, Density.cells[level] * 0.8, "\(level)")
        XCTAssertEqual(e.accessibilityCustomActions?.map(\.name), ["Select"])
      }
      XCTAssertTrue((grid.accessibilityElements ?? []).last is Scrubber)
    }
  }

  func testStateAndActions() async throws {
    await settle(2)
    let i = try XCTUnwrap(
      (0..<60).map { grid.topPosition + $0 }.first {
        grid.index.tile($0).contains(.favorite) && !grid.index.tile($0).contains(.video)
      })
    let e = grid.element(grid.index.key(i))
    XCTAssertTrue(e.accessibilityValue?.contains("Favorite") == true)
    var opened: RowKey?
    grid.onOpen = { k, _ in opened = k }
    XCTAssertTrue(e.accessibilityActivate())
    XCTAssertEqual(opened, e.key)
    // Its action selects it; then a double tap takes it in and out.
    let action = try XCTUnwrap(e.accessibilityCustomActions?.first)
    XCTAssertTrue(action.actionHandler?(action) == true)
    XCTAssertTrue(grid.chosen.contains(e.key) && e.accessibilityTraits.contains(.selected))
    opened = nil
    XCTAssertTrue(e.accessibilityActivate())
    XCTAssertTrue(grid.chosen.isEmpty && opened == nil)
    grid.photoActions = { _ in [UIAccessibilityCustomAction(name: "Favorite") { _ in true }] }
    XCTAssertEqual(e.accessibilityCustomActions?.map(\.name), ["Select", "Favorite"])
    grid.select(e.key)
    XCTAssertTrue(grid.accessibilityPerformEscape())
    XCTAssertTrue(grid.chosen.isEmpty)
  }

  func testChipsAndHeadings() async throws {
    await settle(3, at: grid.index.monthStarts[40] - 20)
    let chip = try XCTUnwrap(headings().first)
    XCTAssertTrue(chip.accessibilityTraits.contains(.header))
    XCTAssertTrue(chip.accessibilityLabel?.contains("20") == true)
    XCTAssertTrue(chip.accessibilityValue?.hasSuffix("photos") == true)
    XCTAssertTrue(grid.bounds.intersects(chip.accessibilityFrame))
    let action = try XCTUnwrap(chip.accessibilityCustomActions?.first)
    _ = action.actionHandler?(action)
    XCTAssertEqual(grid.chosen.count, chip.span.count)
    grid.clearSelection()
    grid.headings = true
    for level in [0, 2, 5] {
      await settle(level, at: grid.index.dayStarts[3000])
      for h in headings() {
        XCTAssertGreaterThan(h.accessibilityFrame.height, 40, "\(level)")
        XCTAssertGreaterThan(h.span.count, 0)
      }
      if level < 5 { XCTAssertFalse(headings().isEmpty) }
    }
  }

  /// The element is the photo's: after a change the same object says the same photo, where it is now.
  func testTheFocusStaysOnItsPhoto() async throws {
    for level in [2, 5] {
      for c in [Change.insertOne, .insertMany, .merge, .deleteAbove, .deleteOnScreen, .reorder] {
        await settle(level)
        let e = photos().first { $0.accessibilityFrame.minY > 250 }!, k = e.key, frame = e.accessibilityFrame
        e.accessibilityElementDidBecomeFocused()
        XCTAssertEqual(grid.focusedKey, k)
        grid.adopt(after(c))
        let same = try XCTUnwrap(photos().first { $0.key == k })
        XCTAssertTrue(same === e)
        XCTAssertNil(grid.focusTarget, "it is left where it is")
        XCTAssertEqual(same.accessibilityFrame.minY, frame.minY, accuracy: 0.5)
        e.accessibilityElementDidLoseFocus()
      }
    }
    // When its photo goes it moves on to what is there.
    await settle(2)
    let e = photos()[2]
    e.accessibilityElementDidBecomeFocused()
    grid.adopt(after(.reset))
    let next = try XCTUnwrap(grid.focusTarget)
    XCTAssertNotNil(grid.index.find(next.key))
  }

  func testTheScrubberIsAdjustable() async throws {
    await settle(2)
    let s = grid.scrubber
    XCTAssertTrue(s.isAccessibilityElement && s.accessibilityTraits.contains(.adjustable))
    XCTAssertEqual(s.accessibilityLabel, "Timeline")
    let before = try XCTUnwrap(s.accessibilityValue), month = grid.index.month(grid.topPosition)
    s.accessibilityIncrement()
    XCTAssertEqual(grid.index.month(grid.topPosition), month - 1)
    XCTAssertNotEqual(s.accessibilityValue, before)
    s.accessibilityDecrement()
    XCTAssertEqual(s.accessibilityValue, before)
    XCTAssertTrue(window.bounds.intersects(s.accessibilityFrame))
  }

  func testRotorsGoByDayAndMonth() async throws {
    await settle(2)
    let rotors = try XCTUnwrap(grid.accessibilityCustomRotors)
    XCTAssertEqual(rotors.map(\.name), ["Days", "Months"])
    for (r, by) in zip(rotors, [{ (i: Int) in self.grid.index.day(i) }, { self.grid.index.month($0) }]) {
      let p = UIAccessibilityCustomRotorSearchPredicate()
      p.searchDirection = .next
      let start = grid.topPosition
      p.currentItem = UIAccessibilityCustomRotorItemResult(targetElement: grid.element(grid.index.key(start)), targetRange: nil)
      let to = try XCTUnwrap(r.itemSearchBlock(p)?.targetElement as? PhotoElement)
      let i = try XCTUnwrap(grid.index.find(to.key))
      XCTAssertTrue(by(i) < by(start) && by(i - 1) != by(i))
      p.searchDirection = .previous
      p.currentItem = UIAccessibilityCustomRotorItemResult(targetElement: to, targetRange: nil)
      let back = try XCTUnwrap(r.itemSearchBlock(p)?.targetElement as? PhotoElement)
      XCTAssertLessThan(try XCTUnwrap(grid.index.find(back.key)), i)
    }
  }

  func testScrollsAPageAtATime() async {
    await settle(2)
    let at = grid.offset
    XCTAssertTrue(grid.accessibilityScroll(.down))
    XCTAssertGreaterThan(grid.offset, at + 300)
    XCTAssertTrue(grid.accessibilityScroll(.up))
    XCTAssertEqual(grid.offset, at, accuracy: 1)
    XCTAssertFalse(grid.accessibilityScroll(.left))
  }
}

extension ModelTests {
  /// Search results cover the page, are scrolled and zoomed, and end: the page is back where it stood when they covered it, to
  /// the point and at its density, whatever place the search was opened at.
  func testThePageComesBackWhereResultsCoveredIt() async throws {
    let m = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    m.update(GridCase.first)
    m.attach(grid)
    let results = TimelineIndex(GridCase.account.snapshot(personal: false))
    for (level, at) in [(3, 90_000), (4, 0)] {
      await settle(level, at: at)
      if at == 0 { grid.setOffset(0) }
      let opened = m.place
      grid.setOffset(grid.offset + 333)
      let offset = grid.offset, place = m.place, key = grid.index.key(grid.grid.at(0, grid.offset + grid.head))
      let y = try XCTUnwrap(grid.rect(key)).minY
      m.cover(results, fresh: true)
      grid.jump(40_000)
      grid.start(at: 2)
      m.uncover(at: opened)
      XCTAssertEqual(grid.settled, level, "at its density")
      XCTAssertEqual(grid.offset, offset, accuracy: 0.5, "to the point")
      XCTAssertEqual(try XCTUnwrap(grid.rect(key)).minY, y, accuracy: 0.5, "the same photo at the same height")
      XCTAssertEqual(m.place, place)
    }
  }
}

extension ModelTests {
  /// At the top a pinch in sends the rows up under the title: the title follows them as they go, as for a scroll, not once
  /// the fingers lift.
  func testAPinchInAtTheTopMovesTheTitleOn() async {
    let m = TimelineModel(Thumbs(GridCase.source), details: details, strings: grid.strings)
    m.update(GridCase.first)
    m.attach(grid)
    await settle(3, at: 0)
    grid.setOffset(0)
    await wait(0.3)
    XCTAssertLessThan(m.scrollY, 24, "at the top")
    grid.begin(pinchAt: CGPoint(x: 200, y: 600))
    for _ in 0..<20 {
      grid.pinch(by: 1.05)
      await wait(0.016)
    }
    XCTAssertTrue(grid.zooming)
    XCTAssertGreaterThan(m.scrollY, 100, "the rows went up under the title while the fingers are down")
    XCTAssertTrue(m.photosUnderTitle)
    grid.endPinch()
    await wait(1)
    XCTAssertEqual(m.scrollY, grid.offset, accuracy: 0.5, "the scroll's own once it ends")
  }
}

extension MovingTests {
  /// A pinch out a little below the top brings the top of the list on screen as the rows shrink. Its first row is full from
  /// the start: the newest photo is in the first column at every step, never a half row the grid straightens once the fingers
  /// lift, everything moving.
  func testAPinchOutNearTheTopShowsNoHalfRow() async {
    var hits: [String] = []
    for (at, to) in [(15, 4), (30, 5), (50, 5), (80, 5), (120, 5), (30, 4), (50, 4)] {
      for x in [40.0, 200, 380] {
        await settle(2, at: at)
        let newest = grid.index.key(0)
        grid.begin(pinchAt: CGPoint(x: x, y: 480))
        for _ in 0..<400 where grid.zoom < Double(to) - 0.02 {
          grid.pinch(by: 0.99)
          await wait(0.008)
          let s = grid.spots()
          if let first = s.first(where: { $0.key == newest }), let left = s.map(\.center.x).min(), first.center.x > left + 1 {
            hits.append("from \(at) to z\(to) at x \(Int(x)): the newest at \(Int(first.center.x)), zoom \(grid.zoom)")
            break
          }
        }
        grid.endPinch()
        await wait(0.9)
      }
    }
    XCTAssertEqual(hits, [], "a half first row")
  }
}

/// Months and Years shown in SwiftUI, as a page shows them.
@MainActor final class OverviewTests: XCTestCase {
  /// Given the timeline in All, when Months opens (and then Years, and Months again), then the model holds the one shown: an
  /// album's or a space's scrubber (`TimelineScrubbers`) and the bench move its cards through it. It was linked only when the
  /// cards happened to be laid out after the switch to them, and Years never were.
  func testTheOverviewShownIsTheOneTheScrubberMoves() async throws {
    let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let window = UIWindow(windowScene: scene)
    let m = TimelineModel(Thumbs(GridCase.source), details: FixtureDetails(GridCase.account), strings: GridView(Thumbs(GridCase.source)).strings)
    m.update(GridCase.first)
    window.rootViewController = UIHostingController(rootView: TimelineLayers(m, head: 140, foot: 130, rtl: false))
    window.isHidden = false
    defer { window.isHidden = true }
    for _ in 0..<200 where m.view == nil { try await Task.sleep(for: .seconds(0.01)) }
    XCTAssertNotNil(m.view)
    for mode in [TimelineMode.months, .years, .months] {
      m.go(mode)
      for _ in 0..<200 where (m.cards as? CardOwner)?.yearly != (mode == .years) { try await Task.sleep(for: .seconds(0.01)) }
      let owner = try XCTUnwrap(m.cards as? CardOwner, "\(mode)")
      XCTAssertEqual(owner.yearly, mode == .years, "\(mode)")
      XCTAssertGreaterThan(owner.slots.count, 10, "\(mode)")
    }
  }

  /// A change between Years, Months and All is one update of SwiftUI, not three: the layer it goes to comes in with the mode,
  /// never before it. A change outside the switch's animation was flushed at once, in an update of its own, as the animated one
  /// started: about half of the time each switch took.
  func testAChangeOfModeIsOneUpdate() async throws {
    let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let window = UIWindow(windowScene: scene)
    let m = TimelineModel(Thumbs(GridCase.source), details: FixtureDetails(GridCase.account), strings: GridView(Thumbs(GridCase.source)).strings)
    m.update(GridCase.first)
    let seen = SeenModes()
    window.rootViewController = UIHostingController(
      rootView: ZStack {
        TimelineLayers(m, head: 140, foot: 130, rtl: false)
        ModeProbe(s: m, seen: seen)
      })
    window.isHidden = false
    defer { window.isHidden = true }
    for _ in 0..<200 where m.view == nil { try await Task.sleep(for: .seconds(0.01)) }
    XCTAssertNotNil(m.view)
    for (from, to) in [(TimelineMode.all, TimelineMode.months), (.months, .years), (.years, .months), (.months, .all)] {
      for _ in 0..<300 where m.live != [from.rawValue] { try await Task.sleep(for: .seconds(0.01)) }
      XCTAssertEqual(m.live, [from.rawValue], "\(from) settled")
      seen.states = []
      m.go(to)
      for _ in 0..<300 where m.live != [to.rawValue] { try await Task.sleep(for: .seconds(0.01)) }
      XCTAssertEqual(m.live, [to.rawValue], "\(to) settled")
      let early = seen.states.filter { $0.mode == from && $0.live.contains(to.rawValue) }
      XCTAssertEqual(early.count, 0, "\(from) to \(to): the layer came in before the mode, \(seen.states)")
      XCTAssertEqual(seen.states.first?.mode, to, "\(from) to \(to): \(seen.states)")
      XCTAssertEqual(seen.states.first?.live, [from.rawValue, to.rawValue], "\(from) to \(to): \(seen.states)")
    }
  }
}

/// What a view reading the mode and the layers saw, at each of its updates.
@MainActor private final class SeenModes {
  var states: [(mode: TimelineMode, live: Set<Int>)] = []
}

private struct ModeProbe: View {
  let s: TimelineModel
  let seen: SeenModes
  var body: some View {
    let _ = seen.states.append((s.mode, s.live))
    Color.clear.allowsHitTesting(false)
  }
}
