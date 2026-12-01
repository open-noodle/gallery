import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import GalleryImages

/// A folder of its own, gone afterwards.
final class Scratch: Sendable {
  let url = FileManager.default.temporaryDirectory.appendingPathComponent("images-\(UUID().uuidString)")
  init() { try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true) }
  deinit { try? FileManager.default.removeItem(at: url) }

  var files: [URL] {
    let walk = FileManager.default.enumerator(at: url, includingPropertiesForKeys: [.isDirectoryKey])
    return (walk?.allObjects as? [URL] ?? []).filter { (try? $0.resourceValues(forKeys: [.isDirectoryKey]))?.isDirectory == false }
  }
}

final class Time: Sendable {
  private let value: Mutex<Double>
  init(_ start: Double = 1_000_000) { value = Mutex(start) }
  var now: Double { value.withLock { $0 } }
  func advance(_ by: Double) { value.withLock { $0 += by } }
}

struct DiskCacheTests {
  private func bytes(_ n: Int, _ byte: UInt8 = 7) -> Data { Data(repeating: byte, count: n) }

  @Test func whatWasPutIsThereAlsoForTheNextProcess() {
    let scratch = Scratch(), cache = DiskCache(scratch.url, limit: 1_000)
    cache.put("a", bytes(10))
    #expect(cache.get("a") == bytes(10) && cache.contains("a") && cache.size == 10)
    let next = DiskCache(scratch.url, limit: 1_000)
    #expect(next.get("a") == bytes(10) && next.get("b") == nil && next.contains("a") && !next.contains("b"))
    next.put("a", bytes(20, 8))
    #expect(next.get("a") == bytes(20, 8) && next.size == 20)
  }

  @Test func theLeastRecentlyUsedGoesFirst() {
    let scratch = Scratch(), time = Time(), cache = DiskCache(scratch.url, limit: 100) { time.now }
    for name in ["a", "b", "c"] {
      cache.put(name, bytes(30))
      time.advance(10)
    }
    time.advance(4_000)
    #expect(cache.get("a") != nil)
    time.advance(10)
    cache.put("d", bytes(30))
    #expect(cache.get("b") == nil && cache.get("a") != nil && cache.get("d") != nil)
    #expect(cache.size <= 100)
  }

  @Test func whatTheLastProcessUsedIsRememberedByItsTime() throws {
    let scratch = Scratch(), time = Time()
    let first = DiskCache(scratch.url, limit: 100) { time.now }
    for (n, name) in ["a", "b", "c"].enumerated() { first.put(name, bytes(30, UInt8(n))) }
    // The files' own times are of the Mac's clock, so they are set to what the test's says: the first is the oldest.
    for file in scratch.files {
      let n = Double(try Data(contentsOf: file)[0])
      try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: 1_000 + n)], ofItemAtPath: file.path)
    }
    let second = DiskCache(scratch.url, limit: 100) { time.now }
    second.prepare()
    #expect(second.get("a") != nil)
    time.advance(10)
    let third = DiskCache(scratch.url, limit: 100) { time.now }
    third.put("d", bytes(30, 9))
    #expect(third.get("a") != nil && third.get("b") == nil && third.get("d") != nil && third.size <= 100)
  }

  @Test func whatHasJustArrivedStaysThoughTheClockWasSetBack() {
    let scratch = Scratch(), time = Time(), cache = DiskCache(scratch.url, limit: 100) { time.now }
    for name in ["a", "b", "c"] { cache.put(name, bytes(30)) }
    time.advance(-900_000)
    cache.put("d", bytes(30))
    #expect(cache.get("d") != nil && cache.size <= 100)
  }

  @Test func aFileOfTheFutureDoesNotOutliveWhatIsUsed() throws {
    let scratch = Scratch(), time = Time()
    let first = DiskCache(scratch.url, limit: 100) { time.now }
    first.put("a", bytes(60))
    let file = try #require(scratch.files.first)
    try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: 9_000_000)], ofItemAtPath: file.path)
    let next = DiskCache(scratch.url, limit: 100) { time.now }
    next.prepare()
    time.advance(10)
    next.put("b", bytes(30))
    time.advance(10)
    next.put("c", bytes(30))
    #expect(next.get("a") == nil && next.get("b") != nil && next.get("c") != nil)
  }

  @Test func whatWasReadBeforeTheFolderWasIsNotTheFirstToGo() throws {
    let scratch = Scratch(), time = Time(Date().timeIntervalSince1970)
    let first = DiskCache(scratch.url, limit: 100) { time.now }
    for (n, name) in ["a", "b", "c"].enumerated() { first.put(name, bytes(30, UInt8(n))) }
    for file in scratch.files {
      let n = Double(try Data(contentsOf: file)[0])
      try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: 1_000 + n)], ofItemAtPath: file.path)
    }
    let next = DiskCache(scratch.url, limit: 100) { time.now }
    #expect(next.get("a") != nil)
    next.put("d", bytes(30, 9))
    #expect(next.get("a") != nil && next.get("b") == nil)
  }

  @Test func nothingGoesWhileNothingArrives() {
    let scratch = Scratch(), time = Time(), cache = DiskCache(scratch.url, limit: 100) { time.now }
    for name in ["a", "b", "c"] { cache.put(name, bytes(30)) }
    for _ in 0..<100 {
      time.advance(10_000)
      for name in ["a", "b", "c"] { #expect(cache.get(name) != nil) }
    }
  }

  @Test func whatTheSystemClearedIsAMissAndNothingElse() throws {
    let scratch = Scratch(), cache = DiskCache(scratch.url, limit: 1_000)
    cache.put("a", bytes(10))
    cache.put("b", bytes(10))
    for file in scratch.files { try FileManager.default.removeItem(at: file) }
    #expect(cache.get("a") == nil && cache.size == 10)
    cache.put("a", bytes(5))
    #expect(cache.get("a") == bytes(5))
  }

  @Test func aFileCutShortIsNotGivenOut() throws {
    let scratch = Scratch(), cache = DiskCache(scratch.url, limit: 1_000)
    cache.put("a", bytes(100))
    let file = try #require(scratch.files.first)
    try bytes(40).write(to: file)
    #expect(cache.get("a") == nil && !cache.contains("a"))
  }

  @Test func whatIsLeftOfAWriteThatWasCutShortGoes() throws {
    let scratch = Scratch()
    try bytes(40).write(to: scratch.url.appendingPathComponent("x.part"))
    let cache = DiskCache(scratch.url, limit: 1_000)
    #expect(cache.size == 0 && scratch.files.isEmpty)
  }

  @Test func oneLargerThanTheCacheIsNotKept() {
    let scratch = Scratch(), cache = DiskCache(scratch.url, limit: 100)
    cache.put("a", bytes(50))
    cache.put("b", bytes(101))
    #expect(cache.get("a") != nil && cache.get("b") == nil)
  }

  @Test func aSmallerLimitHoldsFromTheNextWrite() {
    let scratch = Scratch(), time = Time(), cache = DiskCache(scratch.url, limit: 1_000) { time.now }
    for name in ["a", "b", "c", "d"] {
      cache.put(name, bytes(100))
      time.advance(1)
    }
    cache.setLimit(250)
    #expect(cache.size == 400)
    cache.put("e", bytes(100))
    #expect(cache.size <= 250 && cache.get("e") != nil && cache.get("a") == nil)
  }

  @Test func clearedIsEmptyOnTheDiskToo() {
    let scratch = Scratch(), cache = DiskCache(scratch.url, limit: 1_000)
    cache.put("a", bytes(10))
    cache.clear()
    #expect(cache.get("a") == nil && cache.size == 0 && scratch.files.isEmpty)
    cache.put("a", bytes(10))
    #expect(cache.get("a") != nil)
  }

  @Test func manyAtOnceNeverSeeHalfAFile() async {
    let scratch = Scratch(), cache = DiskCache(scratch.url, limit: 200_000)
    await withTaskGroup(of: Void.self) { group in
      for lane in 0..<6 {
        group.addTask {
          for i in 0..<60 {
            let key = "\(i % 12)"
            if (i + lane) % 3 == 0 { cache.put(key, Data(repeating: UInt8(i % 12), count: 10_000)) }
            if let found = cache.get(key) { #expect(found.count == 10_000 && found.allSatisfy { $0 == UInt8(i % 12) }) }
            if i % 20 == lane { cache.remove(key) }
          }
        }
      }
    }
    #expect(cache.size <= 200_000)
  }
}

struct SquareStoreTests {
  private func square(_ value: UInt8, _ side: Int = 64) -> CGImage {
    let context = Bitmap.context(side, side)!
    context.setFillColor(CGColor(srgbRed: CGFloat(value) / 255, green: 0.5, blue: 0.2, alpha: 1))
    context.fill(CGRect(x: 0, y: 0, width: side, height: side))
    return context.makeImage()!
  }

  private func red(_ image: CGImage?) -> UInt8? {
    guard let image, let context = Bitmap.context(image.width, image.height) else { return nil }
    context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
    return context.data?.assumingMemoryBound(to: UInt8.self)[2]
  }

  private func id(_ n: Int64) -> SquareId { SquareId(high: 1, low: n) }

  @Test func whatWasPutIsThereForTheNextProcessWithTheRightPixels() {
    let scratch = Scratch(), store = SquareStore(scratch.url, slots: 8)
    for n in 1...5 { store.put(id(Int64(n)), square(UInt8(n * 40))) }
    let next = SquareStore(scratch.url, slots: 8)
    for n in 1...5 { #expect(red(next.get(id(Int64(n)))) == UInt8(n * 40)) }
    #expect(next.get(id(9)) == nil && next.contains(id(1)) && !next.contains(id(9)))
  }

  @Test func aLargerOneIsDrawnSmaller() {
    let scratch = Scratch(), store = SquareStore(scratch.url, slots: 2)
    store.put(id(1), square(200, 320))
    let found = store.get(id(1))
    #expect(found?.width == 64 && red(found) == 200)
  }

  @Test func whatWasNotLookedAtSinceItWasLastPassedGoesFirst() {
    let scratch = Scratch(), store = SquareStore(scratch.url, slots: 4)
    for n in 1...4 { store.put(id(Int64(n)), square(UInt8(n))) }
    _ = store.get(id(1))
    _ = store.get(id(3))
    store.put(id(5), square(5))
    store.put(id(6), square(6))
    #expect((1...6).map { store.contains(id(Int64($0))) } == [true, false, true, false, true, true])
  }

  @Test func damagedPixelsAreAMiss() throws {
    let scratch = Scratch(), store = SquareStore(scratch.url, slots: 4)
    store.put(id(1), square(1))
    store.put(id(2), square(2))
    let file = scratch.url.appendingPathComponent("squares")
    var data = try Data(contentsOf: file)
    data[100] ^= 1
    try data.write(to: file)
    let next = SquareStore(scratch.url, slots: 4)
    #expect(next.get(id(1)) == nil && next.get(id(2)) != nil)
    next.put(id(1), square(1))
    #expect(next.get(id(1)) != nil)
  }

  @Test func anIndexOfNonsenseIsAnEmptyOne() throws {
    let scratch = Scratch()
    try Data(repeating: 0xAB, count: 1_000).write(to: scratch.url.appendingPathComponent("squares.index"))
    let store = SquareStore(scratch.url, slots: 4)
    #expect(store.get(id(1)) == nil)
    store.put(id(1), square(9))
    #expect(red(store.get(id(1))) == 9)
  }

  @Test func clearedIsGone() {
    let scratch = Scratch(), store = SquareStore(scratch.url, slots: 4)
    store.put(id(1), square(1))
    store.clear()
    #expect(store.get(id(1)) == nil && SquareStore(scratch.url, slots: 4).get(id(1)) == nil)
    store.put(id(1), square(2))
    #expect(red(store.get(id(1))) == 2)
  }

  @Test func itNeverTakesMoreThanItsSlots() throws {
    let scratch = Scratch(), store = SquareStore(scratch.url, slots: 4)
    for n in 1...50 { store.put(id(Int64(n)), square(UInt8(n))) }
    let size = scratch.files.reduce(0) { $0 + ((try? $1.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0) }
    #expect(size <= 4 * (SquareStore.bytes + 32))
  }

  @Test func manyAtOnceNeverGetAnothersPixels() async {
    let scratch = Scratch(), store = SquareStore(scratch.url, slots: 6)
    await withTaskGroup(of: Void.self) { group in
      for lane in 0..<6 {
        group.addTask {
          for i in 0..<120 {
            let n = (i * 7 + lane) % 20
            store.put(self.id(Int64(n)), self.square(UInt8(n)))
            if let found = store.get(self.id(Int64(n))) { #expect(self.red(found) == UInt8(n)) }
          }
        }
      }
    }
  }

  @Test func aLockedPhotoHasNoPlaceHere() throws {
    var facts = PhotoFacts(ref: try #require(AssetRef(row: RowKey(low: 1), remote: RemoteId(high: 1, low: 2))))
    #expect(SquareId(PhotoPicture(facts)) != nil)
    facts.isLocked = true
    #expect(SquareId(PhotoPicture(facts)) == nil)
  }

  @Test func anEditIsAnotherSquareAndAnUploadIsNot() throws {
    let device = try #require(AssetRef(row: RowKey(low: 1), device: DeviceKey("x")))
    let edited = PhotoFacts(ref: device, deviceVersion: 2), before = PhotoFacts(ref: device, deviceVersion: 1)
    #expect(SquareId(PhotoPicture(before)) != SquareId(PhotoPicture(edited)))
    #expect(SquareId(PhotoPicture(before)) == SquareId(PhotoPicture(before)))
  }
}
