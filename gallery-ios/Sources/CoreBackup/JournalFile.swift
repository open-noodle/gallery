import CoreModel
import CSQLite
import Foundation

/// The journal could not be read or written: the disk is full, or the file is broken. Uploading stops.
public struct JournalError: Error, Equatable, CustomStringConvertible {
  /// SQLite's extended result code.
  public let code: Int32
  public let message: String
  public var description: String { "the journal: \(message) (\(code))" }
}

/// The app was downgraded. What is in the journal cannot be derived, so it is left alone.
public struct NewerJournal: Error, Equatable {
  public let found: Int
}

/// What a parameter can be. Nil binds NULL.
protocol JournalValue: Sendable {
  func bind(_ statement: OpaquePointer, _ index: Int32) -> Int32
}

extension Int64: JournalValue {
  func bind(_ statement: OpaquePointer, _ index: Int32) -> Int32 { sqlite3_bind_int64(statement, index, self) }
}

extension Int: JournalValue {
  func bind(_ statement: OpaquePointer, _ index: Int32) -> Int32 { sqlite3_bind_int64(statement, index, Int64(self)) }
}

extension Bool: JournalValue {
  func bind(_ statement: OpaquePointer, _ index: Int32) -> Int32 { sqlite3_bind_int64(statement, index, self ? 1 : 0) }
}

extension String: JournalValue {
  func bind(_ statement: OpaquePointer, _ index: Int32) -> Int32 {
    var text = self
    return text.withUTF8 { utf8 in
      let start = UnsafeRawPointer(utf8.baseAddress)?.assumingMemoryBound(to: CChar.self)
      return csqlite_bind_text(statement, index, start, Int32(utf8.count))
    }
  }
}

extension Data: JournalValue {
  func bind(_ statement: OpaquePointer, _ index: Int32) -> Int32 {
    withUnsafeBytes { csqlite_bind_blob(statement, index, $0.baseAddress, Int32($0.count)) }
  }
}

extension RemoteId: JournalValue {
  func bind(_ statement: OpaquePointer, _ index: Int32) -> Int32 { description.bind(statement, index) }
}

struct JournalRow {
  let statement: OpaquePointer

  func isNull(_ column: Int32) -> Bool { sqlite3_column_type(statement, column) == SQLITE_NULL }
  func long(_ column: Int32) -> Int64 { sqlite3_column_int64(statement, column) }
  func longOrNil(_ column: Int32) -> Int64? { isNull(column) ? nil : long(column) }
  func int(_ column: Int32) -> Int { Int(long(column)) }
  func bool(_ column: Int32) -> Bool { long(column) != 0 }

  func text(_ column: Int32) -> String {
    guard let start = sqlite3_column_text(statement, column) else { return "" }
    return String(decoding: UnsafeBufferPointer(start: start, count: Int(sqlite3_column_bytes(statement, column))), as: UTF8.self)
  }

  func textOrNil(_ column: Int32) -> String? { isNull(column) ? nil : text(column) }

  func blobOrNil(_ column: Int32) -> Data? {
    guard let start = sqlite3_column_blob(statement, column) else { return nil }
    return Data(bytes: start, count: Int(sqlite3_column_bytes(statement, column)))
  }

  func blob(_ column: Int32) -> Data { blobOrNil(column) ?? Data() }
  func idOrNil(_ column: Int32) -> RemoteId? { textOrNil(column).flatMap { RemoteId($0) } }
  /// The schema has no other text there.
  func id(_ column: Int32) -> RemoteId { idOrNil(column) ?? RemoteId(high: 0, low: 0) }
}

/// One connection, used by one thread at a time.
final class JournalSql {
  private let connection: OpaquePointer
  private var prepared: [String: OpaquePointer] = [:]

  init(path: String) throws {
    var connection: OpaquePointer?
    let code = sqlite3_open_v2(path, &connection, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE, nil)
    guard code == SQLITE_OK, let connection else {
      let message = connection.map { String(cString: sqlite3_errmsg($0)) } ?? "out of memory"
      sqlite3_close(connection)
      throw JournalError(code: code, message: message)
    }
    sqlite3_extended_result_codes(connection, 1)
    self.connection = connection
  }

  deinit {
    for statement in prepared.values { sqlite3_finalize(statement) }
    sqlite3_close_v2(connection)
  }

  var totalChanges: Int64 { sqlite3_total_changes64(connection) }

  func execute(_ sql: String, _ args: (any JournalValue)?...) throws { try each(sql, args) { _ in } }

  func query<T>(_ sql: String, _ args: (any JournalValue)?..., row: (JournalRow) throws -> T) throws -> [T] {
    var out: [T] = []
    try each(sql, args) { out.append(try row($0)) }
    return out
  }

  func single<T>(_ sql: String, _ args: (any JournalValue)?..., row: (JournalRow) throws -> T) throws -> T? {
    var out: T?
    try each(sql, args) { if out == nil { out = try row($0) } }
    return out
  }

  func long(_ sql: String, _ args: (any JournalValue)?...) throws -> Int64 {
    var out: Int64 = 0
    try each(sql, args) { out = $0.long(0) }
    return out
  }

  private func each(_ sql: String, _ args: [(any JournalValue)?], _ row: (JournalRow) throws -> Void) throws {
    let statement = try prepare(sql)
    defer {
      sqlite3_reset(statement)
      sqlite3_clear_bindings(statement)
    }
    for (i, value) in args.enumerated() {
      let index = Int32(i + 1)
      let code = value?.bind(statement, index) ?? sqlite3_bind_null(statement, index)
      guard code == SQLITE_OK else { throw error(code) }
    }
    while true {
      switch sqlite3_step(statement) {
      case SQLITE_ROW: try row(JournalRow(statement: statement))
      case SQLITE_DONE: return
      case let code: throw error(code)
      }
    }
  }

  private func prepare(_ sql: String) throws -> OpaquePointer {
    if let known = prepared[sql] { return known }
    var statement: OpaquePointer?
    let code = sqlite3_prepare_v3(connection, sql, -1, UInt32(SQLITE_PREPARE_PERSISTENT), &statement, nil)
    guard code == SQLITE_OK, let statement else { throw error(code) }
    prepared[sql] = statement
    return statement
  }

  func script(_ sql: String) throws {
    let code = sqlite3_exec(connection, sql, nil, nil, nil)
    guard code == SQLITE_OK else { throw error(code) }
  }

  func transaction<T>(_ body: () throws -> T) throws -> T {
    try execute("BEGIN IMMEDIATE")
    do {
      let result = try body()
      try execute("COMMIT")
      return result
    } catch {
      // A full disk may have rolled back already.
      if sqlite3_get_autocommit(connection) == 0 { try? execute("ROLLBACK") }
      throw error
    }
  }

  private func error(_ code: Int32) -> JournalError {
    JournalError(code: code, message: String(cString: sqlite3_errmsg(connection)))
  }
}

/// The journal's file and the thread it blocks.
actor JournalFile {
  private let queue = DispatchSerialQueue(label: "de.opennoodle.gallery.journal")
  private var sql: JournalSql?

  nonisolated var unownedExecutor: UnownedSerialExecutor { queue.asUnownedSerialExecutor() }

  func open(_ path: String, durable: Bool) throws {
    let sql = try JournalSql(path: path)
    // On the disk when a write returns: what was accepted is only here until a sync says it.
    try sql.script("""
      PRAGMA journal_mode = WAL;
      PRAGMA synchronous = \(durable ? "FULL" : "OFF");
      PRAGMA fullfsync = \(durable ? 1 : 0);
      PRAGMA checkpoint_fullfsync = \(durable ? 1 : 0);
      PRAGMA foreign_keys = ON;
      PRAGMA busy_timeout = 5000;
      """)
    let found = Int(try sql.long("PRAGMA user_version"))
    if found > journalSchemas.count { throw NewerJournal(found: found) }
    for (i, schema) in journalSchemas.enumerated().dropFirst(found) {
      try sql.transaction { try sql.script(schema + "\nPRAGMA user_version = \(i + 1);") }
    }
    self.sql = sql
  }

  func read<T: Sendable>(_ body: @Sendable (JournalSql) throws -> T) throws -> T {
    let sql = try opened()
    return try body(sql)
  }

  /// All of `body` or nothing, also in a task that is cancelled: what happened is written down. With whether it changed anything.
  func write<T: Sendable>(_ body: @Sendable (JournalSql) throws -> T) throws -> (T, Bool) {
    let sql = try opened()
    let before = sql.totalChanges
    let result = try sql.transaction { try body(sql) }
    return (result, sql.totalChanges != before)
  }

  /// As on a disk that is full, for tests.
  func limit(full: Bool) throws { try opened().script("PRAGMA query_only = \(full ? 1 : 0)") }

  func close() { sql = nil }

  private func opened() throws -> JournalSql {
    guard let sql else { throw JournalError(code: SQLITE_MISUSE, message: "closed") }
    return sql
  }
}

/// Each brings the one before it up to date. One that was released is never edited.
let journalSchemas = [schema1, schema2, schema3, schema4, schema5, schema6, schema7]

private let schema1 = """
  -- What cannot be derived. Everything but the install's own id belongs to one account. Ids are text, times epoch
  -- milliseconds, a device photo is its local identifier, a version its JSON.

  CREATE TABLE account (
    id INTEGER PRIMARY KEY,
    user_id TEXT NOT NULL,
    local TEXT NOT NULL,
    -- What the user chose; kept while a session that the server ended waits for its user.
    is_on INTEGER NOT NULL DEFAULT 0 CHECK (is_on IN (0, 1)),
    photos_on_cellular INTEGER NOT NULL DEFAULT 0 CHECK (photos_on_cellular IN (0, 1)),
    videos_on_cellular INTEGER NOT NULL DEFAULT 0 CHECK (videos_on_cellular IN (0, 1)),
    UNIQUE (user_id, local)
  ) STRICT;

  CREATE TABLE install (
    one INTEGER PRIMARY KEY CHECK (one = 1),
    device_id TEXT NOT NULL
  ) STRICT;

  -- The last try for each photo. Deleted when the server has it.
  CREATE TABLE attempt (
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    device TEXT NOT NULL,
    version TEXT NOT NULL,
    -- NULL: it could not even be read.
    sha1 BLOB CHECK (length(sha1) = 20),
    request_id TEXT NOT NULL,
    -- reading: from the library. video: the video of a Live Photo is on its way. sending: the photo is. checking: nobody knows.
    -- failed: the server does not have it. attached: its missing video was sent and attached.
    phase TEXT NOT NULL CHECK (phase IN ('reading', 'video', 'sending', 'checking', 'failed', 'attached')),
    tries INTEGER NOT NULL,
    changes INTEGER NOT NULL,
    failed_at INTEGER NOT NULL,
    next_at INTEGER NOT NULL,
    error TEXT,
    detail TEXT,
    PRIMARY KEY (account, device)
  ) STRICT, WITHOUT ROWID;

  -- Bytes the server took or has in another form, until a sync says the same.
  CREATE TABLE accepted (
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    sha1 BLOB NOT NULL CHECK (length(sha1) = 20),
    remote_id TEXT NOT NULL,
    -- same: the asset has these bytes. other: it has others, the server keeps it instead. unknown: it could not be looked at.
    relation TEXT NOT NULL CHECK (relation IN ('same', 'other', 'unknown')),
    trashed INTEGER NOT NULL CHECK (trashed IN (0, 1)),
    accepted_at INTEGER NOT NULL,
    -- The end of the last complete sync when it was accepted, and of the first one after that without it.
    synced_at INTEGER,
    absent_at INTEGER,
    PRIMARY KEY (account, sha1)
  ) STRICT, WITHOUT ROWID;

  -- What is still to do for an accepted one. Nothing of it ever fails the upload.
  CREATE TABLE followup (
    id INTEGER PRIMARY KEY,
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    sha1 BLOB NOT NULL CHECK (length(sha1) = 20),
    remote_id TEXT NOT NULL,
    -- remember: the photo's next edit replaces these bytes. stack: on the asset with the bytes of target.
    kind TEXT NOT NULL CHECK (kind IN ('remember', 'stack')),
    device TEXT NOT NULL,
    target BLOB NOT NULL,
    tries INTEGER NOT NULL DEFAULT 0,
    failed_at INTEGER NOT NULL DEFAULT 0,
    next_at INTEGER NOT NULL DEFAULT 0,
    UNIQUE (account, sha1, kind, device, target)
  ) STRICT;

  -- What the user asked to upload.
  CREATE TABLE manual (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    device TEXT NOT NULL,
    name TEXT NOT NULL,
    video INTEGER NOT NULL CHECK (video IN (0, 1)),
    state TEXT NOT NULL CHECK (state IN ('waiting', 'failed')),
    error TEXT,
    detail TEXT,
    UNIQUE (account, device)
  ) STRICT;
  """

private let schema2 = """
  -- Files the system sends while the app may not run. The photo's attempt is 'checking' meanwhile: nobody knows. A row
  -- without a task of the system's is one whose answer nobody got.
  CREATE TABLE handed (
    id TEXT PRIMARY KEY,
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    device TEXT NOT NULL,
    version TEXT NOT NULL,
    -- The photo's, and those of the file that is sent, which may be the video of a Live Photo.
    sha1 BLOB NOT NULL CHECK (length(sha1) = 20),
    sent BLOB NOT NULL CHECK (length(sent) = 20),
    part TEXT NOT NULL CHECK (part IN ('photo', 'pairedVideo')),
    -- What the photo is an edit of.
    previous BLOB,
    size INTEGER NOT NULL,
    video INTEGER NOT NULL CHECK (video IN (0, 1)),
    manual INTEGER NOT NULL CHECK (manual IN (0, 1)),
    any_network INTEGER NOT NULL CHECK (any_network IN (0, 1)),
    began_at INTEGER NOT NULL,
    UNIQUE (account, device)
  ) STRICT;

  -- What ran while no screen was up, and why it ended.
  CREATE TABLE run (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    kind TEXT NOT NULL,
    began_at INTEGER NOT NULL,
    -- What the device was like, in plain words.
    conditions TEXT NOT NULL,
    ended_at INTEGER,
    why TEXT,
    detail TEXT,
    uploaded INTEGER NOT NULL DEFAULT 0,
    handed INTEGER NOT NULL DEFAULT 0,
    failed INTEGER NOT NULL DEFAULT 0
  ) STRICT;

  -- When all that is selected was last backed up, and when backup was turned on.
  ALTER TABLE account ADD COLUMN good_at INTEGER;
  ALTER TABLE account ADD COLUMN on_since INTEGER;
  """

private let schema3 = """
  -- Device albums to server albums: whether the user wants it, and the follow-up that puts an uploaded photo into the
  -- server albums of its device albums. SQLite cannot widen a CHECK, so the table is made again.
  ALTER TABLE account ADD COLUMN sync_albums INTEGER NOT NULL DEFAULT 0 CHECK (sync_albums IN (0, 1));

  CREATE TABLE followup_new (
    id INTEGER PRIMARY KEY,
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    sha1 BLOB NOT NULL CHECK (length(sha1) = 20),
    remote_id TEXT NOT NULL,
    -- remember: the photo's next edit replaces these bytes. stack: on the asset with the bytes of target. albums: into the
    -- server albums of the device albums the photo of device is in, as they are when it is done.
    kind TEXT NOT NULL CHECK (kind IN ('remember', 'stack', 'albums')),
    device TEXT NOT NULL,
    target BLOB NOT NULL,
    tries INTEGER NOT NULL DEFAULT 0,
    failed_at INTEGER NOT NULL DEFAULT 0,
    next_at INTEGER NOT NULL DEFAULT 0,
    UNIQUE (account, sha1, kind, device, target)
  ) STRICT;
  INSERT INTO followup_new SELECT * FROM followup;
  DROP TABLE followup;
  ALTER TABLE followup_new RENAME TO followup;
  """

private let schema4 = """
  -- Photos only on this device that were put into an album or a space: uploaded as asked for in manual, then put
  -- there. remote_id: what the server has of them, once it has; they then only wait to be put there. given_up: the server will
  -- not have one there, detail says why in its words; it shows as failed until the user forgets it or asks again. target is
  -- 'album <id>', 'space <id>' or 'spaceAlbum <space> <album>'.
  CREATE TABLE collection (
    id INTEGER PRIMARY KEY,
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    device TEXT NOT NULL,
    name TEXT NOT NULL,
    target TEXT NOT NULL,
    remote_id TEXT,
    tries INTEGER NOT NULL DEFAULT 0,
    failed_at INTEGER NOT NULL DEFAULT 0,
    next_at INTEGER NOT NULL DEFAULT 0,
    given_up INTEGER NOT NULL DEFAULT 0 CHECK (given_up IN (0, 1)),
    detail TEXT,
    UNIQUE (account, device, target)
  ) STRICT;
  """

private let schema5 = """
  -- Photos deleted on the server that the user chose never to upload again: nothing sends them, also once the server's trash
  -- is emptied and it has forgotten them, until the user allows them again. device is the photo's local identifier.
  CREATE TABLE kept_off (
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    device TEXT NOT NULL,
    kept_at INTEGER NOT NULL,
    PRIMARY KEY (account, device)
  ) STRICT, WITHOUT ROWID;
  """

private let schema6 = """
  -- Live Photos whose video cannot be read on this device, which the user chose to back up without it: the photo
  -- goes alone, or the one the server has counts as backed up, and the video is not tried any more. For
  -- this version of the photo only: an edit goes whole again.
  CREATE TABLE without_motion (
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    device TEXT NOT NULL,
    version TEXT NOT NULL,
    chosen_at INTEGER NOT NULL,
    PRIMARY KEY (account, device)
  ) STRICT, WITHOUT ROWID;
  """

private let schema7 = """
  -- The follow-up that makes the frames of a burst one stack. SQLite cannot widen a CHECK, so the table is made again.
  CREATE TABLE followup_new (
    id INTEGER PRIMARY KEY,
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    sha1 BLOB NOT NULL CHECK (length(sha1) = 20),
    remote_id TEXT NOT NULL,
    -- remember: the photo's next edit replaces these bytes. stack: on the asset with the bytes of target. albums: into the
    -- server albums of the device albums the photo of device is in, as they are when it is done. burst: into one stack with
    -- the frames of the burst the photo of device is in, as many as the server has when it is done.
    kind TEXT NOT NULL CHECK (kind IN ('remember', 'stack', 'albums', 'burst')),
    device TEXT NOT NULL,
    target BLOB NOT NULL,
    tries INTEGER NOT NULL DEFAULT 0,
    failed_at INTEGER NOT NULL DEFAULT 0,
    next_at INTEGER NOT NULL DEFAULT 0,
    UNIQUE (account, sha1, kind, device, target)
  ) STRICT;
  INSERT INTO followup_new SELECT * FROM followup;
  DROP TABLE followup;
  ALTER TABLE followup_new RENAME TO followup;
  """
