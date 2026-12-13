import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// What is known of photos that are, or were just, on screen. Asking never waits: what is not known yet is fetched in batches, and
/// whoever asked is told. Any thread.
public final class PhotoCatalog: Sendable {
  public enum Known: Sendable {
    case facts(PhotoFacts)
    /// Not here, or not to be shown.
    case missing
  }

  /// Keys that can be asked for again, and of those the ones whose picture is another one now.
  public struct News: Sendable {
    public let keys: Set<RowKey>
    public let changed: Set<RowKey>
  }

  private struct State {
    var known: [RowKey: Known] = [:]
    /// Oldest first, with those that were dropped.
    var order: [RowKey] = []
    /// Newest last.
    var wanted: [RowKey] = []
    var isWanted = Set<RowKey>()
    /// Being read.
    var inFlight = Set<RowKey>()
    var running = false
    var epoch = 0
    var listeners: [Listener] = []
  }

  private struct Listener: @unchecked Sendable {  // Only asked whether it is still there, and whether it is the same.
    weak var owner: AnyObject?
    let tell: @Sendable (News) -> Void
  }

  static let batch = 400
  static let most = 20_000
  /// More than some screens of the densest level are not read again when something changes: they are forgotten.
  static let again = 2_000

  private let fetch: @Sendable ([RowKey]) async throws -> [RowKey: PhotoFacts]
  private let state = Mutex(State())

  public init(_ fetch: @escaping @Sendable ([RowKey]) async throws -> [RowKey: PhotoFacts]) { self.fetch = fetch }

  /// On whatever thread has the news, for as long as `owner` is there. One per owner.
  public func listen(_ owner: some AnyObject & Sendable, _ tell: @escaping @Sendable (News) -> Void) {
    state.withLock { state in
      state.listeners.removeAll { $0.owner == nil || $0.owner === owner }
      state.listeners.append(Listener(owner: owner, tell: tell))
    }
  }

  /// Nil when it is not known yet; then it is being fetched.
  public func facts(_ key: RowKey) -> Known? {
    let (known, start) = state.withLock { state -> (Known?, Bool) in
      if let known = state.known[key] { return (known, false) }
      guard !state.inFlight.contains(key), state.isWanted.insert(key).inserted else { return (nil, false) }
      state.wanted.append(key)
      defer { state.running = true }
      return (nil, !state.running)
    }
    if start { run() }
    return known
  }

  /// Something may have changed. What was known lately is read again and stays meanwhile.
  public func refresh() {
    let start = state.withLock { state -> Bool in
      let recent = state.order.suffix(Self.again)
      for key in state.order.dropLast(Self.again) { state.known[key] = nil }
      if state.order.isEmpty { return false }
      state.order = Array(recent)
      // Also what is being read: that may have begun before it changed.
      let more = recent.filter { state.isWanted.insert($0).inserted }
      state.wanted = more + state.wanted
      if state.wanted.isEmpty || state.running { return false }
      state.running = true
      return true
    }
    if start { run() }
  }

  /// Another account: nothing is known.
  public func clear() {
    state.withLock { state in
      state.known = [:]
      state.order = []
      state.wanted = []
      state.isWanted = []
      state.inFlight = []
      state.epoch += 1
    }
  }

  private func run() {
    Task(priority: .userInitiated) { [self] in
      while let (keys, epoch) = take() {
        let found: [RowKey: PhotoFacts]?
        do {
          found = try await fetch(keys)
        } catch {
          found = nil
        }
        let (news, listeners) = put(keys, found, epoch)
        if let news { listeners.forEach { $0(news) } }
      }
    }
  }

  private func take() -> ([RowKey], Int)? {
    state.withLock { state in
      guard !state.wanted.isEmpty else {
        state.running = false
        return nil
      }
      let keys = Array(state.wanted.suffix(Self.batch))
      state.wanted.removeLast(keys.count)
      state.isWanted.subtract(keys)
      state.inFlight.formUnion(keys)
      return (keys, state.epoch)
    }
  }

  /// A read that failed leaves what was known, and what was not is asked for again by whoever still needs it.
  private func put(_ keys: [RowKey], _ found: [RowKey: PhotoFacts]?, _ epoch: Int) -> (News?, [@Sendable (News) -> Void]) {
    state.withLock { state in
      guard epoch == state.epoch else { return (nil, []) }
      var changed = Set<RowKey>()
      for key in keys {
        state.inFlight.remove(key)
        guard let found else { continue }
        let before = state.known[key]
        if before == nil { state.order.append(key) }
        guard let facts = found[key] else {
          state.known[key] = .missing
          if case .facts = before { changed.insert(key) }
          continue
        }
        if case let .facts(old) = before, old.contentVersion != facts.contentVersion || old.isEdited != facts.isEdited {
          changed.insert(key)
        }
        state.known[key] = .facts(facts)
      }
      if state.order.count > Self.most {
        for key in state.order.prefix(state.order.count - Self.most) { state.known[key] = nil }
        state.order.removeFirst(state.order.count - Self.most)
      }
      return (found == nil ? nil : News(keys: Set(keys), changed: changed), state.listeners.filter { $0.owner != nil }.map(\.tell))
    }
  }
}
