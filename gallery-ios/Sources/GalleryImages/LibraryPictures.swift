import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import QuartzCore
import Synchronization

/// The grid's pictures: small squares from the disk, thumbnails from the cache, and what has to be fetched, a few at a time: what is
/// on screen first, as it is read, then what may be next, then what was asked for last. A worker that asks never waits for the photo
/// library or the network.
public final class LibraryPictures: ThumbnailSource {
  /// What a failure was about. A photo that changed, or is found elsewhere, is another.
  private struct Attempt: Hashable {
    let photo: PhotoPicture
    let side: Int
  }

  private struct State {
    var waiting = Line<ThumbJob>()
    /// How many of the line's order are on screen.
    var onScreen = 0
    /// What is under way and still wanted, by the number of its fetch.
    var running: [ThumbJob: Int] = [:]
    /// Also what is not wanted any more and has not ended yet.
    var tasks: [Int: Task<Void, Never>] = [:]
    var next = 0
    /// Fetched, and not yet taken by the worker that asked.
    var arrived: [ThumbJob: Arrived] = [:]
    var order: [ThumbJob] = []
    /// What can be asked for again, and when to say so.
    var tell: (@Sendable (Set<RowKey>?) -> Void)?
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

  /// How large the picture of a cell is made. Its small square is kept for every level, so it never has less than that holds: the
  /// furthest level's cells are 20 pixels, and the nearer ones would show those enlarged.
  private static func made(_ side: Int) -> Int { max(side, SquareStore.side) }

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

  /// `tell` says that photos, or with nil everything, can be asked for again. Any thread. For one grid's worth of pictures: the
  /// last who asked is told.
  public func listen(_ tell: @escaping @Sendable (Set<RowKey>?) -> Void) { state.withLock { $0.tell = tell } }

  private func came(_ news: PhotoCatalog.News) {
    for key in news.changed { forget(key) }
    state.withLock { $0.tell }?(news.keys)
  }

  /// The server answers again, or may be read again.
  public func recovered() {
    retries.recovered()
    state.withLock { $0.tell }?(nil)
  }

  /// The locked folder's: small squares in no file, and what is fetched through a loader that keeps no locked picture. Made
  /// at each opening and `drop`ped at its closing.
  public static func keptNowhere(_ catalog: PhotoCatalog, _ loader: ImageLoader) -> LibraryPictures {
    LibraryPictures(catalog, loader, .nowhere)
  }

  /// Photos that were just locked: what the disk and this one kept of them goes.
  public func forget(_ photos: [PhotoFacts]) {
    for facts in photos {
      var photo = PhotoPicture(facts)
      photo.isLocked = false
      if let id = SquareId(photo) { squares.remove(id) }
      loader.forget(photo)
      forget(facts.ref.row)
    }
  }

  /// Nothing it fetched stays, nor anything under way; the loader and its caches stay as they are.
  public func drop() async {
    let running = state.withLock { state in
      defer {
        state.waiting = Line()
        state.onScreen = 0
        state.running = [:]
        state.arrived = [:]
        state.order = []
        state.tell = nil
        state.retry?.cancel()
        state.retry = nil
      }
      return Array(state.tasks.values)
    }
    tellDemand()
    for task in running { task.cancel() }
    for task in running { await task.value }
    catalog.clear()
    retries.clear()
  }

  /// How many pictures it holds that nobody has taken yet. For tests.
  var held: Int { state.withLock { $0.arrived.count } }

  /// Another account.
  public func clear() async {
    let running = state.withLock { state in
      defer {
        state.waiting = Line()
        state.onScreen = 0
        state.running = [:]
        state.arrived = [:]
        state.order = []
      }
      return Array(state.tasks.values)
    }
    tellDemand()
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
    let made = Self.made(side), request = ImageRequest(facts, .cell, side: made)
    guard case let .photo(photo) = request.subject else { return .unavailable }
    let slot = ThumbJob(key: key, side: side), id = SquareId(photo)
    if side <= Self.small, let id, let image = squares.get(id) { return .image(image) }
    if let image = take(slot, photo.version) {
      return .image(image)
    }
    if let first = loader.first(request), case let .server(picture) = first,
      let image = loader.onDisk(picture, side: made, isSquare: true)
    {
      if let id { squares.put(id, image) }
      return .image(image)
    }
    guard retries.mayTry(Attempt(photo: photo, side: side)) else { return .unavailable }
    ask(slot, request)
    return .pending
  }

  public func cancel(_ key: RowKey, side: Int) {
    let slot = ThumbJob(key: key, side: side)
    let task = state.withLock { state -> Task<Void, Never>? in
      state.waiting.remove(slot)
      // Its place is free at once, however long it takes to end. Taken with the next word: now, what is cancelled next would take it.
      return state.running.removeValue(forKey: slot).flatMap { state.tasks[$0] }
    }
    task?.cancel()
    tellDemand()
  }

  public func order(_ screen: [ThumbJob], then: [ThumbJob]) {
    state.withLock { state in
      state.waiting.order(screen + then)
      state.onScreen = screen.count
      start(&state)
    }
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

  private func take(_ slot: ThumbJob, _ version: Int64) -> CGImage? {
    state.withLock { state in
      guard let arrived = state.arrived.removeValue(forKey: slot) else { return nil }
      return arrived.version == version ? arrived.image : nil
    }
  }

  private func forget(_ key: RowKey) {
    state.withLock { state in for slot in state.arrived.keys where slot.key == key { state.arrived[slot] = nil } }
  }

  private func ask(_ slot: ThumbJob, _ request: ImageRequest) {
    state.withLock { state in
      guard state.running[slot] == nil else { return }
      state.waiting.add(slot)
      // What was asked for longest ago is long out of sight.
      if state.waiting.count > Self.mostWaiting { _ = state.waiting.drop(beyond: Self.mostWaiting * 3 / 4) }
      start(&state)
    }
    tellDemand()
  }

  /// Nothing that is under way for something else holds up what is on screen. What was given up for it waits again.
  private func start(_ state: inout State) {
    // Some may take their time to end, but not any number of them.
    while state.tasks.count < width * 4, let slot = state.waiting.best {
      if state.running.count >= width {
        guard isOnScreen(slot, state), let least = leastWanted(state) else { return }
        if let id = state.running.removeValue(forKey: least) { state.tasks[id]?.cancel() }
        state.waiting.add(least)
      }
      state.waiting.remove(slot)
      state.next += 1
      let id = state.next
      state.running[slot] = id
      state.tasks[id] = Task(priority: .userInitiated) { [self] in await fetch(slot, id) }
    }
  }

  private func isOnScreen(_ slot: ThumbJob, _ state: State) -> Bool { state.waiting.rank(slot).map { $0 < state.onScreen } ?? false }

  /// Of what is under way and not on screen.
  private func leastWanted(_ state: State) -> ThumbJob? {
    state.running.keys.filter { !isOnScreen($0, state) }.max { (state.waiting.rank($0) ?? .max) < (state.waiting.rank($1) ?? .max) }
  }

  /// Something is asked for that is not there yet.
  private func tellDemand() { loader.demand.grid { state.withLock { $0.waiting.count + $0.running.count } } }

  private func fetch(_ slot: ThumbJob, _ id: Int) async {
    var answer: Result<CGImage, any Error> = .failure(CancellationError())
    var version: Int64 = 0, attempt: Attempt?
    if case let .facts(facts)? = catalog.facts(slot.key) {
      version = facts.contentVersion
      let tried = Attempt(photo: PhotoPicture(facts), side: slot.side)
      attempt = tried
      do {
        let loaded = try await loader.load(ImageRequest(facts, .cell, side: Self.made(slot.side)))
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
    let tell = state.withLock { state -> (@Sendable (Set<RowKey>?) -> Void)? in
      state.tasks[id] = nil
      defer { start(&state) }
      guard state.running[slot] == id else { return nil }
      state.running[slot] = nil
      if let image {
        state.arrived[slot] = Arrived(image: image, version: version)
        state.order.append(slot)
        if state.order.count > Self.mostArrived { state.arrived[state.order.removeFirst()] = nil }
      }
      return state.tell
    }
    tellDemand()
    retryLater()
    // Also when it failed: whoever waits is told that there is nothing now.
    tell?([slot.key])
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
