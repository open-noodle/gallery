import Synchronization

/// A value that changes and can be watched. Only the owner, inside the package, changes it.
public final class LiveValue<Value: Sendable & Equatable>: Sendable {
  private struct State {
    var value: Value
    var next = 0
    var streams: [Int: AsyncStream<Value>.Continuation] = [:]
    var observers: [@Sendable () -> Void] = []
  }

  private let state: Mutex<State>

  package init(_ value: Value) { state = Mutex(State(value: value)) }

  /// One that never changes.
  public static func fixed(_ value: Value) -> LiveValue { LiveValue(value) }

  public var value: Value { state.withLock { $0.value } }
  var readers: Int { state.withLock { $0.streams.count } }

  /// The value now and each one after it; one that was replaced before it was read is left out.
  public func values() -> AsyncStream<Value> {
    AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
      let id = state.withLock { state in
        state.next += 1
        state.streams[state.next] = continuation
        // In the lock, or a change that comes now could be overtaken by what it replaced.
        continuation.yield(state.value)
        return state.next
      }
      // Later and elsewhere: whoever cancels a task holds a lock of it while this runs, and the same lock is needed to wake the
      // task, which happens in ours. Taking ours here could wait for ever.
      continuation.onTermination = { [weak self] _ in
        Task.detached { _ = self?.state.withLock { $0.streams.removeValue(forKey: id) } }
      }
    }
  }

  /// Waits for the first that fits. Nil when the caller is cancelled.
  public func first(where fits: @Sendable (Value) -> Bool) async -> Value? {
    for await value in values() where fits(value) { return value }
    return nil
  }

  /// Runs on whoever changes the value, before the change returns. For what must not be late.
  package func observe(_ observer: @escaping @Sendable () -> Void) { state.withLock { $0.observers.append(observer) } }

  package func set(_ value: Value) { update { $0 = value } }

  package func update(_ change: (inout Value) -> Void) {
    let told = state.withLock { state -> [@Sendable () -> Void] in
      let before = state.value
      change(&state.value)
      guard state.value != before else { return [] }
      for stream in state.streams.values { stream.yield(state.value) }
      return state.observers
    }
    told.forEach { $0() }
  }
}
