import CoreModel
import Foundation

/// What a widget says, before it is said: a key of the strings and its arguments, so that the extension says it in the app's
/// language with its plural forms (`specs/2026-12-15-native-widgets-design.md`, "Strings"), or a text the app already said.
public struct WidgetSaying: Hashable, Sendable {
  public enum Argument: Hashable, Sendable {
    case number(Int)
    case text(String)
    /// Epoch milliseconds, said relative to now as the system says it, and kept current without a reload.
    case time(Int64)
    /// Epoch milliseconds, said as the day it fell on (`WidgetDay`).
    case day(Int64)
    /// Epoch milliseconds of the start of a day, said as its weekday.
    case weekday(Int64)
    /// Epoch milliseconds of the start of a day, said as its day and abbreviated month ("22 Dec").
    case date(Int64)
    /// A size in bytes, said as the Cleanup screen says sizes ("1.2 GiB").
    case bytes(Int64)
  }

  /// Nil for one the app said.
  public var key: String?
  public var arguments: [String: Argument]
  public var said: String?

  public init(_ key: String, _ arguments: [String: Argument] = [:]) {
    self.key = key
    self.arguments = arguments
    said = nil
  }

  public init(said: String) {
    key = nil
    arguments = [:]
    self.said = said
  }

  /// The time it says, if it says one.
  public var time: Int64? {
    for value in arguments.values { if case let .time(at) = value { return at } }
    return nil
  }
}

extension ShelfLink {
  public static func space(_ id: RemoteId) -> ShelfLink { ShelfLink(path: "space?id=\(id)") }
  public static func album(_ id: RemoteId) -> ShelfLink { ShelfLink(path: "album?id=\(id)") }
  public static let spaces = ShelfLink(path: "spaces")
  public static let backup = ShelfLink(path: "backup")
  /// The sheet with a run started (Back up now).
  public static let backUpNow = ShelfLink(path: "backup?now=1")
  /// Cleanup, as the app opens it from its icon.
  public static let cleanup = ShelfLink(path: "cleanup")
  /// Cleanup on one of its queues (`space_hogs`, `blurry`, ...).
  public static func cleanup(_ queue: String) -> ShelfLink { ShelfLink(path: "cleanup?queue=\(queue)") }
}
