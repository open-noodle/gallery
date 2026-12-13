import Synchronization

/// One at a time, in the order they came. Who is cancelled while waiting leaves without a turn.
final class SyncLock: Sendable {
  private struct State {
    var isTaken = false
    var next = 0
    var waiting: [(id: Int, turn: CheckedContinuation<Void, any Error>)] = []
  }

  private let state = Mutex(State())

  func withLock<T: Sendable>(_ body: () async throws -> T) async throws -> T {
    try await take()
    defer { give() }
    return try await body()
  }

  private func take() async throws {
    let id = state.withLock { state in
      state.next += 1
      return state.next
    }
    try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { turn in
        let now = state.withLock { state -> Result<Void, any Error>? in
          if Task.isCancelled { return .failure(CancellationError()) }
          if state.isTaken {
            state.waiting.append((id, turn))
            return nil
          }
          state.isTaken = true
          return .success(())
        }
        if let now { turn.resume(with: now) }
      }
    } onCancel: {
      let turn = state.withLock { state in
        state.waiting.firstIndex { $0.id == id }.map { state.waiting.remove(at: $0).turn }
      }
      turn?.resume(throwing: CancellationError())
    }
  }

  private func give() {
    let next = state.withLock { state -> CheckedContinuation<Void, any Error>? in
      if state.waiting.isEmpty {
        state.isTaken = false
        return nil
      }
      return state.waiting.removeFirst().turn
    }
    next?.resume()
  }
}

extension Task where Failure == Never {
  /// Nil when the caller is cancelled; the task goes on.
  var valueUnlessCancelled: Success? {
    get async {
      let caller = Mutex<CheckedContinuation<Success?, Never>?>(nil)
      let finish: @Sendable (Success?) -> Void = { result in
        let waiting = caller.withLock { waiting in
          defer { waiting = nil }
          return waiting
        }
        waiting?.resume(returning: result)
      }
      return await withTaskCancellationHandler {
        await withCheckedContinuation { continuation in
          caller.withLock { $0 = continuation }
          Task<Void, Never> { finish(await value) }
          if Task<Never, Never>.isCancelled { finish(nil) }
        }
      } onCancel: {
        finish(nil)
      }
    }
  }
}

/// Collects until nothing has come for `quiet`, at most for `longest`, and hands over all of it, one batch after the other.
/// Beyond `most` nothing is kept.
final class Batcher<Item: Sendable>: Sendable {
  private struct State {
    var items: [Item] = []
    var first = ContinuousClock.now
    var last = ContinuousClock.now
    var task: Task<Void, Never>?
    var isStopped = false
  }

  private let quiet: Duration
  private let longest: Duration
  private let most: Int
  private let onDropped: @Sendable () -> Void
  private let handle: @Sendable ([Item]) async -> Void
  private let state = Mutex(State())

  init(
    quiet: Duration, longest: Duration, most: Int = 1_000, onDropped: @escaping @Sendable () -> Void = {},
    _ handle: @escaping @Sendable ([Item]) async -> Void
  ) {
    self.quiet = quiet
    self.longest = longest
    self.most = most
    self.onDropped = onDropped
    self.handle = handle
  }

  func add(_ item: Item) {
    let isDropped = state.withLock { state in
      guard !state.isStopped else { return false }
      state.last = .now
      if state.items.count >= most { return true }
      if state.items.isEmpty { state.first = state.last }
      state.items.append(item)
      if state.task == nil { state.task = Task { [self] in await run() } }
      return false
    }
    if isDropped { onDropped() }
  }

  /// What is still collected goes nowhere. Returns when the batch being handled is done.
  func stop() async {
    let task = state.withLock { state in
      state.isStopped = true
      state.items = []
      return state.task
    }
    task?.cancel()
    await task?.value
  }

  private func run() async {
    while true {
      let due = state.withLock { state -> ContinuousClock.Instant? in
        if state.items.isEmpty || state.isStopped {
          state.task = nil
          return nil
        }
        return min(state.last + quiet, state.first + longest)
      }
      guard let due else { return }
      if due > .now {
        try? await Task.sleep(until: due, clock: .continuous)
        continue
      }
      let batch = state.withLock { state in
        defer { state.items = [] }
        return state.items
      }
      if !batch.isEmpty { await handle(batch) }
    }
  }
}

/// Values for whoever listens now.
final class Broadcast<Value: Sendable>: Sendable {
  private let listeners = Mutex<(next: Int, streams: [Int: AsyncStream<Value>.Continuation])>((0, [:]))

  func send(_ value: Value) { listeners.withLock { Array($0.streams.values) }.forEach { $0.yield(value) } }

  func values() -> AsyncStream<Value> {
    AsyncStream(bufferingPolicy: .bufferingNewest(64)) { continuation in
      let id = listeners.withLock { listeners in
        listeners.next += 1
        listeners.streams[listeners.next] = continuation
        return listeners.next
      }
      continuation.onTermination = { [weak self] _ in _ = self?.listeners.withLock { $0.streams.removeValue(forKey: id) } }
    }
  }
}

/// A value that closures share.
final class Box<Value: Sendable>: Sendable {
  private let box: Mutex<Value>
  init(_ value: Value) { box = Mutex(value) }
  var value: Value {
    get { box.withLock { $0 } }
    set { box.withLock { $0 = newValue } }
  }
}
