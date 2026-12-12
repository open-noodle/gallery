import Foundation
import Synchronization

/// `tables` that changed; nil when too much has for it to be known. `retiled` are row keys, when all that changed in the asset
/// tables is the flags or color of those few: a timeline then patches itself. Nil means "read again".
public struct Changes: Sendable {
  public let tables: Set<String>?
  public let retiled: Set<Int64>?

  public func touch(_ others: Set<String>) -> Bool { tables.map { !$0.isDisjoint(with: others) } ?? true }
}

/// The last commits, so that a collector which missed some still learns what they changed.
final class CommitLog: Sendable {
  private struct State {
    var recent: [Changes] = []
    var number: Int64 = 0
    var nextWaiter = 0
    var waiting: [Int: CheckedContinuation<Void, Never>] = [:]
  }

  private let limit: Int
  private let state = Mutex(State())

  init(limit: Int = 64) { self.limit = limit }

  var version: Int64 { state.withLock { $0.number } }

  func add(_ changes: Changes) {
    if changes.tables?.isEmpty == true { return }
    let waiting = state.withLock { state in
      state.recent.append(changes)
      if state.recent.count > limit { state.recent.removeFirst() }
      state.number += 1
      defer { state.waiting = [:] }
      return state.waiting.values
    }
    for one in waiting { one.resume() }
  }

  func since(_ version: Int64) -> Changes {
    state.withLock { state in
      let count = Int(state.number - version)
      guard count <= state.recent.count else { return Changes(tables: nil, retiled: nil) }
      let missed = state.recent.suffix(count)
      var rows: Set<Int64>? = []
      for change in missed where change.touch(assetTables) {
        if let more = change.retiled { rows?.formUnion(more) } else { rows = nil }
      }
      return Changes(tables: missed.reduce(into: []) { $0.formUnion($1.tables ?? []) }, retiled: rows)
    }
  }

  /// The number of the last commit, once there is one after `version`. Returns at once when the task is cancelled.
  func next(after version: Int64) async -> Int64 {
    let id = state.withLock { state in
      state.nextWaiter += 1
      return state.nextWaiter
    }
    await withTaskCancellationHandler {
      await withCheckedContinuation { continuation in
        let now = state.withLock { state in
          if state.number > version || Task.isCancelled { return true }
          state.waiting[id] = continuation
          return false
        }
        if now { continuation.resume() }
      }
    } onCancel: {
      state.withLock { $0.waiting.removeValue(forKey: id) }?.resume()
    }
    return self.version
  }
}
