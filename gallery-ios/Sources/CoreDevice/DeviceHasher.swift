import CoreAPI
import CoreModel
import Foundation

/// What the hasher is at. `fetching` is the photo that comes from iCloud now, `cloudWait` why others there wait.
public struct HashProgress: Hashable, Sendable {
  public var isRunning = false
  public var fetching: CloudFetch?
  public var cloudWait: CloudWait?
  public init() {}
}

/// Hashes the photos of the library (`HashCounts` says which), those selected for backup first and then the newest, until it is cancelled. Works without a
/// server and with backup off.
///
/// A result is stored only for the version that was asked for, and only when the photo was the same before the first byte and
/// after the last. A photo that fails waits longer each time and is never in the way of others. What is only in iCloud is
/// fetched one at a time, and only when `HashConditions` allow it and space stays free.
public final class DeviceHasher: Sendable {
  public struct Timing: Sendable {
    /// Without a byte for so long a photo is left behind.
    public var stall: Duration = .seconds(30)
    public var flush: Duration = .milliseconds(500)
    /// Before iCloud is tried again after the network or the space was missing.
    public var pause: Duration = .seconds(60)
    public init() {}
  }

  /// Kept free while photos are fetched.
  public static let reserve: Int64 = 2 << 30

  let store: any DeviceIndexStore
  let files: PhotoFiles
  let conditions: LiveValue<HashConditions>
  let freeSpace: FreeSpace
  let clock: any Clock<Duration>
  let timing: Timing
  let now: @Sendable () -> Int64
  let onOutdated: @Sendable (DeviceKey) -> Void
  public let progress = LiveValue(HashProgress())

  /// `now` is the time in epoch milliseconds. `onOutdated` is told of photos that are not what the index says they are.
  public init(
    _ store: any DeviceIndexStore, _ library: any PhotoLibrary, _ reader: any PhotoReader, conditions: LiveValue<HashConditions>,
    freeSpace: @escaping FreeSpace, clock: any Clock<Duration> = ContinuousClock(), timing: Timing = Timing(),
    now: @escaping @Sendable () -> Int64 = { milliseconds(Date()) }, onOutdated: @escaping @Sendable (DeviceKey) -> Void = { _ in }
  ) {
    self.store = store
    files = PhotoFiles(library, reader, clock, stall: timing.stall)
    self.conditions = conditions
    self.freeSpace = freeSpace
    self.clock = clock
    self.timing = timing
    self.now = now
    self.onOutdated = onOutdated
  }

  /// Returns when the library may not be read; no photo is blamed for it. What was hashed is stored, whatever ends it.
  public func run(_ account: AccountKey) async throws {
    let run = HashRun(self, account)
    do {
      try await run.loop()
      await run.end()
    } catch {
      await run.end()
      throw error
    }
  }
}

/// One run: what is being read, what waits here and what is not stored yet.
private actor HashRun {
  private enum Event: Sendable {
    /// There may be something else to hash, or other conditions.
    case wake
    case flush
    /// iCloud may be tried again.
    case resume
    case read(HashJob, Reading)
    case fetched(HashJob, Reading)
    case progress(HashJob, Double)
    case broken(any Error)
  }

  private let owner: DeviceHasher
  private let account: AccountKey
  private let events: AsyncStream<Event>
  private let post: AsyncStream<Event>.Continuation

  private var queue: [HashJob] = []
  private var isExhausted = false
  /// Being read or not stored yet.
  private var taken = Set<Int64>()
  private var reading: [Int64: Task<Void, Never>] = [:]
  private var fetching: (job: HashJob, task: Task<Void, Never>)?
  private var isCloudExhausted = false
  private var cloudPause: CloudWait?
  private var results: [(HashJob, HashResult)] = []
  private var timers: [String: Task<Void, Never>] = [:]
  private var watching: [Task<Void, Never>] = []

  private static let page = 64
  private static let batch = 32
  private static let day: Int64 = 86_400_000
  private static let firstWait: Int64 = 5_000
  private static let tries = 5
  /// Reads that were left behind and have not ended. Whatever keeps that many is not one photo's fault.
  private static let mostStuck = 8

  init(_ owner: DeviceHasher, _ account: AccountKey) {
    self.owner = owner
    self.account = account
    (events, post) = AsyncStream<Event>.makeStream()
  }

  func loop() async throws {
    watch()
    try await fill()
    for await event in events {
      switch event {
      case .wake:
        // Something may be newer than what waits here.
        queue = []
        isExhausted = false
        isCloudExhausted = false
        if let fetching, !mayFetch(fetching.job) { fetching.task.cancel() }
      case .flush: try await flush()
      case .resume:
        cloudPause = nil
        isCloudExhausted = false
      case let .progress(job, fraction):
        guard fetching?.job.row == job.row else { break }
        owner.progress.update { $0.fetching = CloudFetch(key: job.key, name: job.name, fraction: fraction) }
        if !hasSpace {
          fetching?.task.cancel()
          pauseCloud(.noSpace)
        }
      case let .read(job, result):
        reading[job.row] = nil
        if try await !take(job, result, network: false) { return }
      case let .fetched(job, result):
        fetching = nil
        owner.progress.update { $0.fetching = nil }
        if try await !take(job, result, network: true) { return }
      case let .broken(error): throw error
      }
      try await fill()
    }
    try Task.checkCancellation()
  }

  func end() async {
    for task in watching + timers.values + reading.values { task.cancel() }
    fetching?.task.cancel()
    post.finish()
    // Also when cancelled: the bytes were read.
    let results = results, store = owner.store
    self.results = []
    if !results.isEmpty { _ = await Task.detached { try await store.storeHashes(results) }.result }
    owner.progress.set(HashProgress())
  }

  private func watch() {
    let post = post, store = owner.store, conditions = owner.conditions, files = owner.files
    watching = [
      Task {
        do {
          for try await _ in store.hashChanges() { post.yield(.wake) }
        } catch {
          if !Task.isCancelled { post.yield(.broken(error)) }
        }
      },
      Task { for await _ in conditions.values() { post.yield(.wake) } },
      Task { for await _ in files.stuck.values() { post.yield(.wake) } },
    ]
  }

  // Starting

  private func fill() async throws {
    let conditions = owner.conditions.value
    while reading.count < conditions.parallel, owner.files.stuck.value < Self.mostStuck {
      if queue.isEmpty, !isExhausted {
        queue = try await ask(.local)
        if queue.isEmpty, conditions.isCharging { queue = try await ask(.inherited) }
        isExhausted = queue.isEmpty
      }
      if queue.isEmpty { break }
      let job = queue.removeFirst()
      if !taken.insert(job.row).inserted { continue }
      let post = post, files = owner.files
      reading[job.row] = Task {
        let result = await files.read(job, network: false) { _ in }
        post.yield(.read(job, result))
      }
    }
    try await fetch(conditions)
    let isIdle = reading.isEmpty && fetching == nil
    if isIdle, !results.isEmpty { try await flush() }
    owner.progress.update { $0.isRunning = !isIdle }
    if !results.isEmpty { timer("flush", owner.timing.flush, .flush) }
    if isIdle { try await waitForRetry() }
  }

  private func fetch(_ conditions: HashConditions) async throws {
    var wait: CloudWait?
    if conditions.downloads.isEmpty {
      wait = .notAllowed
    } else if let cloudPause {
      wait = cloudPause
    } else if fetching == nil, !isCloudExhausted, !hasSpace {
      wait = .noSpace
      pauseCloud(.noSpace)
    } else if fetching == nil, !isCloudExhausted {
      let job = try await ask(.cloud(conditions.downloads)).first
      isCloudExhausted = job == nil
      if let job {
        taken.insert(job.row)
        let post = post, files = owner.files
        let task = Task {
          let result = await files.read(job, network: true) { fraction in _ = post.yield(.progress(job, fraction)) }
          post.yield(.fetched(job, result))
        }
        fetching = (job, task)
        owner.progress.update { $0.fetching = CloudFetch(key: job.key, name: job.name, fraction: 0) }
      }
    }
    owner.progress.update { $0.cloudWait = wait }
  }

  private func ask(_ queue: HashQueue) async throws -> [HashJob] {
    try await owner.store.hashQueue(account, queue, now: owner.now(), limit: Self.page, except: taken)
  }

  private func mayFetch(_ job: HashJob) -> Bool { owner.conditions.value.downloads.contains(job.type) }

  private var hasSpace: Bool { owner.freeSpace() >= DeviceHasher.reserve }

  private func waitForRetry() async throws {
    guard let at = try await owner.store.nextRetry(account, after: owner.now()) else { return }
    timer("retry", .milliseconds(min(max(at - owner.now(), 1_000), Self.day)), .wake, again: true)
  }

  private func timer(_ name: String, _ time: Duration, _ event: Event, again: Bool = false) {
    if timers[name] != nil, !again { return }
    timers[name]?.cancel()
    let clock = owner.clock, post = post
    timers[name] = Task { if (try? await clock.sleep(for: time)) != nil { post.yield(event) } }
  }

  // Ending

  /// False when nothing can be read.
  private func take(_ job: HashJob, _ result: Reading, network: Bool) async throws -> Bool {
    switch result {
    case let .bytes(sha1, paired): add(job, .hashed(sha1: sha1, paired: paired, isLocal: !network))
    case .stopped: taken.remove(job.row)
    case .noAccess: return false
    case .inCloud where !network: add(job, .inCloud(retryAt: owner.now() + Self.day))
    case .noNetwork where network: pause(job, .noNetwork)
    case .noSpace where network: pause(job, .noSpace)
    case .inCloud, .noNetwork, .noSpace: add(job, failed(job, .unreadable))
    case let .failed(reason):
      add(job, failed(job, reason))
      if reason == .changing || reason == .gone { owner.onOutdated(job.key) }
    }
    if results.count >= Self.batch { try await flush() }
    return true
  }

  private func add(_ job: HashJob, _ result: HashResult) { results.append((job, result)) }

  private func pause(_ job: HashJob, _ why: CloudWait) {
    taken.remove(job.row)
    pauseCloud(why)
  }

  private func pauseCloud(_ why: CloudWait) {
    cloudPause = why
    timer("pause", owner.timing.pause, .resume, again: true)
  }

  private func failed(_ job: HashJob, _ reason: HashFailure) -> HashResult {
    // 5 s, 20 s, 80 s and so on, up to a day.
    let wait = min(Self.firstWait << min(job.attempts * 2, 20), Self.day)
    return .failed(reason, retryAt: owner.now() + wait, giveUp: job.attempts + 1 >= Self.tries)
  }

  private func flush() async throws {
    timers.removeValue(forKey: "flush")?.cancel()
    if results.isEmpty { return }
    try await owner.store.storeHashes(results)
    for (job, _) in results { taken.remove(job.row) }
    results = []
  }
}
