import CSQLite
import CoreModel
import Foundation

// What the sync engine has to remember between streams. Each call is meant to run inside the write it belongs to.

/// The remote tables belong to another session than the one that spoke.
public struct WrongSessionError: Error {}

/// What of a whole stream could not be read: `types` with whether each decides which of the viewer's own photos the server has.
/// A row of `keep` that a resync did not bring may be in there, so it is not known to be gone.
public struct HeldBack: Sendable {
  public let types: [String: Bool]
  public let keep: Set<RemoteTable>

  public init(types: [String: Bool] = [:], keep: Set<RemoteTable> = []) {
    self.types = types
    self.keep = keep
  }
}

extension Transaction {
  /// The row of `account`, made if it is new.
  public func accountId(_ account: AccountKey) throws -> Int64 {
    if let known = try sql.accountId(account) { return known }
    let made = try single(
      "INSERT INTO account (user_id, local) VALUES (?1, ?2) RETURNING id", account.userId, account.local, row: { $0.long(0) }
    )
    guard let made else { throw DatabaseError(code: SQLITE_ERROR, message: "no account was stored", statement: nil) }
    return made
  }

  /// Before the first stream of a session. Remote tables hold one account: another one's rows go first (Android 4.4, rule 7).
  /// The same account's rows stay, but the server starts over for a new session and never says what it deleted since, so this
  /// is a reset.
  public func startSession(_ session: Session) throws {
    let account = try accountId(session.account)
    let stored = try single("SELECT account, generation FROM sync_state") { ($0.longOrNil(0), $0.longOrNil(1)) }
    if let stored, stored.0 == account {
      if stored.1 == session.generation { return }
      try beginReset()
    } else {
      try wipeRemote()
    }
    try execute("UPDATE sync_state SET account = ?1, generation = ?2", account, session.generation)
  }

  /// Empties every remote table and the acks: sign-out, a 401, another account. Device rows, hashes and choices stay.
  public func wipeRemote() throws {
    for table in RemoteTable.allCases { try execute("DELETE FROM \(table.table)") }
    try execute("DELETE FROM space_summary")
    try execute("DELETE FROM remote_asset_gone")
    try execute("DELETE FROM sync_ack")
    try execute("DELETE FROM sync_held")
    try execute("DELETE FROM patch")
    try execute(
      "UPDATE sync_state SET account = NULL, generation = NULL, resetting = 0, completed_at = NULL, completed_mark = NULL, "
        + "space_people = 0"
    )
  }

  /// `SyncResetV1`: everything stored becomes stale and stays visible (rule 6). A second reset on the way starts over.
  public func beginReset() throws {
    try execute("UPDATE sync_state SET mark = mark + 1, resetting = 1")
    try execute("DELETE FROM sync_ack")
  }

  /// `SyncCompleteV1` of `session`. After a reset, what the resync did not bring is gone; returns how many rows went. Links of
  /// device albums to albums the server no longer has go too. What `held` may have brought is left stale, for a later stream to
  /// settle, and the reset goes on until then. `spacePeople`: the stream asked for the people of spaces and none of their lines
  /// was held back, so that a space's list can be built here.
  @discardableResult
  public func completeSync(_ session: Session, now: Int64, held: HeldBack = HeldBack(), spacePeople: Bool = false) throws -> Int {
    guard try sql.isCurrent(session) else { throw WrongSessionError() }
    try settlePatches(now: now)
    let resetting = try long("SELECT resetting FROM sync_state") == 1
    let before = sql.totalChanges
    if resetting {
      for table in RemoteTable.allCases where !held.keep.contains(table) {
        try execute("DELETE FROM \(table.table) WHERE mark < \(mark)")
      }
    }
    let swept = sql.totalChanges - before
    let unsettled = try resetting && held.keep.contains {
      try long("SELECT EXISTS (SELECT 1 FROM \($0.table) WHERE mark < \(mark))") != 0
    }
    try execute(
      "UPDATE sync_state SET resetting = ?1, completed_at = ?2, completed_mark = mark, space_people = ?3", unsettled, now, spacePeople
    )
    try execute("DELETE FROM sync_held")
    for (type, decides) in held.types { try execute("INSERT INTO sync_held VALUES (?1, ?2)", type, decides) }
    let account = try accountId(session.account)
    if !held.keep.contains(.remoteAlbum) {
      try execute(
        "DELETE FROM device_album_link WHERE account = ?1 AND seen = 1 AND remote_album_id NOT IN (SELECT id FROM remote_album)",
        account
      )
    }
    try execute(
      "UPDATE device_album_link SET seen = 1 "
        + "WHERE account = ?1 AND seen = 0 AND remote_album_id IN (SELECT id FROM remote_album)",
      account
    )
    return Int(swept)
  }

  /// In the write that stored the batch; `sent` once the server has it.
  public func noteAck(type: String, ack: String) throws {
    try execute(
      "INSERT INTO sync_ack VALUES (?1, ?2, 0) ON CONFLICT (type) DO UPDATE SET ack = excluded.ack, sent = 0", type, ack
    )
  }

  public func ackSent(type: String, ack: String) throws {
    try execute("UPDATE sync_ack SET sent = 1 WHERE type = ?1 AND ack = ?2", type, ack)
  }
}

extension Sql {
  func accountId(_ account: AccountKey) throws -> Int64? {
    try single("SELECT id FROM account WHERE user_id = ?1 AND local = ?2", account.userId, account.local) { $0.long(0) }
  }

  /// Whether anything of this session's stream is here. If not, whatever checkpoints the server has for it are of rows this
  /// database never had or no longer has.
  public func hasReceived() throws -> Bool { try long("SELECT EXISTS (SELECT 1 FROM sync_ack)") != 0 }

  public func unsentAcks() throws -> [String: String] {
    Dictionary(uniqueKeysWithValues: try query("SELECT type, ack FROM sync_ack WHERE sent = 0") { ($0.text(0), $0.text(1)) })
  }

  /// Whether it is known which of the viewer's photos the server has: a whole stream has arrived in `session` since the last
  /// reset, and what could not be read of it decides nothing about them. Rows still stale never count as the server's.
  public func isComplete(_ session: Session) throws -> Bool {
    try long(
      "SELECT count(*) \(thisSession) AND \(whole) AND NOT EXISTS (SELECT 1 FROM sync_held WHERE decides_backup = 1)",
      session.account.userId, session.account.local, session.generation
    ) == 1
  }

  /// When a whole stream had last arrived in `session`. Nil from a reset until the next one.
  public func completedAt(_ session: Session) throws -> Int64? {
    try single(
      "\(completedAtStatement) AND \(whole)", session.account.userId, session.account.local, session.generation,
      row: { $0.longOrNil(0) }
    ) ?? nil
  }

  /// What could not be read of the last whole stream, see `HeldBack`.
  public func heldTypes() throws -> [String: Bool] {
    Dictionary(uniqueKeysWithValues: try query(heldStatement) { ($0.text(0), $0.bool(1)) })
  }

  /// Whether the server may have forgotten deletions it never told: it keeps them for 31 days, and asks for a reset only where an
  /// end of a sync older than 30 was acknowledged. While something is held none is, so nobody but this would notice. False until
  /// the resync that follows is whole, so that one which breaks off does not begin anew.
  public func mayHaveMissedDeletions(now: Int64) throws -> Bool {
    try long(
      "SELECT count(*) FROM sync_state s WHERE \(whole) AND s.completed_at < ?1 "
        + "AND NOT EXISTS (SELECT 1 FROM sync_ack WHERE type = 'SyncCompleteV1')",
      now - deletionsKept
    ) != 0
  }

  public func staleRows(_ table: RemoteTable) throws -> Int64 {
    try long("SELECT count(*) FROM \(table.table) WHERE mark < \(mark)")
  }

  func isCurrent(_ session: Session) throws -> Bool {
    try long("SELECT count(*) \(thisSession)", session.account.userId, session.account.local, session.generation) == 1
  }
}

/// What `completedAt` and `heldTypes` read, for `CoreDatabase.observe`.
public let completedAtStatement = "SELECT s.completed_at \(thisSession)"
public let heldStatement = "SELECT type, decides_backup FROM sync_held"

private let deletionsKept: Int64 = 30 * 86_400_000
private let whole = "s.completed_mark = s.mark"
private let thisSession =
  "FROM sync_state s JOIN account a ON a.id = s.account WHERE a.user_id = ?1 AND a.local = ?2 AND s.generation = ?3"
