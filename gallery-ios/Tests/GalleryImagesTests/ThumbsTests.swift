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
    t.ready([k(1)])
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

/// The decoder as it is published, for what the fast one must equal.
private enum Plain {
  static func decode(_ h: [UInt8], _ n: Int) -> (w: Int, h: Int, px: [UInt32])? {
    let h24 = Int(h[0]) | Int(h[1]) << 8 | Int(h[2]) << 16, h16 = Int(h[3]) | Int(h[4]) << 8
    let l = Float(h24 & 63) / 63, p = Float((h24 >> 6) & 63) / 31.5 - 1, q = Float((h24 >> 12) & 63) / 31.5 - 1
    let alpha = h24 >> 23 != 0, landscape = h16 >> 15 != 0, long = alpha ? 5 : 7, short = h16 & 7
    if short == 0 { return nil }
    let lx = max(3, landscape ? long : short), ly = max(3, landscape ? short : long)
    var at = 0
    func channel(_ nx: Int, _ ny: Int, _ scale: Float) -> [(Int, Int, Float)]? {
      var out: [(Int, Int, Float)] = []
      for cy in 0..<ny {
        for cx in (cy == 0 ? 1 : 0)..<max(nx, 1) where cx * ny < nx * (ny - cy) {
          let byte = (alpha ? 6 : 5) + at / 2
          if byte >= h.count { return nil }
          out.append((cx, cy, (Float((Int(h[byte]) >> ((at % 2) * 4)) & 15) / 7.5 - 1) * scale))
          at += 1
        }
      }
      return out
    }
    guard let a = channel(lx, ly, Float((h24 >> 18) & 31) / 31), let b = channel(3, 3, Float((h16 >> 3) & 63) / 63 * 1.25),
      let c = channel(3, 3, Float((h16 >> 9) & 63) / 63 * 1.25)
    else { return nil }
    let ratio = landscape ? Float(long) / Float(short) : Float(short) / Float(long)
    let w = max(1, Int((ratio > 1 ? Float(n) : Float(n) * ratio).rounded()))
    let hh = max(1, Int((ratio > 1 ? Float(n) / ratio : Float(n)).rounded()))
    var px: [UInt32] = []
    for y in 0..<hh {
      for x in 0..<w {
        func sum(_ list: [(Int, Int, Float)]) -> Float {
          list.reduce(0) { s, t in
            let fx = Float(cos(Double.pi / Double(w) * (Double(x) + 0.5) * Double(t.0)))
            return s + t.2 * fx * Float(cos(Double.pi / Double(hh) * (Double(y) + 0.5) * Double(t.1))) * 2
          }
        }
        let (ll, pp, qq) = (l + sum(a), p + sum(b), q + sum(c))
        let bb = ll - 2 / 3 * pp, r = (3 * ll - bb + qq) / 2, g = r - qq
        func byte(_ v: Float) -> UInt32 { UInt32((255 * min(max(v, 0), 1)).rounded()) }
        px.append(byte(r) << 16 | byte(g) << 8 | byte(bb))
      }
    }
    return (w, hh, px)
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
    // Every pixel as the plain form of the sums has it.
    for hash in [h] + (0..<40).map({ k in (0..<24).map { UInt8(truncatingIfNeeded: ($0 * 73 + k * 151) ^ (k * 37)) } }) {
      for n in [16, 24] {
        guard let want = Plain.decode(hash, n) else {
          #expect(ThumbHash.decode(hash, n) == nil)
          continue
        }
        let got = try #require(ThumbHash.decode(hash, n))
        #expect(got.width == want.w && got.height == want.h)
        let data = try #require(got.dataProvider?.data), p = try #require(CFDataGetBytePtr(data))
        var off = 0
        for y in 0..<want.h {
          for x in 0..<want.w {
            for c in 0..<3 {
              let a = Int(p[y * got.bytesPerRow + x * 4 + c]), b = Int((want.px[y * want.w + x] >> (8 * UInt32(c))) & 255)
              off = max(off, abs(a - b))
            }
          }
        }
        #expect(off <= 1)
      }
    }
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
