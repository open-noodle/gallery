import Foundation
import Synchronization

/// A result that is waited for by callers who may stop waiting.
final class Promise<T: Sendable>: Sendable {
  private struct State {
    var result: Result<T, any Error>?
    var waiting: [Int: CheckedContinuation<T, any Error>] = [:]
    var next = 0
  }

  private let state = Mutex(State())

  func finish(_ result: Result<T, any Error>) {
    let waiting = state.withLock { state -> [CheckedContinuation<T, any Error>] in
      guard state.result == nil else { return [] }
      state.result = result
      defer { state.waiting = [:] }
      return Array(state.waiting.values)
    }
    waiting.forEach { $0.resume(with: result) }
  }

  func value() async throws -> T {
    let id = state.withLock { state in
      state.next += 1
      return state.next
    }
    return try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { waiter in
        let now = state.withLock { state -> Result<T, any Error>? in
          if let result = state.result { return result }
          // Asked once: a caller is either answered here or kept for `onCancel` and `finish`, never both.
          if Task.isCancelled { return .failure(CancellationError()) }
          state.waiting[id] = waiter
          return nil
        }
        if let now { waiter.resume(with: now) }
      }
    } onCancel: {
      state.withLock { $0.waiting.removeValue(forKey: id) }?.resume(throwing: CancellationError())
    }
  }
}

/// What a commit brought.
final class Box<T: Sendable>: Sendable {
  private let state: Mutex<T>
  init(_ value: T) { state = Mutex(value) }
  var value: T {
    get { state.withLock { $0 } }
    set { state.withLock { $0 = newValue } }
  }
}

/// One at a time, in the order they came.
final class AsyncLock: Sendable {
  private struct State {
    var isTaken = false
    var waiting: [CheckedContinuation<Void, Never>] = []
  }

  private let state = Mutex(State())

  func withLock<T: Sendable>(_ body: () async throws -> T) async rethrows -> T {
    await withCheckedContinuation { turn in
      let mine = state.withLock { state in
        if state.isTaken { state.waiting.append(turn) }
        defer { state.isTaken = true }
        return !state.isTaken
      }
      if mine { turn.resume() }
    }
    defer {
      let next = state.withLock { state -> CheckedContinuation<Void, Never>? in
        if state.waiting.isEmpty {
          state.isTaken = false
          return nil
        }
        return state.waiting.removeFirst()
      }
      next?.resume()
    }
    return try await body()
  }
}

/// On a thread that may wait, unlike those of tasks.
func onThread<T: Sendable>(_ body: @escaping @Sendable () throws -> T) async throws -> T {
  try await withCheckedThrowingContinuation { done in
    DispatchQueue.global(qos: .utility).async { done.resume(with: Result { try body() }) }
  }
}
