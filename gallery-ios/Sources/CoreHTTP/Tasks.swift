import Foundation
import Synchronization

/// One at a time, in the order they came.
final class AsyncMutex: Sendable {
  private struct State {
    var taken = false
    var waiting: [CheckedContinuation<Void, Never>] = []
  }

  private let state = Mutex(State())

  func withLock<T: Sendable>(_ body: () async throws -> T) async rethrows -> T {
    await withCheckedContinuation { turn in
      let mine = state.withLock { state in
        if state.taken { state.waiting.append(turn) }
        defer { state.taken = true }
        return !state.taken
      }
      if mine { turn.resume() }
    }
    defer {
      let next = state.withLock { state -> CheckedContinuation<Void, Never>? in
        if state.waiting.isEmpty {
          state.taken = false
          return nil
        }
        return state.waiting.removeFirst()
      }
      next?.resume()
    }
    return try await body()
  }
}

/// What `body` gives within `atMost`, nil after. `body` is not waited for, as a task group would: what it gives later is dropped.
func within<T: Sendable>(_ atMost: Duration, _ body: @escaping @Sendable () async -> T?) async -> T? {
  let answer = Later<T?>()
  Task { answer.finish(.success(await body())) }
  let clock = Task {
    try? await Task.sleep(for: atMost)
    answer.finish(.success(nil))
  }
  defer { clock.cancel() }
  return (try? await answer.value()) ?? nil
}

/// A result that is waited for by callers who may stop waiting.
final class Later<T: Sendable>: Sendable {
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

  var isFinished: Bool { state.withLock { $0.result != nil } }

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

/// Runs to its end whoever asked; a caller that is cancelled stops waiting and the work goes on.
func handOff<T: Sendable>(_ work: @escaping @Sendable () async throws -> T) async throws -> T {
  let later = Later<T>()
  Task.detached {
    do { later.finish(.success(try await work())) } catch { later.finish(.failure(error)) }
  }
  return try await later.value()
}
