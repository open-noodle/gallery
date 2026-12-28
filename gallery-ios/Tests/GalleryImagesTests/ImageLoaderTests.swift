import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import GalleryImages

private let remote = RemoteId(high: 7, low: 1)

private func facts(
  remote: RemoteId? = remote, device: String? = nil, hash: [UInt8]? = [1, 2, 3, 4, 5], edited: Bool = false, locked: Bool = false,
  video: Bool = false, inCloud: Bool = false, deviceVersion: Int64? = nil, row: Int64 = 1
) -> PhotoFacts {
  PhotoFacts(
    ref: AssetRef(row: RowKey(low: row), remote: remote, device: device.map { DeviceKey($0) })!, kind: video ? .video : .image,
    isEdited: edited, isLocked: locked, thumbHash: hash, deviceVersion: device == nil ? nil : deviceVersion ?? 1, inCloud: inCloud
  )
}

struct LocationTests {
  private func names(_ facts: PhotoFacts, _ purpose: ImagePurpose, side: Int = 320, preferRemote: Bool = false) -> [String] {
    locations(ImageRequest(facts, purpose, side: side), preferRemote: preferRemote).map {
      switch $0 {
      case .device: "device"
      case let .server(picture): picture.size.rawValue
      }
    }
  }

  @Test func theDevicesCopyComesFirst() {
    let merged = facts(device: "x")
    #expect(names(merged, .cell) == ["device", "thumbnail"] && names(merged, .original) == ["device", "original"])
    #expect(names(facts(), .cell) == ["thumbnail"] && names(facts(remote: nil, device: "x"), .preview) == ["device"])
  }

  @Test func unlessTheUserPrefersTheServersOrItIsAnEditTheDeviceDoesNotHave() {
    #expect(names(facts(device: "x"), .cell, preferRemote: true) == ["thumbnail", "device"])
    #expect(names(facts(device: "x", edited: true), .cell) == ["thumbnail"])
    #expect(names(facts(device: "x", edited: true), .cell, preferRemote: true) == ["thumbnail"])
    #expect(names(facts(remote: nil, device: "x"), .cell, preferRemote: true) == ["device"])
  }

  @Test func aPhotoThatIsOnlyInICloudIsTheServersWhereMoreThanASmallPictureIsWanted() {
    let far = facts(device: "x", inCloud: true)
    #expect(names(far, .cell, side: 120) == ["device", "thumbnail"])
    #expect(names(far, .cell, side: 720) == ["preview", "device"])
    #expect(names(far, .preview) == ["preview", "device"] && names(far, .original) == ["original", "device"])
    #expect(names(facts(remote: nil, device: "x", inCloud: true), .preview) == ["device"])
  }

  @Test func theServersThumbnailIsTakenAsFarAsItReaches() {
    #expect(names(facts(), .cell, side: thumbnailReaches) == ["thumbnail"])
    #expect(names(facts(), .cell, side: thumbnailReaches + 1) == ["preview"])
    #expect(names(facts(), .card, side: 360) == ["thumbnail"] && names(facts(), .card, side: 900) == ["preview"])
    #expect(names(facts(), .preview) == ["preview"] && names(facts(), .original) == ["original"])
    #expect(names(facts(video: true), .original) == ["preview"], "the original of a video is no picture")
  }

  @Test func whatIsAskedOfTheServer() throws {
    func picture(_ purpose: ImagePurpose, _ facts: PhotoFacts = facts()) throws -> ServerPicture {
      try #require(locations(ImageRequest(facts, purpose, side: 100), preferRemote: false).first?.server)
    }
    let thumbnail = try picture(.cell)
    #expect(thumbnail.path == ["assets", "\(remote)", "thumbnail"])
    #expect(thumbnail.query == ["size": "thumbnail", "edited": "true", "c": "AQIDBAU="])
    let preview = try picture(.preview)
    #expect(preview.query["size"] == "preview" && preview.path == thumbnail.path && preview.cacheKey != thumbnail.cacheKey)
    let original = try picture(.original)
    #expect(original.path == ["assets", "\(remote)", "original"] && original.query == ["edited": "true"] && original.cacheKey == nil)
  }

  @Test func aLockedPhotoIsKeptNowhere() {
    for purpose in [ImagePurpose.cell, .card, .preview, .original] {
      #expect(locations(ImageRequest(facts(locked: true), purpose, side: 100), preferRemote: false).first?.server?.cacheKey == nil)
    }
  }

  @Test func anEditIsAnotherPictureInTheCache() {
    func key(_ facts: PhotoFacts) -> String? {
      locations(ImageRequest(facts, .cell, side: 100), preferRemote: false).first?.server?.cacheKey
    }
    #expect(key(facts(hash: [1])) != key(facts(hash: [2])) && key(facts()) != key(facts(edited: true)))
    #expect(key(facts()) != key(facts(remote: RemoteId(high: 7, low: 2))))
  }

  @Test func aFaceOfASpaceIsAskedForThere() throws {
    func picture(_ space: RemoteId?) throws -> ServerPicture {
      let subject = ImageSubject.face(remote, space: space, updatedAt: 5)
      return try #require(locations(ImageRequest(subject, .cell, side: 100), preferRemote: false).first?.server)
    }
    let space = RemoteId(high: 9, low: 9)
    #expect(try picture(nil).path == ["people", "\(remote)", "thumbnail"] && picture(nil).query == ["c": "5"])
    #expect(try picture(space).path == ["shared-spaces", "\(space)", "people", "\(remote)", "thumbnail"])
    #expect(try picture(space).cacheKey != picture(nil).cacheKey)
  }
}

/// A server and a photo library that answer as they are told.
private final class Fake: DevicePictures {
  struct State {
    var asked: [String] = []
    var server: [String: Result<Data, any Error>] = [:]
    var standard: Result<Data, any Error> = .failure(AppError.unreachable)
    var device: Result<Int, ImageError> = .failure(.missing)
    var holds = false
    var network: [Bool] = []
    var sides: [Int] = []
    var deviceHolds = false
  }

  let state = Mutex(State())
  let scratch = Scratch()
  let preferRemote = Mutex(false)

  var asked: [String] { state.withLock { $0.asked } }
  func set(_ change: (inout State) -> Void) { state.withLock { change(&$0) } }

  func fetch(_ picture: ServerPicture) async throws -> Data {
    let name = "\(picture.path.last ?? "") \(picture.query["size"] ?? "")"
    state.withLock { $0.asked.append(name) }
    while state.withLock({ $0.holds }) { try await Task.sleep(for: .milliseconds(1)) }
    return try state.withLock { $0.server[name] ?? $0.standard }.get()
  }

  func picture(
    _ picture: DevicePicture, side: Int, isSquare: Bool, network: Bool, progress: @escaping @Sendable (Double) -> Void
  ) async throws -> CGImage {
    let side = try state.withLock {
      $0.asked.append("device")
      $0.network.append(network)
      $0.sides.append(side)
      return try $0.device.get()
    }
    while state.withLock({ $0.deviceHolds }) { try await Task.sleep(for: .milliseconds(1)) }
    return Bitmap.context(side, side)!.makeImage()!
  }

  func loader(thumbnails: Int = 1 << 20, fetches: Int = 10) -> ImageLoader {
    ImageLoader(
      server: { [self] in try await fetch($0) }, device: self, preferRemote: { [self] in preferRemote.withLock { $0 } },
      thumbnails: DiskCache(scratch.url.appendingPathComponent("t"), limit: thumbnails),
      previews: DiskCache(scratch.url.appendingPathComponent("p"), limit: 1 << 20), fetches: fetches
    )
  }

  init() {}

  static func picture() throws -> Data { try imageFixture("quad.jpg") }
}

struct ImageLoaderTests {
  private func request(_ facts: PhotoFacts = facts(), _ purpose: ImagePurpose = .cell, side: Int = 40) -> ImageRequest {
    ImageRequest(facts, purpose, side: side)
  }

  @Test func fromTheServerOnceAndFromTheDiskAfterwards() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set { $0.standard = Result { try Fake.picture() } }
    #expect(try await loader.load(request()).image.width == 40)
    #expect(try await loader.load(request()).isExact)
    #expect(fake.asked == ["thumbnail thumbnail"])
    #expect(try await fake.loader().load(request()).image.width == 40, "in the next process")
    #expect(fake.asked.count == 1)
  }

  @Test func theNextPlaceIsAskedWhenTheFirstHasNothing() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set { $0.standard = Result { try Fake.picture() } }
    #expect(try await loader.load(request(facts(device: "x"))).image.width == 40)
    #expect(fake.asked == ["device", "thumbnail thumbnail"])
    fake.set { $0.device = .success(33) }
    #expect(try await loader.load(request(facts(device: "x"))).image.width == 33)
  }

  @Test func iCloudIsOnlyAskedForWhatWasOpened() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set { $0.device = .success(10) }
    let far = facts(remote: nil, device: "x", inCloud: true)
    for purpose in [ImagePurpose.cell, .card, .preview, .original] { _ = try await loader.load(request(far, purpose)) }
    #expect(fake.state.withLock { $0.network } == [false, false, true, true])
  }

  @Test func withoutAServerAnotherSizeIsShownAndSaysSo() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set { $0.standard = Result { try Fake.picture() } }
    _ = try await loader.load(request(facts(), .preview))
    fake.set { $0.standard = .failure(AppError.offline) }
    let shown = try await loader.load(request(facts(), .cell))
    #expect(!shown.isExact && shown.image.width == 40)
    #expect(try await !loader.load(request(facts(), .original)).isExact)
    await #expect(throws: ImageError.unavailable) { try await loader.load(request(facts(hash: [9]), .cell)) }
  }

  @Test func whatIsGoneIsNotReplacedByAnotherSize() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set { $0.standard = Result { try Fake.picture() } }
    _ = try await loader.load(request(facts(), .preview))
    for error in [AppError.gone, .forbidden, .unsupported, .validation(nil)] {
      fake.set { $0.standard = .failure(error) }
      await #expect(throws: ImageError.missing) { try await loader.load(request(facts(), .cell)) }
    }
  }

  @Test func whatMayYetWorkSaysMoreThanWhatWillNot() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set { $0.device = .failure(.missing) }
    await #expect(throws: ImageError.unavailable) { try await loader.load(request(facts(device: "x"))) }
    fake.set {
      $0.device = .failure(.unavailable)
      $0.standard = .failure(AppError.gone)
    }
    await #expect(throws: ImageError.unavailable) { try await loader.load(request(facts(device: "x"))) }
  }

  @Test func whatCannotBeDecodedIsNotKept() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set { $0.standard = .success(Data("<html>".utf8)) }
    await #expect(throws: ImageError.undecodable) { try await loader.load(request()) }
    #expect(loader.sizes.thumbnails == 0)
    fake.set { $0.standard = Result { try Fake.picture() } }
    #expect(try await loader.load(request()).image.width == 40)
  }

  @Test func aDamagedFileHealsItself() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set { $0.standard = Result { try Fake.picture() } }
    _ = try await loader.load(request())
    let file = try #require(fake.scratch.files.first)
    let size = try Data(contentsOf: file).count
    try Data(repeating: 0, count: size).write(to: file)
    #expect(try await loader.load(request()).image.width == 40)
    #expect(fake.asked.count == 2)
    #expect(try await loader.load(request()).image.width == 40)
    #expect(fake.asked.count == 2)
  }

  @Test func aLockedPhotoLeavesNothingOnTheDisk() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set { $0.standard = Result { try Fake.picture() } }
    let locked = facts(locked: true)
    for purpose in [ImagePurpose.cell, .card, .preview, .original] { _ = try await loader.load(request(locked, purpose)) }
    #expect(try await keep(loader, request(locked)) == .here)
    #expect(fake.scratch.files.isEmpty && fake.asked.count == 4)
  }

  @Test(.timeLimit(.minutes(1))) func thoseWhoWantTheSameShareOneRequestAndItEndsWithTheLast() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set {
      $0.standard = Result { try Fake.picture() }
      $0.holds = true
    }
    let first = Task { try await loader.load(request()) }, second = Task { try await loader.load(request()) }
    while fake.asked.isEmpty { try await Task.sleep(for: .milliseconds(1)) }
    try await Task.sleep(for: .milliseconds(30))
    first.cancel()
    try await Task.sleep(for: .milliseconds(30))
    fake.set { $0.holds = false }
    #expect(try await second.value.image.width == 40)
    #expect(fake.asked.count == 1)
    await #expect(throws: CancellationError.self) { try await first.value }

    fake.set { $0.holds = true }
    let third = Task { try await loader.load(request(facts(hash: [8]))) }
    while fake.asked.count < 2 { try await Task.sleep(for: .milliseconds(1)) }
    third.cancel()
    // Ends although the server never answers.
    await #expect(throws: CancellationError.self) { try await third.value }
    fake.set { $0.holds = false }
    #expect(try await loader.load(request(facts(hash: [8]))).image.width == 40)
  }

  @Test(.timeLimit(.minutes(1))) func afterAClearNothingOfBeforeCanCome() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set {
      $0.standard = Result { try Fake.picture() }
      $0.holds = true
    }
    let under = Task { try await loader.load(request()) }
    while fake.asked.isEmpty { try await Task.sleep(for: .milliseconds(1)) }
    await loader.clear()
    await #expect(throws: ImageError.over) { try await under.value }
    fake.set { $0.holds = false }
    try await Task.sleep(for: .milliseconds(30))
    #expect(fake.scratch.files.isEmpty)
  }

  private func keep(_ loader: ImageLoader, _ request: ImageRequest) async throws -> ImageLoader.Stored? {
    guard case let .server(picture)? = loader.first(request) else { return nil }
    return try await loader.keep(picture, used: 1)
  }

  @Test func keepingAheadAsksOnlyForWhatIsNotThere() async throws {
    let fake = Fake(), loader = fake.loader()
    fake.set { $0.standard = Result { try Fake.picture() } }
    #expect(try await keep(loader, request()) == .kept)
    #expect(try await keep(loader, request()) == .here)
    #expect(try await keep(loader, request(facts(remote: nil, device: "x"))) == nil)
    #expect(fake.asked == ["thumbnail thumbnail"])
  }

  /// What nobody asked for takes no place of those who did, and is the screen's when the screen asks for it too.
  @Test(.timeLimit(.minutes(1))) func whatIsBroughtAheadTakesNoPlaceAtTheGate() async throws {
    let fake = Fake(), loader = fake.loader(fetches: 1)
    fake.set {
      $0.standard = Result { try Fake.picture() }
      $0.holds = true
    }
    let ahead = Task { try await keep(loader, request(facts(hash: [9]))) }
    while fake.asked.isEmpty { try await Task.sleep(for: .milliseconds(1)) }
    let screen = Task { try await loader.load(request()) }
    while fake.asked.count < 2 { try await Task.sleep(for: .milliseconds(1)) }
    let same = Task { try await loader.load(request(facts(hash: [9]))) }
    try await Task.sleep(for: .milliseconds(20))
    ahead.cancel()
    fake.set { $0.holds = false }
    let (a, b) = (try await screen.value, try await same.value)
    #expect(a.image.width == 40 && b.image.width == 40)
    #expect(fake.asked.count == 2)
  }

  @Test(.timeLimit(.minutes(1))) func noMoreThanAFewAreAskedAtOnceAndWhoIsCancelledWaitingTakesNoPlace() async throws {
    let gate = Gate(2), inside = Mutex((now: 0, most: 0))
    try await withThrowingTaskGroup(of: Void.self) { group in
      for i in 0..<40 {
        group.addTask {
          let task = Task {
            try await gate.through {
              inside.withLock { $0 = ($0.now + 1, max($0.most, $0.now + 1)) }
              try? await Task.sleep(for: .milliseconds(1))
              inside.withLock { $0.now -= 1 }
            }
          }
          if i % 3 == 0 { task.cancel() }
          _ = await task.result
        }
      }
      try await group.waitForAll()
    }
    #expect(inside.withLock { $0.most } <= 2 && inside.withLock { $0.now } == 0)
    // Both places are free again.
    async let a = gate.through { 1 }, b = gate.through { 2 }
    #expect(try await a + b == 3)
  }
}

struct RetriesTests {
  @Test func whatMayWorkLaterWaitsLongerEachTimeAndWhatWillNotWaitsForEver() {
    let time = Time(), retries = Retries<Int> { time.now }
    #expect(retries.mayTry(1) && retries.wait == nil)
    for expected in [2.0, 4, 8, 16, 32, 60, 60] {
      retries.failed(1, .unavailable)
      #expect(!retries.mayTry(1) && retries.wait == expected)
      time.advance(expected)
      #expect(retries.mayTry(1) && retries.wait == nil)
    }
    retries.failed(2, .missing)
    retries.failed(3, .undecodable)
    time.advance(1_000_000)
    #expect(!retries.mayTry(2) && !retries.mayTry(3))
    retries.recovered()
    #expect(!retries.mayTry(2) && !retries.mayTry(3) && retries.mayTry(1))
  }

  @Test func theServerIsBackAndNobodyWaits() {
    let time = Time(), retries = Retries<Int> { time.now }
    for n in 0..<5 { for _ in 0..<n + 1 { retries.failed(n, .unavailable) } }
    retries.recovered()
    for n in 0..<5 { #expect(retries.mayTry(n)) }
  }

  @Test func afterASuccessItBeginsAnew() {
    let time = Time(), retries = Retries<Int> { time.now }
    for _ in 0..<4 { retries.failed(1, .unavailable) }
    retries.succeeded(1)
    retries.failed(1, .unavailable)
    #expect(retries.wait == 2)
  }
}

struct PhotoCatalogTests {
  private final class Rows: Sendable {
    let state = Mutex((rows: [RowKey: PhotoFacts](), asked: [[RowKey]](), fails: false, holds: false))
    func read(_ keys: [RowKey]) async throws -> [RowKey: PhotoFacts] {
      let found = try state.withLock { state in
        state.asked.append(keys)
        if state.fails { throw AppError.unreachable }
        return state.rows.filter { keys.contains($0.key) }
      }
      while state.withLock({ $0.holds }) { try await Task.sleep(for: .milliseconds(1)) }
      return found
    }
  }

  private final class Heard: Sendable {
    let news = Mutex<[PhotoCatalog.News]>([])
    func add(_ new: PhotoCatalog.News) { news.withLock { $0.append(new) } }
    func next() async -> PhotoCatalog.News? {
      for _ in 0..<2_000 {
        if let first = news.withLock({ $0.isEmpty ? nil : $0.removeFirst() }) { return first }
        try? await Task.sleep(for: .milliseconds(1))
      }
      return nil
    }
  }

  private func catalog(_ rows: Rows) -> (PhotoCatalog, Heard) {
    let catalog = PhotoCatalog { try await rows.read($0) }, heard = Heard()
    catalog.listen(heard) { [weak heard] news in heard?.add(news) }
    return (catalog, heard)
  }

  private func key(_ n: Int64) -> RowKey { RowKey(low: n) }

  private func isFacts(_ known: PhotoCatalog.Known?) -> Bool { if case .facts? = known { true } else { false } }
  private func isMissing(_ known: PhotoCatalog.Known?) -> Bool { if case .missing? = known { true } else { false } }

  @Test func whatIsNotKnownIsReadInOneBatchAndTold() async {
    let rows = Rows(), (catalog, heard) = catalog(rows)
    rows.state.withLock { state in
      state.holds = true
      for n in 1...9 { state.rows[key(Int64(n))] = facts(row: Int64(n)) }
    }
    for n in 1...20 { #expect(catalog.facts(key(Int64(n))) == nil) }
    for _ in 0..<500 where rows.state.withLock({ $0.asked.isEmpty }) { try? await Task.sleep(for: .milliseconds(1)) }
    rows.state.withLock { $0.holds = false }
    var keys = Set<RowKey>()
    while keys.count < 20, let news = await heard.next() { keys.formUnion(news.keys) }
    #expect(keys.count == 20 && rows.state.withLock { $0.asked.count } <= 2)
    #expect(isFacts(catalog.facts(key(1))) && isMissing(catalog.facts(key(20))))
    #expect(rows.state.withLock { $0.asked.reduce(0) { $0 + $1.count } } == 20, "each once")
  }

  @Test func aChangeOfThePictureIsToldApartFromAChangeOfAMark() async {
    let rows = Rows(), (catalog, heard) = catalog(rows)
    rows.state.withLock { state in for n in 1...3 { state.rows[key(Int64(n))] = facts(row: Int64(n)) } }
    for n in 1...3 { _ = catalog.facts(key(Int64(n))) }
    var keys = Set<RowKey>()
    while keys.count < 3, let news = await heard.next() { keys.formUnion(news.keys) }
    rows.state.withLock { state in
      state.rows[key(1)] = facts(hash: [9, 9, 9, 9, 9], row: 1)
      state.rows[key(2)]?.city = "Berlin"
      state.rows[key(3)] = nil
    }
    catalog.refresh()
    #expect(isFacts(catalog.facts(key(1))), "what was known stays meanwhile")
    var changed = Set<RowKey>(), again = Set<RowKey>()
    while again.count < 3, let news = await heard.next() {
      again.formUnion(news.keys)
      changed.formUnion(news.changed)
    }
    #expect(changed == [key(1), key(3)])
    #expect(isMissing(catalog.facts(key(3))))
  }

  @Test func aReadThatFailedIsAskedAgainByWhoeverStillNeedsIt() async {
    let rows = Rows(), (catalog, heard) = catalog(rows)
    rows.state.withLock { state in
      state.fails = true
      state.rows[key(1)] = facts()
    }
    #expect(catalog.facts(key(1)) == nil)
    for _ in 0..<500 where rows.state.withLock({ $0.asked.isEmpty }) { try? await Task.sleep(for: .milliseconds(1)) }
    rows.state.withLock { $0.fails = false }
    for _ in 0..<500 where !isFacts(catalog.facts(key(1))) { try? await Task.sleep(for: .milliseconds(1)) }
    #expect(isFacts(catalog.facts(key(1))))
    #expect(await heard.next() != nil)
  }

  @Test func whatWasReadForAnotherAccountIsNotKept() async {
    let rows = Rows(), (catalog, _) = catalog(rows)
    rows.state.withLock { state in
      state.holds = true
      state.rows[key(1)] = facts()
    }
    _ = catalog.facts(key(1))
    for _ in 0..<500 where rows.state.withLock({ $0.asked.isEmpty }) { try? await Task.sleep(for: .milliseconds(1)) }
    catalog.clear()
    rows.state.withLock { $0.holds = false; $0.rows = [:] }
    for _ in 0..<500 {
      let now = catalog.facts(key(1))
      #expect(!isFacts(now))
      if isMissing(now) { break }
      try? await Task.sleep(for: .milliseconds(1))
    }
    #expect(isMissing(catalog.facts(key(1))))
  }

  @Test func aChangeWhileItIsReadIsReadAgain() async {
    let rows = Rows(), (catalog, heard) = catalog(rows)
    rows.state.withLock { state in state.rows[key(1)] = facts() }
    _ = catalog.facts(key(1))
    _ = await heard.next()
    rows.state.withLock { $0.holds = true }
    catalog.refresh()
    for _ in 0..<500 where rows.state.withLock({ $0.asked.count }) < 2 { try? await Task.sleep(for: .milliseconds(1)) }
    catalog.refresh()
    rows.state.withLock { $0.holds = false }
    for _ in 0..<500 where rows.state.withLock({ $0.asked.count }) < 3 { try? await Task.sleep(for: .milliseconds(1)) }
    #expect(rows.state.withLock { $0.asked.count } == 3)
  }

  @Test func itForgetsWhatWasSeenLongestAgo() async {
    let rows = Rows(), (catalog, _) = catalog(rows)
    let most = Int64(PhotoCatalog.most)
    for n in 1...most + 10 { _ = catalog.facts(key(n)) }
    for _ in 0..<2_000 where !isMissing(catalog.facts(key(most + 10))) || !isMissing(catalog.facts(key(most - 5))) {
      try? await Task.sleep(for: .milliseconds(1))
    }
    catalog.refresh()
    #expect(catalog.facts(key(most / 2)) == nil || isMissing(catalog.facts(key(most / 2))))
  }
}

final class Held<T: Sendable>: Sendable {
  private let value: Mutex<T>
  init(_ value: T) { self.value = Mutex(value) }
  func withLock<R: Sendable>(_ body: (inout T) -> R) -> R {
    value.withLock { value -> R in body(&value) }
  }
}

struct LibraryPicturesTests {
  private final class Rig: Sendable {
    let fake = Fake()
    let rows = Held<[RowKey: PhotoFacts]>([:])
    let time = Time()
    let heard = Held<[Set<RowKey>?]>([])
    let catalog: PhotoCatalog
    let pictures: LibraryPictures
    let isUp = Held(true)

    init(width: Int = 8) {
      let rows = rows, time = time, isUp = isUp
      catalog = PhotoCatalog { keys in rows.withLock { $0.filter { keys.contains($0.key) } } }
      pictures = LibraryPictures(
        catalog, fake.loader(), SquareStore(fake.scratch.url.appendingPathComponent("s"), slots: 64), width: width,
        now: { time.now }, isWorthTrying: { isUp.withLock { $0 } }
      )
      pictures.listen { [heard] key in heard.withLock { $0.append(key) } }
    }

    /// As a worker does: asks, and when there is something to ask again for, asks again.
    func answer(_ key: RowKey, side: Int) async -> ThumbAnswer {
      for _ in 0..<2_000 {
        let answer = pictures.square(key, side: side)
        if case .pending = answer { try? await Task.sleep(for: .milliseconds(1)) } else { return answer }
      }
      return .pending
    }

    func add(_ facts: PhotoFacts) -> RowKey {
      rows.withLock { $0[facts.ref.row] = facts }
      return facts.ref.row
    }
  }

  private func width(_ answer: ThumbAnswer) -> Int? { if case let .image(image) = answer { image.width } else { nil } }
  private func isUnavailable(_ answer: ThumbAnswer) -> Bool { if case .unavailable = answer { true } else { false } }

  @Test func aSquareComesFromTheServerOnceInWhateverSize() async {
    let rig = Rig(), key = rig.add(facts())
    rig.fake.set { $0.standard = Result { try Fake.picture() } }
    let small = width(await rig.answer(key, side: 70))
    #expect(small == 70 || small == 64)
    #expect(width(await rig.answer(key, side: 120)) == 80, "what it has")
    #expect(width(await rig.answer(key, side: 64)) == 64)
    #expect(rig.fake.asked == ["thumbnail thumbnail"])
  }

  @Test func theSmallOnesAreOnTheDiskForTheNextStart() async {
    let rig = Rig(), key = rig.add(facts(remote: nil, device: "x"))
    rig.fake.set { $0.device = .success(120) }
    #expect(width(await rig.answer(key, side: 120)) == 120)
    let next = LibraryPictures(
      rig.catalog, rig.fake.loader(), SquareStore(rig.fake.scratch.url.appendingPathComponent("s"), slots: 64)
    )
    let asked = rig.fake.asked.count
    #expect(width(next.square(key, side: 66)) == 64)
    #expect(rig.fake.asked.count == asked)
  }

  /// What the furthest level of the grid asks for is kept for the nearer ones (#1545).
  @Test func aCellSmallerThanTheKeptSquareIsMadeAsLargeAsIt() async {
    let rig = Rig(), server = rig.add(facts()), device = rig.add(facts(remote: nil, device: "x", row: 2))
    rig.fake.set {
      $0.standard = Result { try Fake.picture() }
      $0.device = .success(64)
    }
    #expect(width(await rig.answer(server, side: 20)) == 64)
    #expect(width(await rig.answer(device, side: 20)) == 64)
    #expect(rig.fake.state.withLock { $0.sides } == [64])
    _ = await rig.answer(device, side: 66)
    #expect(rig.fake.state.withLock { $0.sides } == [64], "the kept one serves the nearer level")
  }

  @Test func aCellLargerThanTheKeptSquareIsMadeInItsOwnSize() async {
    let rig = Rig(), key = rig.add(facts(remote: nil, device: "x"))
    rig.fake.set { $0.device = .success(66) }
    _ = await rig.answer(key, side: 66)
    #expect(rig.fake.state.withLock { $0.sides } == [66])
  }

  @Test func aPhotoThatIsNotThereIsNotAskedForAnywhere() async {
    let rig = Rig()
    #expect(isUnavailable(await rig.answer(RowKey(low: 99), side: 120)))
    #expect(rig.fake.asked.isEmpty)
  }

  @Test func whatFailedIsNotAskedForWithEveryFrameAndComesBackWithTheServer() async {
    let rig = Rig(), key = rig.add(facts())
    for _ in 0..<50 { _ = await rig.answer(key, side: 120) }
    #expect(isUnavailable(await rig.answer(key, side: 120)) && rig.fake.asked.count == 1)
    rig.fake.set { $0.standard = Result { try Fake.picture() } }
    rig.pictures.recovered()
    #expect(rig.heard.withLock { $0.contains(nil) })
    #expect(width(await rig.answer(key, side: 120)) == 80)
  }

  @Test func whatIsGoneForGoodIsAskedAgainOnlyWhenThePhotoIsAnother() async {
    let rig = Rig(), key = rig.add(facts())
    rig.fake.set { $0.standard = .failure(AppError.gone) }
    #expect(isUnavailable(await rig.answer(key, side: 120)))
    rig.pictures.recovered()
    #expect(isUnavailable(await rig.answer(key, side: 120)) && rig.fake.asked.count == 1)
    _ = rig.add(facts(hash: [9, 9, 9, 9, 9]))
    rig.catalog.refresh()
    rig.fake.set { $0.standard = Result { try Fake.picture() } }
    for _ in 0..<2_000 where width(rig.pictures.square(key, side: 120)) == nil { try? await Task.sleep(for: .milliseconds(1)) }
    #expect(width(await rig.answer(key, side: 120)) == 80)
  }

  @Test func aPictureOfBeforeTheEditIsNeverGivenOut() async {
    let rig = Rig(), key = rig.add(facts(remote: nil, device: "x", hash: nil, deviceVersion: 1))
    rig.fake.set { $0.device = .success(100) }
    while case .pending = rig.pictures.square(key, side: 200), rig.heard.withLock({ $0.count }) < 2 {
      try? await Task.sleep(for: .milliseconds(1))
    }
    _ = rig.add(facts(remote: nil, device: "x", hash: nil, deviceVersion: 2))
    rig.fake.set { $0.device = .success(50) }
    rig.heard.withLock { $0 = [] }
    rig.catalog.refresh()
    for _ in 0..<2_000 where rig.heard.withLock({ $0.isEmpty }) { try? await Task.sleep(for: .milliseconds(1)) }
    #expect(width(await rig.answer(key, side: 200)) == 50)
  }

  @Test func oneThatWasUnderWayWhenThePhotoWasEditedIsNotGivenOutEither() async {
    let rig = Rig(), key = rig.add(facts(remote: nil, device: "x", hash: nil, deviceVersion: 1))
    rig.fake.set {
      $0.device = .success(100)
      $0.deviceHolds = true
    }
    while rig.fake.asked.isEmpty {
      _ = rig.pictures.square(key, side: 200)
      try? await Task.sleep(for: .milliseconds(1))
    }
    _ = rig.add(facts(remote: nil, device: "x", hash: nil, deviceVersion: 2))
    rig.heard.withLock { $0 = [] }
    rig.catalog.refresh()
    for _ in 0..<2_000 where rig.heard.withLock({ $0.isEmpty }) { try? await Task.sleep(for: .milliseconds(1)) }
    rig.fake.set {
      $0.device = .success(50)
      $0.deviceHolds = false
    }
    #expect(width(await rig.answer(key, side: 200)) == 50)
  }

  @Test func theNewestIsFetchedFirstAndWhatScrolledAwayNotAtAll() async throws {
    let rig = Rig(width: 1)
    rig.fake.set {
      $0.standard = Result { try Fake.picture() }
      $0.holds = true
    }
    let keys = (1...5).map { rig.add(facts(remote: RemoteId(high: 1, low: UInt64($0)), row: Int64($0))) }
    for key in keys { _ = rig.pictures.square(key, side: 120) }
    for _ in 0..<2_000 where rig.heard.withLock({ $0.count }) < 5 { try await Task.sleep(for: .milliseconds(1)) }
    for key in keys { _ = rig.pictures.square(key, side: 120) }
    rig.pictures.cancel(keys[3], side: 120)
    rig.heard.withLock { $0 = [] }
    rig.fake.set { $0.holds = false }
    for _ in 0..<2_000 where rig.heard.withLock({ $0.count }) < 4 { try await Task.sleep(for: .milliseconds(1)) }
    let order = rig.heard.withLock { $0.compactMap { $0?.first?.low } }
    // The first was under way already; of the others the newest came first.
    #expect(order == [1, 5, 3, 2])
  }

  @Test(.timeLimit(.minutes(1))) func anotherAccountGetsNothingOfTheOneBefore() async {
    let rig = Rig(), key = rig.add(facts())
    rig.fake.set { $0.standard = Result { try Fake.picture() } }
    #expect(width(await rig.answer(key, side: 120)) != nil)
    await rig.pictures.clear()
    rig.rows.withLock { $0 = [:] }
    rig.fake.set { $0.standard = .failure(AppError.unreachable) }
    #expect(isUnavailable(await rig.answer(key, side: 64)))
    #expect(rig.fake.scratch.files.filter { !$0.path.contains("/s/") }.isEmpty)
  }

  @Test func withoutAServerTheTimerStaysStill() async throws {
    let rig = Rig(), key = rig.add(facts())
    rig.isUp.withLock { $0 = false }
    #expect(isUnavailable(await rig.answer(key, side: 120)))
    #expect(!rig.heard.withLock { $0.contains(nil) })
  }

  @Test func whatShowsIsTheSameAfterTheUpload() async {
    let rig = Rig(), key = rig.add(facts(remote: nil, device: "x", hash: nil))
    rig.fake.set { $0.device = .success(100) }
    #expect(width(await rig.answer(key, side: 100)) == 100)
    // The same row, now with a place on the server: the device's copy still comes first.
    _ = rig.add(facts(device: "x", hash: nil))
    rig.catalog.refresh()
    try? await Task.sleep(for: .milliseconds(30))
    #expect(width(await rig.answer(key, side: 100)) == 100 && !rig.fake.asked.contains("thumbnail thumbnail"))
  }

  @Test func aCardIsUncropped() async {
    let rig = Rig(), key = rig.add(facts())
    rig.fake.set { $0.standard = Result { try Fake.picture() } }
    let card = await rig.pictures.picture(key, short: 40)
    #expect(card?.width == 60 && card?.height == 40)
    #expect(await rig.pictures.picture(RowKey(low: 99), short: 40) == nil)
  }
}

/// Nothing of a locked photo is kept: not on the disk, not after its folder closed, and what was kept before it was locked goes.
struct LockedPicturesTests {
  private func answer(_ pictures: LibraryPictures, _ key: RowKey, side: Int) async -> ThumbAnswer {
    for _ in 0..<2_000 {
      let answer = pictures.square(key, side: side)
      if case .pending = answer { try? await Task.sleep(for: .milliseconds(1)) } else { return answer }
    }
    return .pending
  }

  private func isImage(_ answer: ThumbAnswer) -> Bool { if case .image = answer { true } else { false } }

  @Test func aPhotoThatWasJustLockedLeavesTheDiskAndTheSmallSquares() async throws {
    let fake = Fake(), loader = fake.loader(), folder = fake.scratch.url.appendingPathComponent("s"), photo = facts()
    fake.set { $0.standard = Result { try Fake.picture() } }
    let catalog = PhotoCatalog { _ in [photo.ref.row: photo] }
    let pictures = LibraryPictures(catalog, loader, SquareStore(folder, slots: 64))
    #expect(isImage(await answer(pictures, photo.ref.row, side: 64)))
    _ = try await loader.load(ImageRequest(photo, .preview, side: 400))
    #expect(fake.scratch.files.filter { !$0.path.contains("/s/") }.count == 2)
    let id = try #require(SquareId(PhotoPicture(photo)))
    #expect(SquareStore(folder, slots: 64).get(id) != nil)
    pictures.forget([photo])
    #expect(fake.scratch.files.filter { !$0.path.contains("/s/") }.isEmpty)
    #expect(SquareStore(folder, slots: 64).get(id) == nil)
  }

  @Test(.timeLimit(.minutes(1))) func theFoldersPicturesAreKeptNowhereAndDroppedWhenItCloses() async throws {
    let fake = Fake(), loader = fake.loader(), photo = facts(locked: true)
    fake.set { $0.standard = Result { try Fake.picture() } }
    let catalog = PhotoCatalog { _ in [photo.ref.row: photo] }
    let pictures = LibraryPictures.keptNowhere(catalog, loader)
    #expect(isImage(await answer(pictures, photo.ref.row, side: 120)))
    _ = pictures.square(photo.ref.row, side: 120)
    for _ in 0..<2_000 where pictures.held == 0 { try await Task.sleep(for: .milliseconds(1)) }
    #expect(pictures.held == 1, "fetched again and not yet taken")
    #expect(fake.scratch.files.isEmpty, "no file, no small square")
    await pictures.drop()
    #expect(pictures.held == 0)
    #expect(catalog.facts(photo.ref.row) == nil, "nothing known of it either")
  }

  private struct Store: PictureStore {
    func read(_: String) async -> Data? { Data([1]) }
    func write(_: String, _: Data) async {}
  }

  @Test func theViewersPreviewsOfALockedPhotoGoIntoNoStore() {
    #expect(ViewerServerPictures.store(Store(), false) != nil)
    #expect(ViewerServerPictures.store(Store(), true) == nil)
  }

  @Test func aRowOfTheLockedFolderIsKeptNowhere() throws {
    var row = ViewerRow(ref: AssetRef(row: RowKey(low: 1), remote: remote, device: nil)!, createdAt: 0)
    #expect(!ViewerServerPictures.isLocked(row))
    row.visibility = .locked
    #expect(ViewerServerPictures.isLocked(row))
  }
}

/// The viewer keeps the previews it opened in the grid's preview cache, under its limit, so a photo opened once opens again
/// without the server (G10).
struct ViewerPreviewStoreTests {
  @Test func whatTheViewerWritesItReadsAgainFromThePreviewCache() async throws {
    let fake = Fake(), loader = fake.loader(), store = loader.viewerPreviews
    #expect(await store.read("preview-a") == nil)
    let data = try Fake.picture()
    await store.write("preview-a", data)
    #expect(await store.read("preview-a") == data)
    #expect(await fake.loader().viewerPreviews.read("preview-a") == data, "on the disk, for the next launch")
    #expect(fake.scratch.files.allSatisfy { $0.path.contains("/p/") }, "in the preview cache")
  }

  @Test func clearingTheCachesClearsTheViewersPreviews() async throws {
    let fake = Fake(), loader = fake.loader()
    await loader.viewerPreviews.write("preview-a", try Fake.picture())
    await loader.clear()
    #expect(await loader.viewerPreviews.read("preview-a") == nil)
  }

  @Test func aPhotoThatWasJustLockedLeavesTheViewersPreviewsToo() async throws {
    let fake = Fake(), loader = fake.loader(), photo = facts()
    let name = ViewerServerPictures.name(try #require(photo.ref.remote), photo.thumbHash.map { Data($0) })
    await loader.viewerPreviews.write(name, try Fake.picture())
    loader.forget(PhotoPicture(photo))
    #expect(await loader.viewerPreviews.read(name) == nil)
    #expect(fake.scratch.files.isEmpty)
  }
}
