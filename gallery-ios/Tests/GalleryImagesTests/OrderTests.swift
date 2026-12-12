import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import ImageIO
import Synchronization
import Testing
@testable import GalleryImages

/// A server that keeps every request until it is told to answer it, and knows in which order they came.
final class OrderedServer: Sendable {
  private struct State {
    var asked: [Int] = []
    var open: [(photo: Int, answer: CheckedContinuation<Void, Never>)] = []
    var isSlow = true
    var fails = false
  }

  private let state = Mutex(State())
  let data: Data

  init() throws {
    let image = try #require(Bitmap.context(120, 80)?.makeImage())
    let data = NSMutableData()
    let out = try #require(CGImageDestinationCreateWithData(data, "public.jpeg" as CFString, 1, nil))
    CGImageDestinationAddImage(out, image, nil)
    #expect(CGImageDestinationFinalize(out))
    self.data = data as Data
  }

  var asked: [Int] { state.withLock { $0.asked } }
  var open: [Int] { state.withLock { $0.open.map(\.photo) } }

  func fetch(_ picture: ServerPicture) async throws -> Data {
    let photo = Int(try #require(RemoteId(picture.path[1])).low)
    let (isSlow, fails) = state.withLock { state in
      state.asked.append(photo)
      return (state.isSlow, state.fails)
    }
    if fails { throw AppError.unreachable }
    // As stubborn as a request can be: it does not end when it is cancelled.
    if isSlow { await withCheckedContinuation { answer in state.withLock { $0.open.append((photo, answer)) } } }
    try Task.checkCancellation()
    return data
  }

  func fail(_ on: Bool) { state.withLock { $0.fails = on } }

  func answer(_ photo: Int) {
    let answer = state.withLock { state in
      state.open.firstIndex { $0.photo == photo }.map { state.open.remove(at: $0).answer }
    }
    answer?.resume()
  }

  /// Nothing waits from now on.
  func letGo() {
    let waiting = state.withLock { state in
      state.isSlow = false
      defer { state.open = [] }
      return state.open
    }
    waiting.forEach { $0.answer.resume() }
  }
}

func orderedFacts(_ n: Int) -> PhotoFacts {
  PhotoFacts(ref: AssetRef(row: RowKey(low: Int64(n)), remote: RemoteId(high: 1, low: UInt64(n)), device: nil)!, thumbHash: [1, 2, 3, 4, 5])
}

/// What the grid asks with, from its request to the network.
@MainActor final class OrderRig {
  let server: OrderedServer
  let scratch = Scratch()
  let catalog: PhotoCatalog
  let pictures: LibraryPictures
  let thumbs: Thumbs

  private struct NoDevice: DevicePictures {
    func picture(
      _: DevicePicture, side _: Int, isSquare _: Bool, network _: Bool, progress _: @escaping @Sendable (Double) -> Void
    ) async throws -> CGImage { throw ImageError.missing }
  }

  init() throws {
    let server = try OrderedServer()
    self.server = server
    catalog = PhotoCatalog { keys in
      // The grid has asked for its whole screen long before.
      try? await Task.sleep(for: .milliseconds(30))
      return Dictionary(uniqueKeysWithValues: keys.map { ($0, orderedFacts(Int($0.low))) })
    }
    let loader = ImageLoader(
      server: { try await server.fetch($0) }, device: NoDevice(), preferRemote: { false },
      thumbnails: DiskCache(scratch.url.appendingPathComponent("t"), limit: 1 << 30),
      previews: DiskCache(scratch.url.appendingPathComponent("p"), limit: 1 << 30)
    )
    pictures = LibraryPictures(catalog, loader, SquareStore(scratch.url.appendingPathComponent("s"), slots: 64))
    thumbs = Thumbs(pictures, workers: 1)
    pictures.listen { [weak thumbs] keys in
      if let keys { thumbs?.ready(keys) } else { DispatchQueue.main.async { MainActor.assumeIsolated { thumbs?.retry() } } }
    }
  }

  func until(_ done: () -> Bool) async {
    for _ in 0..<4_000 where !done() { try? await Task.sleep(for: .milliseconds(2)) }
  }

  /// Answers these, one at a time, and waits for what begins in its place. `before` were asked for before them.
  func serve(_ list: [Int], before: Int = 0) async {
    for (k, n) in list.enumerated() {
      await until { server.open.contains(n) && server.asked.count >= min(before + list.count, before + 8 + k) }
      server.answer(n)
    }
    await until { server.asked.count >= before + list.count }
  }
}

/// The same every time, and no order at all.
func shuffled(_ list: [Int]) -> [Int] {
  list.sorted { ($0 &* 2_654_435_761) % 65_537 < ($1 &* 2_654_435_761) % 65_537 }
}

private func key(_ n: Int) -> RowKey { RowKey(low: Int64(n)) }
private func jobs(_ list: some Sequence<Int>, _ side: Int = 320) -> [ThumbJob] { list.map { ThumbJob(key: key($0), side: side) } }

/// What is in view first, as it is read (13.8). One worker, so that what is asked for first is fetched first.
@MainActor @Suite(.timeLimit(.minutes(1))) struct OrderTests {
  private func ask(_ rig: OrderRig, _ list: [Int]) { rig.thumbs.request(jobs(shuffled(list))) }

  /// Eight begin at once, in whatever order they get to run. After that one begins when another has ended.
  private func began(_ asked: some Sequence<Int>) -> [Int] {
    let asked = Array(asked)
    return asked.prefix(8).sorted() + asked.dropFirst(8)
  }

  private func end(_ rig: OrderRig) {
    rig.server.letGo()
    rig.thumbs.close()
  }

  @Test(arguments: [false, true]) func theScreenIsFetchedAsItIsReadHoweverItIsAskedFor(_ isKnown: Bool) async throws {
    let rig = try OrderRig()
    defer { end(rig) }
    if isKnown {
      for n in 1...60 { _ = rig.catalog.facts(key(n)) }
      await rig.until { (1...60).allSatisfy { rig.catalog.facts(key($0)) != nil } }
    }
    rig.thumbs.look(at: jobs(1...60))
    ask(rig, Array(1...60))
    await rig.serve(Array(1...60))
    #expect(began(rig.server.asked) == Array(1...60))
  }

  @Test func afterAJumpOnlyWhatIsInViewCounts() async throws {
    let rig = try OrderRig()
    defer { end(rig) }
    rig.thumbs.look(at: jobs(1...60))
    ask(rig, Array(1...60))
    await rig.until { rig.server.open.count == 8 }
    for n in 1...60 { rig.thumbs.cancel(key(n), .middle) }
    rig.thumbs.look(at: jobs(500...530))
    ask(rig, Array(500...530))
    // Nothing of the first screen was answered.
    await rig.until { rig.server.open.count == 16 }
    #expect(began(rig.server.asked.prefix(8)) == Array(1...8) && began(rig.server.asked.dropFirst(8)) == Array(500...507))
    for n in 1...8 { rig.server.answer(n) }
    await rig.serve(Array(500...530), before: 8)
    #expect(began(rig.server.asked.dropFirst(8)) == Array(500...530))
  }

  @Test func whatMayBeNextComesAfterTheScreenAndHoldsNothingUp() async throws {
    let rig = try OrderRig()
    defer { end(rig) }
    rig.thumbs.look(at: jobs(1...20))
    ask(rig, Array(1...20))
    rig.thumbs.prefetch((21...40).map(key), .middle)
    for n in 1...20 {
      await rig.until { rig.server.asked.count == 7 + n && rig.server.open.contains(n) }
      rig.server.answer(n)
    }
    await rig.until { rig.server.asked.count == 28 }
    #expect(began(rig.server.asked) == Array(1...28))
    // Eight of what is ahead are under way. Another screen does not wait for them.
    rig.thumbs.look(at: jobs(200...203))
    ask(rig, Array(200...203))
    await rig.until { rig.server.asked.count == 32 }
    #expect(Set(rig.server.asked.suffix(4)) == [200, 201, 202, 203])
    for n in 200...203 { rig.server.answer(n) }
    // And those given up for it are asked for again.
    await rig.until { rig.server.asked.count == 36 }
    #expect(Set(rig.server.asked.suffix(4)) == [25, 26, 27, 28])
  }

  @Test func whatIsNotAheadAnyMoreIsNotFetched() async throws {
    let rig = try OrderRig()
    defer { end(rig) }
    rig.thumbs.look(at: jobs(1...2))
    rig.thumbs.prefetch((21...60).map(key), .middle)
    await rig.until { rig.server.open.count == 8 }
    rig.thumbs.prefetch((55...80).map(key), .middle)
    await rig.until { rig.server.open.count == 16 }
    // What the worker had taken from the old list just before it was replaced is asked for after it let go of the rest, and is
    // then already on its way: one at most, with one worker, and never what was in neither list.
    let strays = rig.server.asked.dropFirst(8).filter { !(55...80).contains($0) }
    #expect(strays.count <= 1 && strays.allSatisfy { (29...54).contains($0) }, "\(rig.server.asked)")
    for n in 21...28 { rig.server.answer(n) }
    for n in strays { rig.server.answer(n) }
    await rig.serve(Array(55...80), before: 8 + strays.count)
    #expect(began(rig.server.asked) == Array(21...28) + rig.server.asked.dropFirst(8))
    #expect(began(rig.server.asked.dropFirst(8).filter { !strays.contains($0) }) == Array(55...80), "\(rig.server.asked)")
  }

  /// Photos that come above move everything: what is in view now is another screen of the same photos.
  @Test func whenPlacesShiftTheScreenIsWhatItIsNow() async throws {
    let rig = try OrderRig()
    defer { end(rig) }
    rig.thumbs.look(at: jobs(1...40))
    ask(rig, Array(1...40))
    await rig.until { rig.server.open.count == 8 }
    // Ten came above, the last ten are out of view, and some stand elsewhere.
    for n in 31...40 { rig.thumbs.cancel(key(n), .middle) }
    let now = Array(101...110) + [30] + Array(1...29)
    rig.thumbs.look(at: jobs(now))
    ask(rig, Array(101...110))
    await rig.until { (101...110).allSatisfy { rig.catalog.facts(key($0)) != nil } }
    // The grid's own word that they are known has been heard when these are asked for.
    try await Task.sleep(for: .milliseconds(100))
    let order = Array(1...8) + Array(101...110) + [30] + Array(9...29)
    await rig.serve(order)
    #expect(began(rig.server.asked) == order)
  }

  @Test func whatComesBackWithTheServerComesInTheSameOrder() async throws {
    let rig = try OrderRig()
    defer { end(rig) }
    rig.server.fail(true)
    rig.thumbs.look(at: jobs(1...30))
    ask(rig, Array(1...30))
    await rig.until { rig.server.asked.count == 30 && rig.thumbs.waits == 0 }
    rig.server.fail(false)
    let before = rig.server.asked.count
    rig.pictures.recovered()
    ask(rig, Array(1...30))
    try await Task.sleep(for: .milliseconds(50))
    ask(rig, Array(1...30))
    await rig.serve(Array(1...30), before: before)
    #expect(began(rig.server.asked.dropFirst(before)) == Array(1...30))
  }

  /// A page asks for its cells scattered, so that what is here dissolves in. What has to be fetched comes as it is read.
  @Test func thePagesOnScreenComeBeforeTheirMargin() async throws {
    let rig = try OrderRig()
    defer { end(rig) }
    for n in 1...60 { _ = rig.catalog.facts(key(n)) }
    await rig.until { (1...60).allSatisfy { rig.catalog.facts(key($0)) != nil } }
    func page(_ range: ClosedRange<Int>, _ isOnScreen: Bool) -> ThumbPage {
      ThumbPage(keys: range.map(key), side: 60, isOnScreen: isOnScreen)
    }
    rig.thumbs.look(at: [page(41...60, false), page(1...20, true), page(21...40, true)])
    for n in shuffled(Array(1...60)) { _ = rig.pictures.square(key(n), side: 60) }
    // Of the first eight, those of the margin gave up their place.
    let begun = { rig.server.asked.count { $0 <= 40 } }
    await rig.until { begun() == 8 }
    for k in 1...40 {
      let first = rig.server.open.first { $0 <= 40 }
      rig.server.answer(try #require(first))
      await rig.until { begun() == min(40, 8 + k) && rig.server.asked.count >= min(40, 8 + k) }
    }
    let screen = rig.server.asked.filter { $0 <= 40 }
    #expect(Set(screen) == Set(1...40) && Array(screen.dropFirst(8)) == screen.dropFirst(8).sorted())
    await rig.until { Set(rig.server.open).isSuperset(of: 41...48) }
    let last = try #require(rig.server.asked.lastIndex { $0 <= 40 })
    #expect(rig.server.asked[last...].filter { $0 > 40 } .sorted().first == 41)
  }
}

struct LineTests {
  /// As plain as it gets.
  private struct Plain {
    var waiting: [Int] = []
    var list: [Int] = []
    mutating func add(_ n: Int) { if !waiting.contains(n) { waiting.append(n) } }
    mutating func take() -> Int? {
      let best = list.first(where: waiting.contains) ?? waiting.last
      if let best { waiting.removeAll { $0 == best } }
      return best
    }
  }

  @Test func theBestIsWhatAPlainSearchFinds() {
    var random = SystemRandomNumberGenerator.seeded(7)
    for _ in 0..<200 {
      var line = Line<Int>(), plain = Plain()
      for _ in 0..<300 {
        let n = Int.random(in: 0..<40, using: &random)
        switch Int.random(in: 0..<10, using: &random) {
        case 0:
          let list = (0..<40).shuffled(using: &random).prefix(Int.random(in: 0..<20, using: &random))
          line.order(Array(list))
          plain.list = Array(list)
        case 1...5 where !line.isWaiting.contains(n):
          line.add(n)
          plain.add(n)
        case 6:
          line.remove(n)
          plain.waiting.removeAll { $0 == n }
        default:
          let (a, b) = (line.take(), plain.take())
          #expect(a == b)
        }
        #expect(line.count == plain.waiting.count)
      }
    }
  }

  @Test func whatHasAPlaceIsNeverDropped() {
    var line = Line<Int>()
    line.order([1, 2, 3])
    for n in 1...20 { line.add(n) }
    #expect(line.drop(beyond: 5).sorted() == Array(4...15))
    #expect((0..<8).map { _ in line.take() } == [1, 2, 3, 20, 19, 18, 17, 16] && line.take() == nil)
  }
}

/// The same numbers every time.
struct SeededNumbers: RandomNumberGenerator {
  var state: UInt64
  mutating func next() -> UInt64 {
    state &+= 0x9E37_79B9_7F4A_7C15
    var z = state
    z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
    z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
    return z ^ (z >> 31)
  }
}

extension SystemRandomNumberGenerator {
  static func seeded(_ seed: UInt64) -> SeededNumbers { SeededNumbers(state: seed) }
}
