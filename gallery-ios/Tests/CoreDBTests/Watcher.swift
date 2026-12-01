import Foundation
import Synchronization
import Testing
@testable import CoreDB

/// Nobody answered in time.
struct Silence: Error {}

func within<T: Sendable>(_ time: Duration, _ body: @escaping @Sendable () async throws -> T) async throws -> T {
  try await withThrowingTaskGroup(of: T.self) { group in
    group.addTask { try await body() }
    group.addTask {
      try await Task.sleep(for: time)
      throw Silence()
    }
    defer { group.cancelAll() }
    guard let first = try await group.next() else { throw Silence() }
    return first
  }
}

/// A screen that collects the main timeline.
final class Watcher: Sendable {
  private struct Count {
    var heard = 0
    var taken = 0
  }

  private let world: World
  private let count = Mutex(Count())
  private let task = Mutex<Task<Void, any Error>?>(nil)

  init(_ world: World) {
    self.world = world
    let updates = world.db.observe(MainTimeline(account: world.session.account).statements) { _ in }
    task.withLock {
      $0 = Task { [weak self] in for try await _ in updates { self?.count.withLock { $0.heard += 1 } } }
    }
  }

  deinit { task.withLock { $0?.cancel() } }

  /// The timeline of the next emission. Fails when there is none.
  func next() async throws -> [String] {
    guard await hears(.seconds(5)) else { throw Silence() }
    return try await world.timeline()
  }

  func isQuiet() async -> Bool { await !hears(.milliseconds(200)) }

  private func hears(_ time: Duration) async -> Bool {
    let end = ContinuousClock.now + time
    repeat {
      let heard = count.withLock { count in
        if count.taken == count.heard { return false }
        count.taken += 1
        return true
      }
      if heard { return true }
      try? await Task.sleep(for: .milliseconds(1))
    } while ContinuousClock.now < end
    return false
  }
}
