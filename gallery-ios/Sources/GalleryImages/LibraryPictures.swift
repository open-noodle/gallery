import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import QuartzCore
import Synchronization

/// The grid's pictures: small squares from the disk, thumbnails from the cache, and what has to be fetched, newest first and a few
/// at a time. A worker that asks never waits for the photo library or the network.
public final class LibraryPictures: ThumbnailSource {
  private struct Slot: Hashable {
    let key: RowKey
    let side: Int
  }

  /// What a failure was about. A photo that changed, or is found elsewhere, is another.
  private struct Attempt: Hashable {
    let photo: PhotoPicture
    let side: Int
  }

  private struct State {
    var waiting: [(slot: Slot, id: Int)] = []
    /// What is asked for, waiting or under way, by the number of its request.
    var asked: [Slot: Int] = [:]
    var running: [Int: Task<Void, Never>] = [:]
    var next = 0
    /// Fetched, and not yet taken by the worker that asked.
    var arrived: [Slot: Arrived] = [:]
    var order: [Slot] = []
    /// What can be asked for again, and when to say so.
    var tell: (@Sendable (RowKey?) -> Void)?
    var retry: Task<Void, Never>?
  }

  private struct Arrived: @unchecked Sendable {
    let image: CGImage
    let version: Int64
  }

  /// Cells no larger than this are drawn from the small squares.
  static let small = 80
  /// Two screens of the densest level of the largest iPad.
  static let mostWaiting = 8_000
  static let mostArrived = 400

  private let catalog: PhotoCatalog
  private let loader: ImageLoader
  private let squares: SquareStore
  private let retries: Retries<Attempt>
  private let width: Int
  /// Not while the server is known not to answer: `recovered` comes when it does.
  private let isWorthTrying: @Sendable () -> Bool
  private let state = Mutex(State())

  public convenience init(
    _ catalog: PhotoCatalog, _ loader: ImageLoader, folder: URL, isWorthTrying: @escaping @Sendable () -> Bool
  ) { self.init(catalog, loader, SquareStore(folder), isWorthTrying: isWorthTrying) }

  init(
    _ catalog: PhotoCatalog, _ loader: ImageLoader, _ squares: SquareStore, width: Int = 8,
    now: @escaping @Sendable () -> Double = { CACurrentMediaTime() }, isWorthTrying: @escaping @Sendable () -> Bool = { true }
  ) {
    self.catalog = catalog
    self.loader = loader
    self.squares = squares
    self.width = width
    self.isWorthTrying = isWorthTrying
    retries = Retries(now: now)
    catalog.listen(self) { [weak self] in self?.came($0) }
  }

  /// `tell` says that a photo, or with nil everything, can be asked for again. Any thread. For one grid's worth of pictures: the
  /// last who asked is told.
  public func listen(_ tell: @escaping @Sendable (RowKey?) -> Void) { state.withLock { $0.tell = tell } }

  private func came(_ news: PhotoCatalog.News) {
    for key in news.changed { forget(key) }
    guard let tell = state.withLock({ $0.tell }) else { return }
    for key in news.keys { tell(key) }
  }

  /// The server answers again, or may be read again.
  public func recovered() {
    retries.recovered()
    state.withLock { $0.tell }?(nil)
  }

  /// Another account.
  public func clear() async {
    let running = state.withLock { state in
      defer {
        state.waiting = []
        state.asked = [:]
        state.arrived = [:]
        state.order = []
      }
      return Array(state.running.values)
    }
    for task in running { task.cancel() }
    for task in running { await task.value }
    catalog.clear()
    retries.clear()
    squares.clear()
    await loader.clear()
  }

  // MARK: What the grid asks

  public func square(_ key: RowKey, side: Int) -> ThumbAnswer {
    guard let known = catalog.facts(key) else { return .pending }
    guard case let .facts(facts) = known else { return .unavailable }
    let request = ImageRequest(facts, .cell, side: side)
    guard case let .photo(photo) = request.subject else { return .unavailable }
    let slot = Slot(key: key, side: side), id = SquareId(photo)
    if side <= Self.small, let id, let image = squares.get(id) { return .image(image) }
    if let image = take(slot, photo.version) {
      return .image(image)
    }
    if let first = loader.first(request), case let .server(picture) = first,
      let image = loader.onDisk(picture, side: side, isSquare: true)
    {
      if let id { squares.put(id, image) }
      return .image(image)
    }
    guard retries.mayTry(Attempt(photo: photo, side: side)) else { return .unavailable }
    ask(slot, request)
    return .pending
  }

  public func cancel(_ key: RowKey, side: Int) {
    let slot = Slot(key: key, side: side)
    let task = state.withLock { state -> Task<Void, Never>? in
      guard let id = state.asked.removeValue(forKey: slot) else { return nil }
      return state.running[id]
    }
    task?.cancel()
  }

  public func hash(_ key: RowKey) -> [UInt8]? {
    if case let .facts(facts)? = catalog.facts(key) { facts.thumbHash } else { nil }
  }

  public func picture(_ key: RowKey, short: Int) async -> CGImage? {
    guard let facts = await known(key) else { return nil }
    return try? await loader.load(ImageRequest(facts, .card, side: short)).image
  }

  /// Waits for what is not known yet, for a moment.
  private func known(_ key: RowKey) async -> PhotoFacts? {
    for _ in 0..<100 {
      switch catalog.facts(key) {
      case let .facts(facts): return facts
      case .missing: return nil
      case nil: if (try? await Task.sleep(for: .milliseconds(20))) == nil { return nil }
      }
    }
    return nil
  }

  // MARK: Fetching

  private func take(_ slot: Slot, _ version: Int64) -> CGImage? {
    state.withLock { state in
      guard let arrived = state.arrived.removeValue(forKey: slot) else { return nil }
      return arrived.version == version ? arrived.image : nil
    }
  }

  private func forget(_ key: RowKey) {
    state.withLock { state in for slot in state.arrived.keys where slot.key == key { state.arrived[slot] = nil } }
  }

  private func ask(_ slot: Slot, _ request: ImageRequest) {
    state.withLock { state in
      guard state.asked[slot] == nil else { return }
      state.next += 1
      state.asked[slot] = state.next
      state.waiting.append((slot, state.next))
      if state.waiting.count > Self.mostWaiting {
        // What was asked for longest ago is long out of sight.
        for old in state.waiting.prefix(Self.mostWaiting / 4) where state.asked[old.slot] == old.id { state.asked[old.slot] = nil }
        state.waiting.removeFirst(Self.mostWaiting / 4)
      }
      start(&state)
    }
  }

  private func start(_ state: inout State) {
    while state.running.count < width, let (slot, id) = state.waiting.popLast() {
      guard state.asked[slot] == id else { continue }
      state.running[id] = Task(priority: .userInitiated) { [self] in await fetch(slot, id) }
    }
  }

  private func fetch(_ slot: Slot, _ id: Int) async {
    var answer: Result<CGImage, any Error> = .failure(CancellationError())
    var version: Int64 = 0, attempt: Attempt?
    if case let .facts(facts)? = catalog.facts(slot.key) {
      version = facts.contentVersion
      let tried = Attempt(photo: PhotoPicture(facts), side: slot.side)
      attempt = tried
      do {
        let loaded = try await loader.load(ImageRequest(facts, .cell, side: slot.side))
        answer = .success(loaded.image)
        if loaded.isExact, let id = SquareId(tried.photo) { squares.put(id, loaded.image) }
        // Another size because the server cannot be asked is shown, and asked for again when it can.
        if loaded.isExact { retries.succeeded(tried) } else { retries.failed(tried, .unavailable) }
      } catch {
        answer = .failure(error)
      }
    }
    let image = try? answer.get()
    if case let .failure(error) = answer, let attempt, !(error is CancellationError), (error as? ImageError) != .over {
      retries.failed(attempt, ImageError(error))
    }
    let tell = state.withLock { state -> (@Sendable (RowKey?) -> Void)? in
      state.running[id] = nil
      defer { start(&state) }
      guard state.asked[slot] == id else { return nil }
      state.asked[slot] = nil
      if let image {
        state.arrived[slot] = Arrived(image: image, version: version)
        state.order.append(slot)
        if state.order.count > Self.mostArrived { state.arrived[state.order.removeFirst()] = nil }
      }
      return state.tell
    }
    retryLater()
    // Also when it failed: whoever waits is told that there is nothing now.
    tell?(slot.key)
  }

  /// One timer for everything that failed.
  private func retryLater() {
    guard let wait = retries.wait, isWorthTrying() else { return }
    state.withLock { state in
      guard state.retry == nil else { return }
      state.retry = Task { [weak self] in
        try? await Task.sleep(for: .seconds(max(wait, 2)))
        guard let self else { return }
        let tell = self.state.withLock { state in
          state.retry = nil
          return state.tell
        }
        guard isWorthTrying() else { return }
        tell?(nil)
        retryLater()
      }
    }
  }
}

extension ImageLoader {
  /// Where a request would look first.
  func first(_ request: ImageRequest) -> ImageLocation? { locations(request, preferRemote: prefersRemote).first }
}
