import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// Keeps the index and the checksums true: looks when the app comes to the front, when it returns from a dialog, and while it
/// is in front whenever the library says something changed. Nothing is asked on a timer.
///
/// A scan needs neither a server nor an account. Hashing needs an account, because the account says which albums show.
public final class DeviceIndex: DeviceCatalog {
  public struct Timing: Sendable {
    /// A burst of changes is one more scan, not one each.
    public var betweenScans: Duration = .milliseconds(250)
    /// The library may be starting. After these the next change or the next return to the app asks again.
    public var retries: [Duration] = [.seconds(2), .seconds(10), .seconds(60)]
    /// Before the hasher starts again after the library refused to be read, or after it broke.
    public var refused: Duration = .seconds(30)
    /// Before what the server sent of iCloud ids is compared: a sync sends many.
    public var inherit: Duration = .seconds(2)
    public init() {}
  }

  /// Who waits for the next scan. Closed once there will be none.
  private struct Callers {
    var waiting: [CheckedContinuation<Void, Never>] = []
    var isClosed = false
  }

  /// What decides whether and for whom photos are hashed. `epoch` moves when albums are chosen.
  private struct Work: Hashable, Sendable {
    var account: AccountKey?
    var access: PhotoAccess
    var epoch = 0
  }

  public let index: LiveValue<IndexStatus>
  public let hashing: LiveValue<HashStatus>

  private let library: any PhotoLibrary
  private let store: any DeviceIndexStore
  private let session: LiveValue<SessionState>
  private let foreground: LiveValue<Bool>
  private let scanner: DeviceScanner
  private let hasher: DeviceHasher
  private let cloudIds: CloudIds
  private let clock: any Clock<Duration>
  private let timing: Timing
  private let now: @Sendable () -> Int64
  private let onProblem: @Sendable (String, any Error) -> Void

  private struct Watch: Hashable, Sendable {
    var isInFront = false
    var canRead: Bool
  }

  private let work: LiveValue<Work>
  private let watch: LiveValue<Watch>
  private let callers = Mutex(Callers())
  private let requests: AsyncStream<Void>
  private let ask: AsyncStream<Void>.Continuation
  private let read: AsyncStream<Set<DeviceKey>>
  private let postRead: AsyncStream<Set<DeviceKey>>.Continuation
  private let outdated: AsyncStream<DeviceKey>
  private let postOutdated: AsyncStream<DeviceKey>.Continuation
  private let tasks = Mutex<[Task<Void, Never>]>([])

  /// `onProblem` is for the log.
  public init(
    _ library: any PhotoLibrary, _ reader: any PhotoReader, _ store: any DeviceIndexStore, session: LiveValue<SessionState>,
    foreground: LiveValue<Bool>, conditions: LiveValue<HashConditions>, freeSpace: @escaping FreeSpace,
    clock: any Clock<Duration> = ContinuousClock(), timing: Timing = Timing(), hashTiming: DeviceHasher.Timing = .init(),
    now: @escaping @Sendable () -> Int64 = { milliseconds(Date()) },
    onProblem: @escaping @Sendable (String, any Error) -> Void = { _, _ in }
  ) {
    self.library = library
    self.store = store
    self.session = session
    self.foreground = foreground
    self.clock = clock
    self.timing = timing
    self.now = now
    self.onProblem = onProblem
    let access = library.access(), index = LiveValue(IndexStatus(access: access))
    self.index = index
    hashing = LiveValue(HashStatus(phase: .signedOut))
    watch = LiveValue(Watch(canRead: access.canRead))
    work = LiveValue(Work(account: Self.account(session.value), access: access))
    // Several at once are one.
    (requests, ask) = AsyncStream<Void>.makeStream(bufferingPolicy: .bufferingNewest(1))
    (read, postRead) = AsyncStream<Set<DeviceKey>>.makeStream()
    (outdated, postOutdated) = AsyncStream<DeviceKey>.makeStream()
    scanner = DeviceScanner(library, store) { seen, total in index.update { $0.phase = .scanning(seen: seen, total: total) } }
    cloudIds = CloudIds(library, store)
    hasher = DeviceHasher(
      store, library, reader, conditions: conditions, freeSpace: freeSpace, clock: clock, timing: hashTiming, now: now
    ) { [postOutdated] in postOutdated.yield($0) }
  }

  public func start() {
    let parts: [@Sendable () async -> Void] = [
      watchForeground, watchLibrary, scanOnRequest, lookAtOutdated, resolveCloudIds, watchSession, hash, count, showProgress, inherit,
    ]
    tasks.withLock { $0 += parts.map { part in Task { await part() } } }
  }

  /// Returns when nothing writes any more.
  public func stop() async {
    let running = tasks.withLock { tasks in
      defer { tasks = [] }
      return tasks
    }
    for task in running { task.cancel() }
    for task in running { await task.value }
  }

  // Scanning

  private func watchForeground() async {
    for await isInFront in foreground.values() {
      watch.update { $0.isInFront = isInFront }
      if isInFront { ask.yield() }
    }
  }

  /// Not before access was given: the library may ask for it as soon as somebody watches.
  private func watchLibrary() async {
    var watching: Task<Void, Never>?
    for await watch in watch.values() {
      watching?.cancel()
      guard watch.isInFront, watch.canRead else { continue }
      // Watched first, or a photo that comes between the two is seen by neither.
      let changes = library.changes()
      watching = Task { [ask] in for await _ in changes { ask.yield() } }
      ask.yield()
    }
    watching?.cancel()
  }

  private func scanOnRequest() async {
    var failures = 0
    for await _ in requests {
      let served = callers.withLock { callers in
        defer { callers.waiting = [] }
        return callers.waiting
      }
      let isRead = await scan()
      for caller in served { caller.resume() }
      if isRead {
        failures = 0
      } else if failures < timing.retries.count {
        let wait = timing.retries[failures]
        failures += 1
        Task { [clock, ask, foreground] in
          if (try? await clock.sleep(for: wait)) != nil, foreground.value { ask.yield() }
        }
      }
      try? await clock.sleep(for: timing.betweenScans)
    }
    // Cancelled. Nobody waits for what will not come.
    let left = callers.withLock { callers in
      callers.isClosed = true
      defer { callers.waiting = [] }
      return callers.waiting
    }
    for caller in left { caller.resume() }
  }

  private func scan() async -> Bool {
    let access = library.access()
    index.update { $0.access = access }
    guard let result = try? await scanner.scan() else { return true }
    if let failure = result.failure { onProblem("photo library", LibraryUnavailable(failure)) }
    let now = now()
    index.update { status in
      status.access = result.access
      status.phase = !result.access.canRead ? .noAccess : result.failure.map { .failed($0) } ?? .upToDate
      if result.isComplete { status.completedAt = now }
    }
    work.update { $0.access = result.access }
    watch.update { $0.canRead = result.access.canRead }
    if result.access.canRead { postRead.yield(result.read) }
    return result.failure == nil
  }

  /// Apart from the scans: a library full of photos takes its time, and the next photo does not wait for it.
  private func resolveCloudIds() async {
    for await keys in read {
      do {
        try await cloudIds.resolve(keys)
      } catch {
        if !Task.isCancelled { onProblem("iCloud ids", error) }
      }
    }
  }

  private func lookAtOutdated() async {
    for await key in outdated {
      do {
        try await scanner.look([key])
      } catch {
        if !Task.isCancelled { onProblem("a photo", error) }
      }
    }
  }

  // Hashing

  private static func account(_ state: SessionState) -> AccountKey? {
    if case let .active(session) = state { session.account } else { nil }
  }

  private func watchSession() async {
    for await state in session.values() { work.update { $0.account = Self.account(state) } }
  }

  private func hash() async {
    var running: Task<Void, Never>?
    for await work in work.values() {
      running?.cancel()
      await running?.value
      let blocked: HashPhase? = work.account == nil ? .signedOut : work.access.canRead ? nil : .noAccess
      hashing.update { $0.phase = blocked ?? .upToDate }
      if blocked == nil, let account = work.account { running = Task { await hash(account) } }
    }
    running?.cancel()
    await running?.value
  }

  private func hash(_ account: AccountKey) async {
    while !Task.isCancelled {
      do {
        try await hasher.run(account)
        // The library said no although it may be read: ask again, and not at once.
      } catch {
        if !Task.isCancelled { onProblem("hashing", error) }
      }
      if (try? await clock.sleep(for: timing.refused)) == nil { return }
      let access = library.access()
      work.update { $0.access = access }
    }
  }

  private func count() async {
    var counting: Task<Void, Never>?
    var last: AccountKey??
    for await work in work.values() where last != .some(work.account) {
      last = .some(work.account)
      counting?.cancel()
      await counting?.value
      hashing.update { $0.counts = HashCounts() }
      guard let account = work.account else { continue }
      counting = Task { [store, hashing, onProblem] in
        do {
          for try await counts in store.hashCounts(account) { hashing.update { $0.counts = counts } }
        } catch {
          if !Task.isCancelled { onProblem("counting", error) }
        }
      }
    }
    counting?.cancel()
  }

  private func showProgress() async {
    for await progress in hasher.progress.values() {
      hashing.update { status in
        if status.phase == .running || status.phase == .upToDate { status.phase = progress.isRunning ? .running : .upToDate }
        status.fetching = progress.fetching
        status.cloudWait = progress.cloudWait
      }
    }
  }

  /// What a sync brought of photos that are also here.
  private func inherit() async {
    do {
      for try await _ in store.cloudIdChanges() {
        try await clock.sleep(for: timing.inherit)
        try await store.inheritChecksums()
      }
    } catch {
      if !Task.isCancelled { onProblem("inherited checksums", error) }
    }
  }

  // For screens

  public func requestAccess() async -> PhotoAccess {
    let access = await library.requestAccess()
    await refresh()
    return access
  }

  public func pickMore() async {
    await library.pickMore()
    await refresh()
  }

  public func albums(_ account: AccountKey?) -> AsyncThrowingStream<[DeviceAlbum], any Error> { store.albums(account) }

  public func choose(_ account: AccountKey, _ choices: [String: AlbumSelection]) async throws {
    let excluded = Set(choices.filter { $0.value == .excluded }.keys)
    if !excluded.isEmpty, try await store.kinds(excluded).values.contains(.library) { throw DeviceCatalogError.recentsCannotBeExcluded }
    try await store.choose(account, choices)
    work.update { $0.epoch += 1 }
  }

  public func refresh() async {
    if tasks.withLock({ $0.isEmpty }) {
      _ = await scan()
      return
    }
    await withCheckedContinuation { caller in
      let isOver = callers.withLock { callers in
        if !callers.isClosed { callers.waiting.append(caller) }
        return callers.isClosed
      }
      if isOver { caller.resume() } else { ask.yield() }
    }
  }

  public func retryFailed() async throws { try await store.retryFailed() }

  public func currentVersion(_ key: DeviceKey) async throws -> DeviceVersion? { try await library.photos([key]).first?.version }

  public func storeChecksum(_ key: DeviceKey, _ version: DeviceVersion, sha1: Data, paired: Data?) async throws -> Bool {
    try await store.storeChecksum(key, version, sha1: sha1, paired: paired)
  }

  public func rememberUploaded(_ key: DeviceKey, sha1: Data) async throws { try await store.rememberUploaded(key, sha1: sha1) }
}
