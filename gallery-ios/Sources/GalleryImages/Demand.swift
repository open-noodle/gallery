import CoreAPI
import Synchronization

/// Whether somebody waits for a picture. What nobody asked for stands back meanwhile.
public final class Demand: Sendable {
  public let isUp = LiveValue(false)
  private let waiting = Mutex<(asked: Int, loading: Int)>((0, 0))
  private let telling = Mutex(())

  /// How many the grid waits for, asked in here so that the last who tells says what is true.
  func grid(_ count: () -> Int) {
    telling.withLock { _ in
      let count = count()
      waiting.withLock { $0.asked = count }
      tell()
    }
  }

  func whileLoading<T: Sendable>(_ body: () async throws -> T) async rethrows -> T {
    loading(1)
    defer { loading(-1) }
    return try await body()
  }

  private func loading(_ by: Int) {
    telling.withLock { _ in
      waiting.withLock { $0.loading += by }
      tell()
    }
  }

  private func tell() { isUp.set(waiting.withLock { $0.asked + $0.loading > 0 }) }
}
