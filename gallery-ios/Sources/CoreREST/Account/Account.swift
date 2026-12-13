import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// `GET /users/me`, as far as screens need it. An older server lacks fields the current one always sends; a field of another form
/// counts as missing.
public struct AccountUser: Hashable, Codable, Sendable {
  public var name = ""
  public var email = ""
  public var isAdmin = false
  public var avatarColor = "primary"
  /// Empty without a picture.
  public var profileImagePath = ""
  public var profileChangedAt = ""
  public var quotaSizeInBytes: Int64?
  public var quotaUsageInBytes: Int64?

  public init() {}

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    func text(_ key: CodingKeys) -> String { String((box.lenient(String.self, key) ?? "").unicodeScalars.prefix(500)) }
    name = ServerText.line(text(.name))
    email = ServerText.line(text(.email))
    isAdmin = box.lenient(Bool.self, .isAdmin) ?? false
    avatarColor = box.lenient(String.self, .avatarColor) ?? "primary"
    profileImagePath = text(.profileImagePath)
    profileChangedAt = text(.profileChangedAt)
    quotaSizeInBytes = box.lenient(Int64.self, .quotaSizeInBytes)
    quotaUsageInBytes = box.lenient(Int64.self, .quotaUsageInBytes)
  }
}

/// `GET /server/storage`. The server has written the numbers out.
public struct ServerStorage: Hashable, Codable, Sendable {
  public var diskUse = ""
  public var diskSize = ""
  public var diskUsagePercentage = 0.0

  public init() {}

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    diskUse = ServerText.line(String((box.lenient(String.self, .diskUse) ?? "").prefix(40)))
    diskSize = ServerText.line(String((box.lenient(String.self, .diskSize) ?? "").prefix(40)))
    diskUsagePercentage = box.lenient(Double.self, .diskUsagePercentage) ?? 0
  }
}

public struct StorageUsage: Hashable, Sendable {
  public let used: String
  public let total: String
  /// 0 to 1: more than everything is a full bar.
  public let fraction: Double

  init(_ used: String, _ total: String, _ part: Double) {
    self.used = used
    self.total = total
    fraction = part.isFinite ? min(max(part, 0), 1) : 0
  }
}

public struct AccountFacts: Hashable, Codable, Sendable {
  public var user: AccountUser?
  public var storage: ServerStorage?

  public init(user: AccountUser? = nil, storage: ServerStorage? = nil) {
    self.user = user
    self.storage = storage
  }

  /// The user's quota, or else the server's disk (`app_bar_dialog.dart`). Nil until the server has ever said.
  public var usage: StorageUsage? {
    if let quota = user?.quotaSizeInBytes, quota > 0 {
      let used = max(0, user?.quotaUsageInBytes ?? 0)
      return StorageUsage(formatBytes(used), formatBytes(quota), Double(used) / Double(quota))
    }
    guard let storage, !storage.diskSize.isEmpty else { return nil }
    return StorageUsage(storage.diskUse, storage.diskSize, storage.diskUsagePercentage / 100)
  }
}

/// As the server writes sizes (`bytes_units.dart`), so a quota reads like the disk.
public func formatBytes(_ bytes: Int64) -> String {
  let units = ["B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB"]
  var value = Double(bytes), unit = 0
  while value >= 1024, unit < units.count - 1 {
    value /= 1024
    unit += 1
  }
  return String(format: unit == 0 ? "%.0f %@" : "%.1f %@", locale: Locale(identifier: "en_US_POSIX"), value, units[unit])
}

/// The profile picture's file, and of which version it is.
public struct AccountPicture: Hashable, Codable, Sendable {
  public let version: String
  public let data: Data

  public init(version: String, data: Data) {
    self.version = version
    self.data = data
  }
}

/// The signed-in user, as last known.
public protocol Account: Sendable {
  var facts: LiveValue<AccountFacts> { get }

  /// Nil without one.
  var picture: LiveValue<AccountPicture?> { get }

  /// What is shown stays when the server cannot be reached.
  func refresh() async

  /// Throws `AppError`; otherwise the server has the picture now.
  func setPicture(jpeg: Data) async throws
}
