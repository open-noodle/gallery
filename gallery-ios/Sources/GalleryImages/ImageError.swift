import CoreModel
import Foundation
import Synchronization

/// Why there is no picture.
public enum ImageError: Error, Hashable, Sendable {
  /// It may be there later: the server did not answer, or the photo library did not.
  case unavailable
  /// Whoever it was for is gone: nothing else is shown instead.
  case over
  /// It is not there, and not worth asking again until the photo changes.
  case missing
  /// Its bytes are only in iCloud.
  case inCloud
  /// The bytes are there and this device cannot show them, or they are not worth the trouble.
  case undecodable

  init(_ error: any Error) {
    switch error {
    case let error as ImageError: self = error
    case let error as AppError:
      switch error {
      case .gone, .forbidden, .unsupported, .validation: self = .missing
      default: self = .unavailable
      }
    default: self = .unavailable
    }
  }

  /// What may yet work says more than what will not.
  func preferred(over other: ImageError?) -> ImageError {
    guard let other else { return self }
    return other == .unavailable || other == .over ? other : self
  }
}

/// When something that failed may be tried again. What is missing or cannot be decoded is not, as long as its key is the same; the
/// rest waits longer each time, until the server is back (`recovered`).
final class Retries<Key: Hashable & Sendable>: Sendable {
  private struct Failure {
    var attempts: Int
    /// Nil: never.
    var at: Double?
  }

  static var first: Double { 2 }
  static var longest: Double { 60 }

  private let now: @Sendable () -> Double
  private let limit: Int
  private let failed = Mutex<[Key: Failure]>([:])

  init(limit: Int = 8_192, now: @escaping @Sendable () -> Double) {
    self.limit = limit
    self.now = now
  }

  func mayTry(_ key: Key) -> Bool {
    let now = now()
    return failed.withLock { failed in failed[key].map { $0.at.map { $0 <= now } ?? false } ?? true }
  }

  /// How long until the next of them may be tried.
  var wait: Double? {
    let now = now()
    return failed.withLock { failed in failed.values.compactMap(\.at).filter { $0 > now }.min() }.map { $0 - now }
  }

  func failed(_ key: Key, _ error: ImageError) {
    let now = now()
    failed.withLock { failed in
      let attempts = (failed[key]?.attempts ?? 0) + 1
      let isOver = error == .missing || error == .undecodable
      let wait = min(Self.first * Double(1 << min(attempts - 1, 5)), Self.longest)
      if failed.count >= limit, failed[key] == nil { failed = [:] }
      failed[key] = Failure(attempts: attempts, at: isOver ? nil : now + wait)
    }
  }

  func succeeded(_ key: Key) { failed.withLock { _ = $0.removeValue(forKey: key) } }

  func recovered() { failed.withLock { failed in failed = failed.filter { $0.value.at == nil } } }

  func clear() { failed.withLock { $0 = [:] } }
}
