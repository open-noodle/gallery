import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// What of the library's thumbnails is on this device, and how the rest is coming.
public struct LibraryLoading: Hashable, Sendable {
  /// Why nothing is loaded just now.
  public enum Rest: Hashable, Sendable, CaseIterable {
    /// The app is not in front.
    case away
    /// The network is paid for, or is to be spared.
    case network
    case lowPower
    case server
    /// The limit of the cache is reached: the oldest photos are not kept.
    case full
  }

  public enum State: Hashable, Sendable {
    case counting, loading, done
    case resting(Rest)
    /// Some could not be had, and are tried again.
    case incomplete
  }

  /// On the disk now.
  public var here: Int
  /// Photos of the timeline whose picture is the server's. Those of this device's own library need none.
  public var total: Int
  /// Those of them the server says it has no thumbnail of.
  public var none: Int
  public var state: State

  public init(here: Int, total: Int, none: Int = 0, state: State) {
    self.here = here
    self.total = total
    self.none = none
    self.state = state
  }
}

/// Puts the thumbnails of the whole library on the disk, newest first and a few at a time, whenever nobody waits for a picture and
/// it costs nothing. Nothing is decoded, and nothing goes for its sake: it ends where the cache is full.
public final class LibraryKeeper: Sendable {
  struct Timings: Sendable {
    /// Nobody has waited for a picture for so long.
    var quiet = Duration.milliseconds(300)
    /// At least between two readings of the whole library.
    var recount = Duration.seconds(10)
    /// When whatever it rests for is looked at again.
    var rest = Duration.seconds(3)
    /// When what could not be had is tried again.
    var retry = Duration.seconds(60)
    /// When what is said to be on the disk is compared with it.
    var check = Duration.seconds(1_800)
    /// At least between two words of how it goes.
    var tell = Duration.seconds(1)
  }

  /// How many are fetched at a time.
  public static let width = 4
  /// The size a screen of the usual density asks for.
  static let side = 320
  static let batch = 400

  private struct Work: Sendable {
    /// Grows with everything that makes the last count out of date.
    var turn = 0
    var state = LibraryLoading.State.counting
    var total = 0
    var absent = Set<DiskCache.Name>()
    /// Of those that are counted.
    var none = 0
    /// Nil before the first count, and after the account's pictures went.
    var wanted: Set<DiskCache.Name>?
    /// At which limit it was full.
    var fullAt: Int?
  }

  private enum End { case done, incomplete, stale, resting(LibraryLoading.Rest) }

  /// Nil: there is nothing to say.
  public let status = LiveValue<LibraryLoading?>(nil)
  private let loader: ImageLoader
  private let facts: @Sendable ([RowKey]) async throws -> [RowKey: PhotoFacts]
  private let snapshot: @Sendable () async -> IndexSnapshot?
  private let rest: @Sendable () -> LibraryLoading.Rest?
  private let width: Int
  private let timings: Timings
  private let work = Mutex(Work())
  private let turns = LiveValue(0)
  private let news = LiveValue(0)

  /// `snapshot` reads the timeline, newest first. `rest` says why nothing may be loaded just now.
  public convenience init(
    _ loader: ImageLoader, snapshot: @escaping @Sendable () async -> IndexSnapshot?,
    facts: @escaping @Sendable ([RowKey]) async throws -> [RowKey: PhotoFacts], rest: @escaping @Sendable () -> LibraryLoading.Rest?
  ) { self.init(loader, snapshot: snapshot, facts: facts, rest: rest, width: Self.width, timings: Timings()) }

  init(
    _ loader: ImageLoader, snapshot: @escaping @Sendable () async -> IndexSnapshot?,
    facts: @escaping @Sendable ([RowKey]) async throws -> [RowKey: PhotoFacts], rest: @escaping @Sendable () -> LibraryLoading.Rest?,
    width: Int, timings: Timings
  ) {
    self.loader = loader
    self.snapshot = snapshot
    self.facts = facts
    self.rest = rest
    self.width = width
    self.timings = timings
  }

  /// Something about the timeline, or about where pictures come from, may be another.
  public func changed() { turns.set(work.withLock { $0.turn += 1; return $0.turn }) }

  /// Until it is cancelled.
  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask(priority: .utility) { await self.load() }
      group.addTask(priority: .utility) {
        for await _ in self.news.values() {
          self.tell()
          try? await Task.sleep(for: self.timings.tell)
        }
      }
      group.addTask {
        var seen: Int?
        for await now in self.loader.cleared.values() {
          if let seen, seen != now { self.forget() }
          seen = now
        }
      }
    }
  }

  // MARK: What is said

  /// The account's pictures went: nothing that is known of them is true any more.
  private func forget() {
    work.withLock { work in
      work.absent = []
      work.wanted = nil
      work.fullAt = nil
    }
    loader.follow([]) {}
    status.set(nil)
    changed()
  }

  private func say(_ state: LibraryLoading.State) {
    work.withLock { $0.state = state }
    noted()
  }

  private func noted() { news.update { $0 += 1 } }

  private func tell() {
    let here = loader.kept
    let now = work.withLock { work -> LibraryLoading? in
      guard work.wanted != nil, work.total > 0 else { return nil }
      var state = work.state
      // Said by what is there, whoever brought it.
      if here + work.none >= work.total { state = .done } else if state == .done { state = .incomplete }
      return LibraryLoading(here: here, total: work.total, none: work.none, state: state)
    }
    status.set(now)
  }

  // MARK: Loading

  private func load() async {
    var missing: [RowKey] = []
    var counted: (turn: Int, at: ContinuousClock.Instant)?
    var checked = ContinuousClock.now
    await onDisk { $0.prepare() }
    while !Task.isCancelled {
      let turn = work.withLock { $0.turn }
      if ContinuousClock.now - checked > timings.check {
        checked = .now
        await onDisk { $0.check() }
        counted = nil
      }
      if counted?.turn != turn {
        if let before = counted { try? await Task.sleep(for: timings.recount - (ContinuousClock.now - before.at)) }
        guard let found = await count() else {
          // Nothing is there to be read, or it cannot be.
          await wait(timings.rest, orAfter: turn)
          continue
        }
        missing = found
        counted = (turn, .now)
      }
      let end = await fill(&missing, counted)
      switch end {
      case .stale: continue
      case .done:
        say(.done)
        await wait(timings.check, orAfter: turn)
      case .incomplete:
        say(.incomplete)
        counted = nil
        await wait(timings.retry, orAfter: turn)
      case let .resting(why):
        say(.resting(why))
        await wait(timings.rest, orAfter: -1)
      }
    }
  }

  /// `turn` -1: for as long as it takes.
  private func wait(_ time: Duration, orAfter turn: Int) async {
    if turn < 0 { return (try? await Task.sleep(for: time)) ?? () }
    await withTaskGroup(of: Void.self) { group in
      group.addTask { try? await Task.sleep(for: time) }
      group.addTask { _ = await self.turns.first { $0 > turn } }
      await group.next()
      group.cancelAll()
    }
  }

  private func onDisk(_ body: @escaping @Sendable (ImageLoader) -> Void) async {
    let loader = loader
    await withCheckedContinuation { done in
      DispatchQueue.global(qos: .utility).async {
        body(loader)
        done.resume()
      }
    }
  }

  /// Everything that is to be there, from the timeline, and of it what is not. Nil when it cannot be read.
  private func count() async -> [RowKey]? {
    let cleared = loader.cleared.value
    guard let snapshot = await snapshot() else { return nil }
    var wanted = Set<DiskCache.Name>(), missing: [RowKey] = []
    for start in stride(from: 0, to: snapshot.count, by: Self.batch) {
      let keys = (start..<min(start + Self.batch, snapshot.count)).filter { snapshot.tile($0).contains(.onServer) }.map { snapshot.key($0) }
      guard !Task.isCancelled, let found = try? await facts(keys) else { return nil }
      for key in keys {
        guard let picture = found[key].flatMap(picture), let name = picture.cacheKey.map({ DiskCache.Name($0) }) else { continue }
        wanted.insert(name)
        if !loader.has(name) { missing.append(key) }
      }
    }
    let isSame = work.withLock { work in
      guard loader.cleared.value == cleared else { return false }
      work.wanted = wanted
      work.total = wanted.count
      work.none = work.absent.count { wanted.contains($0) }
      return true
    }
    guard isSame else { return nil }
    loader.follow(wanted) { [weak self] in self?.noted() }
    say(.loading)
    return missing
  }

  /// What the device has is there without a server anyway.
  private func picture(_ facts: PhotoFacts) -> ServerPicture? {
    if case let .server(picture)? = loader.first(ImageRequest(facts, .cell, side: Self.side)) { picture } else { nil }
  }

  private func fill(_ missing: inout [RowKey], _ counted: (turn: Int, at: ContinuousClock.Instant)?) async -> End {
    var failed: [RowKey] = []
    defer { missing = failed + missing }
    while !missing.isEmpty {
      if Task.isCancelled { return .stale }
      if let counted, work.withLock({ $0.turn }) != counted.turn, ContinuousClock.now - counted.at > timings.recount { return .stale }
      if let why = whyNot() { return .resting(why) }
      await quiet()
      say(.loading)
      let batch = Array(missing.prefix(Self.batch / 4))
      guard let found = try? await facts(batch) else { return .incomplete }
      let result = await bring(batch.compactMap { key in found[key].map { (key, $0) } })
      if result.isFull { work.withLock { $0.fullAt = loader.thumbnailLimit } }
      if result.failed.count > 2, result.came == 0 { return .resting(.server) }
      // What was not got to is got to next time; what is there by now costs nothing.
      if result.isOver {
        missing.removeFirst(batch.count)
        failed += result.failed
      }
    }
    return failed.isEmpty ? .done : .incomplete
  }

  private func whyNot() -> LibraryLoading.Rest? {
    if let why = rest() { return why }
    guard let limit = work.withLock({ $0.fullAt }) else { return nil }
    // Once full it stays so: what little room there is now is what made room for something that was looked at.
    if loader.thumbnailLimit == limit, loader.sizes.thumbnails > DiskCache.fill(limit) - limit / 20 { return .full }
    work.withLock { $0.fullAt = nil }
    return nil
  }

  /// Returns when nobody has waited for a picture for a moment.
  private func quiet() async {
    while !Task.isCancelled {
      _ = await loader.demand.isUp.first { !$0 }
      try? await Task.sleep(for: timings.quiet)
      if !loader.demand.isUp.value { return }
    }
  }

  private struct Brought: Sendable {
    var came = 0
    var failed: [RowKey] = []
    var isFull = false
    /// Everything was got to.
    var isOver = true
  }

  private enum One { case came, failed(RowKey), full, interrupted }

  /// Ends at once when somebody waits for a picture, or the account's are no longer wanted.
  private func bring(_ photos: [(RowKey, PhotoFacts)]) async -> Brought {
    let task = Task(priority: .utility) { await fetch(photos) }
    let seen = loader.cleared.value
    let watches = [
      Task { if await self.loader.demand.isUp.first(where: { $0 }) != nil { task.cancel() } },
      Task { if await self.loader.cleared.first(where: { $0 != seen }) != nil { task.cancel() } },
    ]
    defer { watches.forEach { $0.cancel() } }
    return await withTaskCancellationHandler { await task.value } onCancel: { task.cancel() }
  }

  private func fetch(_ photos: [(RowKey, PhotoFacts)]) async -> Brought {
    var result = Brought()
    await withTaskGroup(of: One.self) { group in
      var left = photos[...]
      func next() {
        guard let (key, facts) = left.first else { return }
        left = left.dropFirst()
        group.addTask { await self.one(key, facts) }
      }
      for _ in 0..<width { next() }
      while let one = await group.next() {
        switch one {
        case .came: result.came += 1
        case let .failed(key): result.failed.append(key)
        case .full: (result.isFull, result.isOver) = (true, false)
        case .interrupted: result.isOver = false
        }
        // A server that does not answer is not asked for all of them.
        if result.isFull || Task.isCancelled || rest() != nil || (result.failed.count > 2 && result.came == 0) {
          if !left.isEmpty { result.isOver = false }
          continue
        }
        next()
      }
    }
    return result
  }

  private func one(_ key: RowKey, _ facts: PhotoFacts) async -> One {
    guard let picture = picture(facts) else { return .came }
    do {
      // As if it had been used when it was taken, so that the oldest photos go first.
      return try await loader.keep(picture, used: Double(facts.createdAt) / 1_000) == .full ? .full : .came
    } catch is CancellationError {
      return .interrupted
    } catch {
      switch ImageError(error) {
      case .over: return .interrupted
      case .missing:
        if let name = picture.cacheKey.map({ DiskCache.Name($0) }) {
          work.withLock { work in
            if work.absent.insert(name).inserted, work.wanted?.contains(name) == true { work.none += 1 }
          }
          noted()
        }
        return .came
      default: return .failed(key)
      }
    }
  }
}
