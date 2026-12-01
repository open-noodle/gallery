import CoreAPI
import CoreModel
import Foundation

/// What the Flutter app knows of this device, from a database it exported. Nothing is written to it. For the comparison of slice
/// 7; the app that ships does not use it.
public final class FlutterDatabase {
  public struct Album: Equatable, Sendable {
    public let id: String
    public let name: String
    public let selection: AlbumSelection
    public let isShared: Bool
  }

  public struct Asset: Equatable, Sendable {
    public let id: String
    public let name: String
    /// In whole seconds, as the app keeps it.
    public let adjustedAt: Int64?
    public let checksum: Data?
    public let cloudId: String?
  }

  public struct Unknown: Error, Equatable, CustomStringConvertible {
    public let description: String
  }

  public let version: Int
  let sql: Sql

  /// By the index of BackupSelection in local_album.model.dart.
  private static let selections = [AlbumSelection.selected, .none, .excluded]

  private static let needed = [
    "local_album_entity": ["id", "name", "backup_selection", "is_ios_shared_album"],
    "local_asset_entity": ["id", "name", "adjustment_time", "checksum", "i_cloud_id"],
  ]

  /// `path` is a copy: opening a database in WAL mode may write files beside it.
  public init(path: String) throws {
    sql = try Sql(path: path)
    try sql.script("PRAGMA query_only = ON")
    version = Int(try sql.long("PRAGMA user_version"))
    for (table, columns) in Self.needed.sorted(by: { $0.key < $1.key }) {
      let there = Set(try sql.query("SELECT name FROM pragma_table_info(?1)", table) { $0.text(0) })
      let missing = columns.filter { !there.contains($0) }
      if !missing.isEmpty { throw Unknown(description: "schema \(version) has no \(missing) in \(table)") }
    }
  }

  public func albums() throws -> [Album] {
    try sql.query("SELECT id, name, backup_selection, is_ios_shared_album FROM local_album_entity ORDER BY id") { row in
      let selection = row.int(2)
      return Album(
        id: row.text(0), name: row.text(1),
        selection: Self.selections.indices.contains(selection) ? Self.selections[selection] : .none, isShared: row.bool(3)
      )
    }
  }

  public func assets() throws -> [Asset] {
    try sql.query("SELECT id, name, adjustment_time, checksum, i_cloud_id FROM local_asset_entity ORDER BY id") { row in
      Asset(
        id: row.text(0), name: row.text(1), adjustedAt: row.textOrNil(2).flatMap(Self.seconds),
        checksum: row.textOrNil(3).flatMap { Data(base64Encoded: $0) }, cloudId: row.textOrNil(4)
      )
    }
  }

  /// Drift writes a date as text: UTC with a Z, local with a space and the offset.
  private static func seconds(_ text: String) -> Int64? {
    let parser = ISO8601DateFormatter()
    for options: ISO8601DateFormatter.Options in [[.withInternetDateTime, .withFractionalSeconds], [.withInternetDateTime]] {
      parser.formatOptions = options
      if let date = parser.date(from: text.replacingOccurrences(of: " ", with: "")) {
        return Int64(date.timeIntervalSince1970.rounded(.down))
      }
    }
    return nil
  }
}

/// `different` have the same version, as far as the Flutter app tells versions apart, and other bytes. The text is cut.
public struct FlutterComparison: Equatable, Sendable, CustomStringConvertible {
  public var version = 0
  public var sameHash = 0
  /// Of those that are equal or not: inherited here, so no byte was compared.
  public var inherited = 0
  public var changedSince = 0
  public var onlyFlutterHashed = 0
  public var onlyWeHashed = 0
  public var neitherHashed = 0
  public var different: [String] = []
  public var onlyInFlutter: [String] = []
  public var onlyHere: [String] = []
  public var sameChoices = 0
  public var otherChoices: [String] = []
  public var otherCloudIds: [String] = []

  /// A photo only one app has is a difference when Flutter has it: this index must lack nothing.
  public var isEqual: Bool {
    different.isEmpty && onlyInFlutter.isEmpty && onlyFlutterHashed == 0 && otherChoices.isEmpty && otherCloudIds.isEmpty
  }

  public var description: String {
    var lines = [
      isEqual ? "EQUAL" : "DIFFERENT", "flutter schema \(version)",
      "same checksum: \(sameHash) (\(inherited) inherited), changed since: \(changedSince), hashed by neither: \(neitherHashed)",
      "hashed only by flutter: \(onlyFlutterHashed), only here: \(onlyWeHashed)", "album choices equal: \(sameChoices)",
    ]
    for (what, list) in [
      ("other checksum", different), ("only in flutter", onlyInFlutter), ("only here", onlyHere), ("other choice", otherChoices),
      ("other cloud id", otherCloudIds),
    ] where !list.isEmpty {
      lines.append("\(what): \(list.count)")
      lines += list.prefix(20).map { "  \($0)" }
    }
    return lines.joined(separator: "\n")
  }
}

extension CoreDatabase {
  /// Checksums by local identifier, which both apps take from the same library.
  public func compare(_ flutter: FlutterDatabase, _ account: AccountKey?) async throws -> FlutterComparison {
    struct Ours: Sendable {
      let name: String
      let adjustedAt: Int64?
      let checksum: Data?
      let isInherited: Bool
      let cloudId: String?
    }
    let (ours, choices) = try await read { sql in
      var photos: [String: Ours] = [:]
      try sql.each("SELECT id, name, adjusted_at, checksum, inherited, cloud_id FROM device_asset WHERE available = 1", []) { row in
        photos[row.text(0)] = Ours(
          name: row.text(1), adjustedAt: row.longOrNil(2), checksum: row.blobOrNil(3), isInherited: row.bool(4), cloudId: row.textOrNil(5)
        )
      }
      let choices = try sql.query(
        "SELECT album_id, selection FROM device_album_choice WHERE account = ?1", try account.flatMap { try sql.accountId($0) }
      ) { ($0.text(0), AlbumSelection(rawValue: $0.text(1)) ?? .none) }
      return (photos, Dictionary(uniqueKeysWithValues: choices))
    }
    var out = FlutterComparison()
    out.version = flutter.version
    var theirs = Set<String>()
    for their in try flutter.assets() {
      theirs.insert(their.id)
      guard let our = ours[their.id] else {
        out.onlyInFlutter.append("\(their.name) (\(their.id))")
        continue
      }
      if let cloudId = their.cloudId, cloudId != our.cloudId { out.otherCloudIds.append("\(our.name) (\(their.id))") }
      if our.checksum == nil, their.checksum == nil {
        out.neitherHashed += 1
      } else if their.adjustedAt != our.adjustedAt.map({ Int64((Double($0) / 1000).rounded(.down)) }) {
        out.changedSince += 1
      } else if let checksum = our.checksum, let known = their.checksum {
        if checksum != known {
          out.different.append("\(our.name) (\(their.id))")
        } else {
          out.sameHash += 1
          if our.isInherited { out.inherited += 1 }
        }
      } else if our.checksum == nil {
        out.onlyFlutterHashed += 1
      } else {
        out.onlyWeHashed += 1
      }
    }
    out.onlyHere = ours.filter { !theirs.contains($0.key) }.map { "\($0.value.name) (\($0.key))" }.sorted()
    for album in try flutter.albums() {
      let our = choices[album.id] ?? .none
      if our == album.selection {
        out.sameChoices += 1
      } else {
        out.otherChoices.append("\(album.name): \(album.selection) there, \(our) here")
      }
    }
    return out
  }

  /// Takes over which albums the Flutter app backs up.
  public func takeChoices(_ flutter: FlutterDatabase, _ account: AccountKey) async throws {
    let albums = try flutter.albums()
    try await write { transaction in for album in albums { try transaction.chooseAlbum(account, album.id, album.selection) } }
  }
}
