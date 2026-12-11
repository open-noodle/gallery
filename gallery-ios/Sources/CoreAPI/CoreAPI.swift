import Foundation

// The six ports and their value types (spec 4.1): operations and results, no rows, no SQL, no screen state. Each slice adds
// the operations it needs to the port it needs them on.

public enum LogLevel: Int, CaseIterable, Comparable, Codable, Sendable {
  case debug, info, warning, error

  public static func < (a: LogLevel, b: LogLevel) -> Bool { a.rawValue < b.rawValue }
  public var letter: String { ["D", "I", "W", "E"][rawValue] }
}

/// The app's own log. Every line is redacted before anyone sees it.
public protocol AppLog: Sendable {
  func write(_ level: LogLevel, _ tag: String, _ message: String, _ error: (any Error)?)
  func setLevel(_ level: LogLevel)
  /// The newest lines, oldest first.
  func read(limit: Int) async -> [String]
  /// Everything, with `about` (the app, the device) on top.
  func export(about: [String]) async -> Data
  func clear() async
}

extension AppLog {
  public func info(_ tag: String, _ message: String) { write(.info, tag, message, nil) }
  public func warning(_ tag: String, _ message: String, _ error: (any Error)? = nil) { write(.warning, tag, message, error) }
  public func error(_ tag: String, _ message: String, _ error: (any Error)? = nil) { write(.error, tag, message, error) }
}
