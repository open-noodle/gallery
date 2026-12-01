import CoreGraphics
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import GalleryImages

private func blank(_ side: Int) -> CGImage {
  let c = Bitmap.context(side, side)
  return c!.makeImage()!
}

private final class Source: ThumbnailSource {
  struct State {
    var asked: [ThumbJob] = []
    var cancelled: [ThumbJob] = []
    var pending = Set<RowKey>()
    var missing = Set<RowKey>()
  }

  let state = Mutex(State())
  func square(_ key: RowKey, side: Int) -> ThumbAnswer {
    return state.withLock {
      $0.asked.append(ThumbJob(key: key, side: side))
      if $0.missing.contains(key) { return .unavailable }
      if $0.pending.contains(key) { return .pending }
      return .image(blank(side))
    }
  }

  func cancel(_ key: RowKey, side: Int) { state.withLock { $0.cancelled.append(ThumbJob(key: key, side: side)) } }
  func hash(_ key: RowKey) -> [UInt8]? { nil }
  func picture(_ key: RowKey, short: Int) async -> CGImage? { blank(short) }
  var asked: [ThumbJob] { state.withLock { $0.asked } }
}

private func k(_ n: Int64) -> RowKey { RowKey(low: n) }

@MainActor private func until(_ done: () -> Bool) async {
  for _ in 0..<400 where !done() { try? await Task.sleep(for: .milliseconds(5)) }
}

@MainActor struct ThumbsTests {
  @Test func loadsByKeyAndTells() async {
    let s = Source(), t = Thumbs(s)
    var told: [RowKey] = []
    t.listen(s) { told.append($0) }
    t.request(k(7), .middle)
    await until { !told.isEmpty }
    #expect(told == [k(7)] && t.get(k(7), .middle)?.width == 320 && t.get(k(7), .low) == nil && t.best(k(7)) != nil)
    #expect(t.smalls.get(k(7))?.width == 64)
    t.close()
  }

  @Test func theNewestComesFirstAndWhatScrolledAwayNever() async {
    let s = Source(), t = Thumbs(s, workers: 1)
    t.hold = true
    for n in 1...6 { t.request(k(Int64(n)), .low) }
    t.cancel(k(5), .low)
    t.hold = false
    await until { s.asked.count == 5 }
    #expect(s.asked.map(\.key.low) == [6, 4, 3, 2, 1])
    #expect(s.state.withLock { $0.cancelled } == [ThumbJob(key: k(5), side: 120)])
    t.close()
  }

  @Test func pendingWaitsForItsWordAndIsNotAskedEveryFrame() async {
    let s = Source(), t = Thumbs(s)
    s.state.withLock { _ = $0.pending.insert(k(1)) }
    for _ in 0..<20 {
      t.request(k(1), .low)
      try? await Task.sleep(for: .milliseconds(5))
    }
    #expect(s.asked.count == 1 && t.get(k(1), .low) == nil)
    s.state.withLock { $0.pending = [] }
    t.ready(k(1))
    await until { t.get(k(1), .low) != nil }
    #expect(t.get(k(1), .low) != nil && s.asked.count == 2)
    t.close()
  }

  @Test func whatCannotBeHadIsAskedAgainOnlyAfterRetry() async {
    let s = Source(), t = Thumbs(s)
    s.state.withLock { _ = $0.missing.insert(k(1)) }
    for _ in 0..<20 {
      t.request(k(1), .low)
      try? await Task.sleep(for: .milliseconds(5))
    }
    #expect(s.asked.count == 1)
    s.state.withLock { $0.missing = [] }
    var again = 0
    t.onReady(s) { if $0 == nil { again += 1 } }
    t.retry()
    t.request(k(1), .low)
    await until { t.get(k(1), .low) != nil }
    #expect(t.get(k(1), .low) != nil && again == 1)
    t.close()
  }

  @Test func squaresForTheNextDensityComeLast() async {
    let s = Source(), t = Thumbs(s, workers: 1)
    t.hold = true
    t.prepare([k(50), k(51)])
    t.prefetch([k(30)], .low)
    t.request(k(1), .low)
    t.hold = false
    await until { t.smalls.has(k(51)) }
    #expect(s.asked.map(\.key.low) == [1, 30, 50, 51] && s.asked.last?.side == 64)
    #expect(t.get(k(51), .low) == nil)
    t.close()
  }

  @Test func heldDecodesNothing() async {
    let s = Source(), t = Thumbs(s)
    t.hold = true
    t.request(k(1), .low)
    try? await Task.sleep(for: .milliseconds(60))
    #expect(s.asked.isEmpty)
    t.hold = false
    await until { t.get(k(1), .low) != nil }
    #expect(t.get(k(1), .low) != nil)
    t.close()
  }

  @Test func staysInItsBudgetAndLetsEverythingGo() async {
    let s = Source(), t = Thumbs(s)
    let each = 720 * 720 * 4 * 11 / 10
    for n in 1...Int64(Thumbs.budget / each + 60) { t.request(k(n), .high) }
    await until { s.asked.count >= Thumbs.budget / each + 60 }
    try? await Task.sleep(for: .milliseconds(400))
    #expect(t.bytes <= Thumbs.budget && t.bytes > 0)
    t.release()
    #expect(t.bytes == 0 && t.smalls.bytes == 0 && t.best(k(1)) == nil)
    t.close()
  }

  @Test func aChangedPhotoIsForgotten() async {
    let s = Source(), t = Thumbs(s)
    t.request(k(1), .low)
    await until { t.get(k(1), .low) != nil }
    t.invalidate(k(1))
    #expect(t.get(k(1), .low) == nil && !t.smalls.has(k(1)) && t.bytes == 0)
    t.request(k(1), .low)
    await until { t.get(k(1), .low) != nil }
    #expect(s.asked.count == 2)
    t.close()
  }

  @Test func coversAreKeptByKeyAndSize() async {
    let c = Covers(Source())
    #expect(await c.load(k(1), .small)?.width == 360)
    #expect(c.peek(k(1), .small) != nil && c.peek(k(1), .large) == nil && c.peek(k(2), .small) == nil)
    c.clear()
    #expect(c.peek(k(1), .small) == nil)
  }
}

struct SmallSquaresTests {
  @Test func staysInItsBudgetAndSparesWhatWasSeen() {
    let each = blank(64).bytesPerRow * 64
    let s = SmallSquares(budget: each * 10)
    for n in 1...10 { s.keep(k(Int64(n)), blank(64)) }
    _ = s.get(k(1))
    for n in 11...15 { s.keep(k(Int64(n)), blank(320)) }
    #expect(s.bytes <= each * 10 && s.has(k(1)) && !s.has(k(2)) && s.has(k(15)))
    #expect(s.get(k(15))?.width == 64)
    for n in 16...400 { s.keep(k(Int64(n)), blank(64)) }
    #expect(!s.has(k(1)) && s.bytes <= each * 10)
  }

  @Test func droppedIsGone() {
    let s = SmallSquares()
    s.keep(k(1), blank(64))
    s.drop(k(1))
    #expect(s.get(k(1)) == nil && s.bytes == 0)
    s.keep(k(1), blank(64))
    #expect(s.has(k(1)))
  }
}

struct PictureTests {
  @Test func thumbhash() throws {
    // From the reference implementation's examples.
    let h = [UInt8](try #require(Data(base64Encoded: "1QcSHQRnh493V4dIh4eXh1h4kJUI")))
    let i = try #require(ThumbHash.decode(h, 24))
    #expect(max(i.width, i.height) == 24 && min(i.width, i.height) > 8)
    #expect(ThumbHash.average(h) != 0x777777)
    #expect(ThumbHash.average([]) == 0x777777 && ThumbHash.decode([1, 2]) == nil && ThumbHash.decode([0, 0, 0, 0, 0, 0]) == nil)
    for n in 0..<h.count { _ = ThumbHash.decode(Array(h.prefix(n))) }
  }

  @Test func squareIsTheMiddleAndNeverLargerThanThePicture() throws {
    let c = try #require(Bitmap.context(300, 100))
    c.setFillColor(CGColor(srgbRed: 1, green: 0, blue: 0, alpha: 1))
    c.fill(CGRect(x: 0, y: 0, width: 300, height: 100))
    c.setFillColor(CGColor(srgbRed: 0, green: 0, blue: 1, alpha: 1))
    c.fill(CGRect(x: 100, y: 0, width: 100, height: 100))
    let img = try #require(c.makeImage())
    let s = try #require(Bitmap.square(img, 50)), big = try #require(Bitmap.square(img, 500))
    #expect(s.width == 50 && s.height == 50 && big.width == 100)
    let data = try #require(s.dataProvider?.data), p = try #require(CFDataGetBytePtr(data))
    #expect(p[25 * s.bytesPerRow + 25 * 4] > 240 && p[25 * s.bytesPerRow + 25 * 4 + 2] < 15, "blue in the middle")
  }
}
