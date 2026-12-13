import CSQLite
import Foundation
import Synchronization

/// The core database: one writer and a few readers on one WAL file, in one process. A read sees one commit and never waits for
/// a write. Only the writer checkpoints: readers are read-only and close first.
///
/// What runs on a connection is synchronous, so nothing else gets in between, and each connection has a thread of its own to
/// block instead of one that other tasks need.
public final class CoreDatabase: Sendable {
  /// When a commit has returned.
  enum Durability {
    /// It is on the disk. The server is acknowledged right after, so one lost to a power cut would be missing until the next
    /// reset. `synchronous = FULL` alone only hands it to the drive: on Apple systems the drive's cache needs `fullfsync`.
    case disk
    /// Nothing is known. For tests, which make thousands of databases.
    case none
  }

  let writer: Connection
  private let readers: ReaderPool
  private let log = CommitLog()

  private init(writer: Connection, readers: ReaderPool) {
    self.writer = writer
    self.readers = readers
  }

  public static func open(path: String, readers: Int = 3) async throws -> CoreDatabase {
    try await open(path: path, readers: readers, durability: .disk)
  }

  static func open(
    path: String, readers: Int = 3, durability: Durability, migrations: Migrations = .core
  ) async throws -> CoreDatabase {
    let writer = Connection(name: "writer")
    try await writer.open(path: path, durability: durability, migrations: migrations)
    var opened: [Connection] = []
    do {
      for i in 0..<readers {
        let reader = Connection(name: "reader \(i)")
        opened.append(reader)
        try await reader.open(path: path, durability: durability, migrations: nil)
      }
    } catch {
      for connection in opened { await connection.close() }
      await writer.close()
      throw error
    }
    return CoreDatabase(writer: writer, readers: ReaderPool(opened))
  }

  /// A folder for databases: not in backups, where local identifiers of another phone would return, and readable while the
  /// phone is locked, where backup runs.
  public static func prepareFolder(_ folder: URL) throws {
    var attributes: [FileAttributeKey: Any] = [:]
    #if os(iOS)
    attributes[.protectionKey] = FileProtectionType.completeUntilFirstUserAuthentication
    #endif
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: attributes)
    // For a folder that was already there.
    if !attributes.isEmpty { try FileManager.default.setAttributes(attributes, ofItemAtPath: folder.path) }
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    var folder = folder
    try folder.setResourceValues(values)
  }

  /// The number of the last commit that changed something.
  public var version: Int64 { log.version }

  /// Returns when there is a commit after `version`, and at once when the task is cancelled.
  func next(after version: Int64) async { _ = await log.next(after: version) }

  /// What the commits after `version` changed, as one.
  public func changes(since version: Int64) -> Changes { log.since(version) }

  /// `body` sees one snapshot of the database, whatever is written meanwhile.
  public func read<T: Sendable>(_ body: @Sendable (Sql) throws -> T) async throws -> T {
    let reader = try await readers.take()
    defer { readers.give(reader) }
    return try await reader.read(body)
  }

  /// All of `body` or nothing. `version` moves once, after the commit. A task that was cancelled while it waited writes nothing;
  /// one that has begun decides for itself.
  public func write<T: Sendable>(_ body: @Sendable (Transaction) throws -> T) async throws -> T {
    try await writer.write(log, body)
  }

  /// `query` now, and again after every commit that touches a table one of `statements` reads, however deep in it. Commits that
  /// arrive while the consumer is busy count as one.
  public func observe<T: Sendable>(
    _ statements: [String], _ query: @escaping @Sendable (Sql) throws -> T
  ) -> AsyncThrowingStream<T, any Error> {
    let state = Mutex(Seen())
    return AsyncThrowingStream(unfolding: { [self] in
      var seen = state.withLock { $0 }
      if seen.version == nil {
        seen.tables = try await read { sql in try statements.reduce(into: []) { $0.formUnion(try sql.tables($1).reads) } }
        seen.version = version
      } else {
        repeat {
          let before = seen.version ?? 0
          let now = await log.next(after: before)
          if Task.isCancelled { return nil }
          seen.version = now
          if changes(since: before).touch(seen.tables) { break }
        } while true
      }
      let next = seen
      state.withLock { $0 = next }
      return try await read(query)
    })
  }

  private struct Seen {
    var tables: Set<String> = []
    var version: Int64?
  }

  /// Waits for what is running. Readers first, so that the last close, which checkpoints, is the writer's.
  public func close() async {
    for reader in await readers.takeAll() { await reader.close() }
    await writer.close()
  }
}

/// One connection, and the thread it blocks.
actor Connection {
  private let queue: DispatchSerialQueue
  private var sql: Sql?

  init(name: String) { queue = DispatchSerialQueue(label: "de.opennoodle.gallery.db.\(name)") }

  nonisolated var unownedExecutor: UnownedSerialExecutor { queue.asUnownedSerialExecutor() }

  func open(path: String, durability: CoreDatabase.Durability, migrations: Migrations?) throws {
    // 3.51.2 and older can corrupt a write-ahead log.
    guard sqlite3_libversion_number() >= 3_051_003 else {
      let version = String(cString: sqlite3_libversion())
      throw DatabaseError(code: SQLITE_MISUSE, message: "SQLite \(version) is too old", statement: nil)
    }
    let sql = try Sql(path: path)
    try sql.script("""
      PRAGMA journal_mode = WAL;
      PRAGMA synchronous = \(durability == .disk ? "FULL" : "OFF");
      PRAGMA fullfsync = \(durability == .disk ? 1 : 0);
      PRAGMA checkpoint_fullfsync = \(durability == .disk ? 1 : 0);
      PRAGMA foreign_keys = ON;
      PRAGMA busy_timeout = 5000;
      PRAGMA cache_size = -8000;
      PRAGMA journal_size_limit = 33554432;
      """)
    if let migrations { try migrations.run(sql) } else { try sql.script("PRAGMA query_only = ON") }
    self.sql = sql
  }

  func read<T: Sendable>(_ body: @Sendable (Sql) throws -> T) throws -> T {
    try Task.checkCancellation()
    let sql = try opened()
    return try sql.transaction("BEGIN") { try body(sql) }
  }

  func write<T: Sendable>(_ log: CommitLog, _ body: @Sendable (Transaction) throws -> T) throws -> T {
    try Task.checkCancellation()
    let sql = try opened()
    let transaction = Transaction(sql)
    let result = try sql.transaction("BEGIN IMMEDIATE") { try body(transaction) }
    log.add(transaction.changes())
    return result
  }

  func close() { sql = nil }

  func opened() throws -> Sql {
    guard let sql else { throw DatabaseError.closed }
    return sql
  }
}

/// Who waits for a reader is handed one; a task that is cancelled while it waits takes none with it.
final class ReaderPool: Sendable {
  private struct State {
    var idle: [Connection]
    var closed = false
    var nextWaiter = 0
    var waiting: [(id: Int, continuation: CheckedContinuation<Connection, any Error>)] = []
  }

  private let count: Int
  private let state: Mutex<State>

  init(_ connections: [Connection]) {
    count = connections.count
    state = Mutex(State(idle: connections))
  }

  func take() async throws -> Connection {
    if state.withLock({ $0.closed }) { throw DatabaseError.closed }
    return try await next()
  }

  private func next() async throws -> Connection {
    let id = state.withLock { state in
      state.nextWaiter += 1
      return state.nextWaiter
    }
    return try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { continuation in
        let answer: Result<Connection, any Error>? = state.withLock { state in
          if Task.isCancelled { return .failure(CancellationError()) }
          if let reader = state.idle.popLast() { return .success(reader) }
          state.waiting.append((id, continuation))
          return nil
        }
        if let answer { continuation.resume(with: answer) }
      }
    } onCancel: {
      let waiter = state.withLock { state in
        state.waiting.firstIndex { $0.id == id }.map { state.waiting.remove(at: $0).continuation }
      }
      waiter?.resume(throwing: CancellationError())
    }
  }

  func give(_ reader: Connection) {
    let waiter: CheckedContinuation<Connection, any Error>? = state.withLock { state in
      if state.waiting.isEmpty {
        state.idle.append(reader)
        return nil
      }
      return state.waiting.removeFirst().continuation
    }
    waiter?.resume(returning: reader)
  }

  /// All of them, when the last has been given back, and none is handed out again. Also in a cancelled task. Empty the second
  /// time.
  func takeAll() async -> [Connection] {
    if state.withLock({ state in defer { state.closed = true }; return state.closed }) { return [] }
    return await Task.detached { [self] in
      var all: [Connection] = []
      while all.count < count, let reader = try? await next() { all.append(reader) }
      return all
    }.value
  }
}
