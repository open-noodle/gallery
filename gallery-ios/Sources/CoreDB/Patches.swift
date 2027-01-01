import CSQLite
import CoreModel
import Foundation

// What the user changed, written when the server has confirmed it. A stream under way may still bring what was before, so each
// change is remembered with the number of that stream: its lines leave the field alone (Schema2). What they said is held, for the
// server may say it only once; it counts when the next whole stream says nothing more about it.

/// How long the server may take to delete what it said it would: it lists it as trash until then.
public let deletionTakes: Int64 = 10 * 60_000

private let asset = "remote_asset"
private let stack = "stack"
private let deleted = "deleted"

/// A value of a column, whatever it is.
enum StoredValue: Equatable, Bindable {
  case null
  case long(Int64)
  case text(String)
  case blob(Data)

  func bind(to statement: OpaquePointer, at index: Int32) -> Int32 {
    switch self {
    case .null: sqlite3_bind_null(statement, index)
    case let .long(value): value.bind(to: statement, at: index)
    case let .text(value): value.bind(to: statement, at: index)
    case let .blob(value): value.bind(to: statement, at: index)
    }
  }

  init(_ value: Int64?) { self = value.map { .long($0) } ?? .null }
  init(_ value: Bool) { self = .long(value ? 1 : 0) }
  init(_ value: RemoteId?) { self = value.map { .blob($0.bytes) } ?? .null }

  var long: Int64? { if case let .long(value) = self { value } else { nil } }
  var text: String? { if case let .text(value) = self { value } else { nil } }
  var id: RemoteId? { if case let .blob(value) = self { RemoteId(bytes: value) } else { nil } }
}

extension Row {
  func value(_ column: Int32) -> StoredValue {
    switch sqlite3_column_type(statement, column) {
    case SQLITE_NULL: .null
    case SQLITE_INTEGER: .long(long(column))
    case SQLITE_BLOB: .blob(blob(column))
    default: .text(text(column))
    }
  }
}

private struct Patch {
  let entity: String
  let id: Data
  let field: String
  let stream: Int64
  let at: Int64
  let held: Bool
  let value: StoredValue

  init(_ row: Row) {
    entity = row.text(0)
    id = row.blob(1)
    field = row.text(2)
    stream = row.long(3)
    at = row.long(4)
    held = row.bool(5)
    value = row.value(6)
  }

  static let columns = "SELECT entity, id, field, stream, at, held, value FROM patch"
}

// MARK: What the user did

extension Transaction {
  /// The server is about to be asked for what changed.
  public func beginStream() throws { try execute("UPDATE sync_state SET stream = stream + 1") }

  /// Whether the remote tables are `account`'s.
  public func belongs(to account: AccountKey) throws -> Bool {
    try long(
      "SELECT count(*) FROM sync_state s JOIN account a ON a.id = s.account WHERE a.user_id = ?1 AND a.local = ?2", account.userId,
      account.local
    ) == 1
  }

  public func patchFavorites(_ ids: [RemoteId], _ favorite: Bool, at: Int64) throws {
    for id in ids where try patched(asset, id, at, "is_favorite") {
      let other = "SELECT row_key FROM remote_asset WHERE id = ?1 AND is_favorite <> ?2"
      guard let row = try single(other, id, favorite, row: { $0.long(0) }) else { continue }
      try run("UPDATE remote_asset SET is_favorite = ?2 WHERE row_key = ?1", row, favorite)
      retile(row)
    }
  }

  /// `visibility` as the column has it.
  public func patchVisibility(_ ids: [RemoteId], _ visibility: String, at: Int64) throws {
    for id in ids where try patched(asset, id, at, "visibility") {
      try execute("UPDATE remote_asset SET visibility = ?2 WHERE id = ?1 AND visibility <> ?2", id, visibility)
    }
  }

  public func patchTrashed(_ ids: [RemoteId], at: Int64) throws {
    for id in ids where try patched(asset, id, at, "deleted_at") {
      try execute("UPDATE remote_asset SET deleted_at = ?2 WHERE id = ?1 AND deleted_at IS NULL", id, at)
    }
  }

  public func patchRestored(_ ids: [RemoteId], at: Int64) throws {
    for id in ids where try patched(asset, id, at, "deleted_at") {
      try execute("UPDATE remote_asset SET deleted_at = NULL WHERE id = ?1 AND deleted_at IS NOT NULL", id)
    }
  }

  /// Gone for good. The server deletes a little later than it says so, and lists them as trash until then: here they stay hidden
  /// until it is done, or for `deletionTakes` at most.
  public func patchDeleted(_ ids: [RemoteId], at: Int64) throws {
    let here = try ids.filter { try long("SELECT count(*) FROM remote_asset WHERE id = ?1", $0) == 1 }
    try deleteAssets(here, gone: true)
    for id in here { try remember(asset, id.bytes, deleted, at) }
  }

  /// Stacks that went into this one are no more.
  public func patchStacked(_ stack: RemoteId, owner: RemoteId, cover: RemoteId, _ members: [RemoteId], at: Int64) throws {
    for id in members {
      let before = try single("SELECT stack_id FROM remote_asset WHERE id = ?1", id) { $0.idOrNil(0) } ?? nil
      if let before, before != stack { try delete(.stack, before) }
    }
    try upsert(.stack, stack, at, at, owner, cover)
    for id in members where try patched(asset, id, at, "stack_id") {
      try execute("UPDATE remote_asset SET stack_id = ?2 WHERE id = ?1", id, stack)
    }
  }

  public func patchUnstacked(_ stacks: [RemoteId], at: Int64) throws {
    for stack in stacks {
      try delete(.stack, stack)
      for id in try query("SELECT id FROM remote_asset WHERE stack_id = ?1", stack, row: { $0.id(0) })
      where try patched(asset, id, at, "stack_id") {
        try execute("UPDATE remote_asset SET stack_id = NULL WHERE id = ?1", id)
      }
    }
  }

  public func patchStackCover(_ id: RemoteId, _ cover: RemoteId, at: Int64) throws {
    guard try patched(stack, id, at, "primary_asset_id") else { return }
    try execute("UPDATE stack SET primary_asset_id = ?2 WHERE id = ?1", id, cover)
  }

  /// Remembers that `field` of a row was changed. False when there is no such row, and so nothing to change.
  private func patched(_ entity: String, _ id: RemoteId, _ at: Int64, _ field: String) throws -> Bool {
    guard try long("SELECT count(*) FROM \(entity) WHERE id = ?1", id) == 1 else { return false }
    try remember(entity, id.bytes, field, at)
    return true
  }

  private func remember(_ entity: String, _ id: Data, _ field: String, _ at: Int64) throws {
    try execute(
      "INSERT INTO patch VALUES (?1, ?2, ?3, (SELECT stream FROM sync_state), ?4, 0, NULL) ON CONFLICT (entity, id, field) "
        + "DO UPDATE SET stream = excluded.stream, at = excluded.at, held = 0, value = NULL",
      entity, id, field, at
    )
    patchesChanged()
  }

  // MARK: What a stream says about it

  private func patches(of id: Data, in entity: String = asset) throws -> [Patch] {
    try query("\(Patch.columns) WHERE entity = ?1 AND id = ?2", entity, id, row: Patch.init)
  }

  private func hold(_ patch: Patch, _ value: StoredValue) throws {
    try execute(
      "UPDATE patch SET held = 1, value = ?4 WHERE entity = ?1 AND id = ?2 AND field = ?3", patch.entity, patch.id, patch.field, value
    )
  }

  private func drop(_ patch: Patch) throws {
    try execute("DELETE FROM patch WHERE entity = ?1 AND id = ?2 AND field = ?3", patch.entity, patch.id, patch.field)
    patchesChanged()
  }

  /// `line` with what is here, where it may be from before a change.
  func afterPatches(_ line: RemoteAssetRow) throws -> RemoteAssetRow {
    guard try hasPatches() else { return line }
    let id = line.id.bytes, now = try stream()
    var row = line
    for patch in try patches(of: id) {
      let isNewer = now > patch.stream
      if patch.field == deleted {
        // Until it is gone the server has it in its trash. One that is not there was taken back.
        if isNewer, line.deletedAt == nil {
          try drop(patch)
        } else {
          try hold(patch, .text(line.visibility))
          row.visibility = "hidden"
        }
        continue
      }
      let here = isNewer ? nil : try single("SELECT \(patch.field) FROM remote_asset WHERE id = ?1", id) { $0.value(0) }
      guard let here else {
        try drop(patch)
        continue
      }
      switch patch.field {
      case "is_favorite":
        try hold(patch, StoredValue(line.isFavorite))
        row.isFavorite = here.long == 1
      case "visibility":
        try hold(patch, .text(line.visibility))
        row.visibility = here.text ?? line.visibility
      case "deleted_at":
        try hold(patch, StoredValue(line.deletedAt))
        row.deletedAt = here.long
      default:
        try hold(patch, StoredValue(line.stackId))
        row.stackId = here.id
      }
    }
    return row
  }

  /// Whether the favorite the stream brings may be written.
  func mayFavorite(_ id: RemoteId, _ favorite: Bool) throws -> Bool {
    guard try hasPatches(), let patch = try patches(of: id.bytes).first(where: { $0.field == "is_favorite" }) else { return true }
    if try stream() > patch.stream {
      try drop(patch)
      return true
    }
    try hold(patch, StoredValue(favorite))
    return false
  }

  /// A stack as a stream brings it, with the cover that is here where the stream's may be from before a change.
  public func putStack(_ id: RemoteId, _ created: Int64, _ updated: Int64, owner: RemoteId, cover: RemoteId) throws {
    try upsert(.stack, id, created, updated, owner, coverAfterPatches(id, cover))
  }

  private func coverAfterPatches(_ id: RemoteId, _ cover: RemoteId) throws -> RemoteId {
    guard try hasPatches(), let patch = try patches(of: id.bytes, in: stack).first else { return cover }
    let isNewer = try stream() > patch.stream
    let here = isNewer ? nil : try single("SELECT primary_asset_id FROM stack WHERE id = ?1", id) { $0.id(0) }
    guard let here else {
      try drop(patch)
      return cover
    }
    try hold(patch, StoredValue(cover))
    return here
  }

  /// The row is gone, and what was changed about it.
  func forgetPatches(_ id: RemoteId) throws {
    if try hasPatches() { try execute("DELETE FROM patch WHERE entity = ?1 AND id = ?2", asset, id) }
  }

  /// A whole stream has come. What began before it, it has settled; what only an earlier stream said, and this one did not say
  /// anew, is how it is.
  func settlePatches(now: Int64) throws {
    guard try hasPatches() else { return }
    for patch in try query("\(Patch.columns) WHERE stream < (SELECT stream FROM sync_state)", row: Patch.init) {
      if patch.field == deleted, now - patch.at < deletionTakes { continue }
      if patch.held {
        let field = patch.field == deleted ? "visibility" : patch.field
        try execute("UPDATE \(patch.entity) SET \(field) = ?2 WHERE id = ?1", patch.id, patch.value)
      }
      try drop(patch)
    }
  }
}
