import CSQLite
import CoreModel
import Foundation

/// What SQLite said, and which statement it said it about. Never the values: they are somebody's photos.
public struct DatabaseError: Error, Equatable, CustomStringConvertible {
  /// SQLite's extended result code.
  public let code: Int32
  public let message: String
  /// The first line of the statement.
  public let statement: String?

  static let closed = DatabaseError(code: SQLITE_MISUSE, message: "the database is closed", statement: nil)

  public var description: String { "\(message) (\(code))" + (statement.map { " in \($0)" } ?? "") }
}

/// What a parameter can be. Nil binds NULL.
public protocol Bindable: Sendable {
  func bind(to statement: OpaquePointer, at index: Int32) -> Int32
}

extension Int64: Bindable {
  public func bind(to statement: OpaquePointer, at index: Int32) -> Int32 { sqlite3_bind_int64(statement, index, self) }
}

extension Int: Bindable {
  public func bind(to statement: OpaquePointer, at index: Int32) -> Int32 { sqlite3_bind_int64(statement, index, Int64(self)) }
}

extension Bool: Bindable {
  public func bind(to statement: OpaquePointer, at index: Int32) -> Int32 { sqlite3_bind_int64(statement, index, self ? 1 : 0) }
}

extension Double: Bindable {
  public func bind(to statement: OpaquePointer, at index: Int32) -> Int32 { sqlite3_bind_double(statement, index, self) }
}

extension String: Bindable {
  public func bind(to statement: OpaquePointer, at index: Int32) -> Int32 {
    var text = self
    return text.withUTF8 { utf8 in
      let start = UnsafeRawPointer(utf8.baseAddress)?.assumingMemoryBound(to: CChar.self)
      return csqlite_bind_text(statement, index, start, Int32(utf8.count))
    }
  }
}

extension Data: Bindable {
  public func bind(to statement: OpaquePointer, at index: Int32) -> Int32 {
    withUnsafeBytes { csqlite_bind_blob(statement, index, $0.baseAddress, Int32($0.count)) }
  }
}

extension RemoteId: Bindable {
  public func bind(to statement: OpaquePointer, at index: Int32) -> Int32 {
    withUnsafeBytes(of: (high.bigEndian, low.bigEndian)) { csqlite_bind_blob(statement, index, $0.baseAddress, 16) }
  }
}

/// One row of a result, while the statement stands on it.
public struct Row {
  let statement: OpaquePointer

  public func isNull(_ column: Int32) -> Bool { sqlite3_column_type(statement, column) == SQLITE_NULL }
  public func long(_ column: Int32) -> Int64 { sqlite3_column_int64(statement, column) }
  public func longOrNil(_ column: Int32) -> Int64? { isNull(column) ? nil : long(column) }
  public func int(_ column: Int32) -> Int { Int(sqlite3_column_int64(statement, column)) }
  public func bool(_ column: Int32) -> Bool { sqlite3_column_int64(statement, column) != 0 }
  public func real(_ column: Int32) -> Double { sqlite3_column_double(statement, column) }
  public func realOrNil(_ column: Int32) -> Double? { isNull(column) ? nil : real(column) }

  /// Empty for NULL.
  public func text(_ column: Int32) -> String {
    guard let start = sqlite3_column_text(statement, column) else { return "" }
    return String(decoding: UnsafeBufferPointer(start: start, count: Int(sqlite3_column_bytes(statement, column))), as: UTF8.self)
  }

  public func textOrNil(_ column: Int32) -> String? { isNull(column) ? nil : text(column) }

  /// Empty for NULL.
  public func blob(_ column: Int32) -> Data { withBytes(column) { Data($0) } }
  public func blobOrNil(_ column: Int32) -> Data? { isNull(column) ? nil : blob(column) }

  /// Every id in the schema has sixteen bytes; for anything else this is the zero id, which nothing has.
  public func id(_ column: Int32) -> RemoteId { withBytes(column) { RemoteId(bytes: $0) } ?? RemoteId(high: 0, low: 0) }
  public func idOrNil(_ column: Int32) -> RemoteId? { withBytes(column) { RemoteId(bytes: $0) } }

  func withBytes<T>(_ column: Int32, _ body: (UnsafeRawBufferPointer) -> T) -> T {
    let start = sqlite3_column_blob(statement, column)
    return body(UnsafeRawBufferPointer(start: start, count: start == nil ? 0 : Int(sqlite3_column_bytes(statement, column))))
  }
}

extension RemoteId {
  /// Nil unless there are sixteen.
  public init?(bytes: some ContiguousBytes) {
    guard let id = bytes.withUnsafeBytes({ raw in
      raw.count == 16
        ? RemoteId(
          high: UInt64(bigEndian: raw.loadUnaligned(as: UInt64.self)),
          low: UInt64(bigEndian: raw.loadUnaligned(fromByteOffset: 8, as: UInt64.self))
        )
        : nil
    }) else { return nil }
    self = id
  }

  public var bytes: Data { withUnsafeBytes(of: (high.bigEndian, low.bigEndian)) { Data($0) } }
}

/// Which tables a statement reads and which it writes.
struct Tables: Equatable {
  let reads: Set<String>
  let writes: Set<String>
  let writesAssets: Bool

  init(reads: Set<String>, writes: Set<String>) {
    self.reads = reads
    self.writes = writes
    writesAssets = !writes.isDisjoint(with: assetTables)
  }
}

/// One connection, used by one thread at a time. Keeps its statements prepared, and knows which tables each of them reads and
/// writes: not by parsing SQL but by asking SQLite for the program it compiled, so subqueries, triggers and foreign keys are
/// included.
public final class Sql {
  class Prepared {
    let text: String
    let statement: OpaquePointer
    var busy = false
    var tables: Tables?

    init(_ text: String, _ statement: OpaquePointer) {
      self.text = text
      self.statement = statement
    }
  }

  let connection: OpaquePointer
  private var prepared: [String: Prepared] = [:]
  private var roots: [Int64: String]?
  var refusesWrites = false

  init(path: String) throws {
    var connection: OpaquePointer?
    let code = sqlite3_open_v2(path, &connection, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE, nil)
    guard code == SQLITE_OK, let connection else {
      let message = connection.map { String(cString: sqlite3_errmsg($0)) } ?? "out of memory"
      sqlite3_close(connection)
      throw DatabaseError(code: code, message: message, statement: nil)
    }
    sqlite3_extended_result_codes(connection, 1)
    self.connection = connection
  }

  deinit {
    for prepared in prepared.values { sqlite3_finalize(prepared.statement) }
    sqlite3_close_v2(connection)
  }

  /// Runs `sql` for its effect. Parameters are numbered from 1.
  public func execute(_ sql: String, _ args: (any Bindable)?...) throws { try execute(sql, args) }

  public func query<T>(_ sql: String, _ args: (any Bindable)?..., row: (Row) throws -> T) throws -> [T] {
    try query(sql, args, row)
  }

  /// The first row, if there is one.
  public func single<T>(_ sql: String, _ args: (any Bindable)?..., row: (Row) throws -> T) throws -> T? {
    try single(sql, args, row)
  }

  /// The number in the first column of the first row, or 0.
  public func long(_ sql: String, _ args: (any Bindable)?...) throws -> Int64 { try single(sql, args) { $0.long(0) } ?? 0 }

  func execute(_ sql: String, _ args: [(any Bindable)?]) throws { try execute(prepare(sql), args) }

  func query<T>(_ sql: String, _ args: [(any Bindable)?], _ row: (Row) throws -> T) throws -> [T] {
    try query(prepare(sql), args, row)
  }

  func query<T>(_ prepared: Prepared, _ args: [(any Bindable)?], _ row: (Row) throws -> T) throws -> [T] {
    var out: [T] = []
    try each(prepared, args) { out.append(try row($0)) }
    return out
  }

  func single<T>(_ sql: String, _ args: [(any Bindable)?], _ row: (Row) throws -> T) throws -> T? {
    try single(prepare(sql), args, row)
  }

  /// For the bulk reads: no object per row.
  func each(_ sql: String, _ args: [(any Bindable)?], _ row: (Row) throws -> Void) throws {
    try each(prepare(sql), args, row)
  }

  private func each(_ prepared: Prepared, _ args: [(any Bindable)?], _ row: (Row) throws -> Void) throws {
    try running(prepared, args) { while try step(prepared) { try row(Row(statement: prepared.statement)) } }
  }

  func execute(_ prepared: Prepared, _ args: [(any Bindable)?]) throws {
    try running(prepared, args) { while try step(prepared) {} }
  }

  func single<T>(_ prepared: Prepared, _ args: [(any Bindable)?], _ row: (Row) throws -> T) throws -> T? {
    try running(prepared, args) { try step(prepared) ? try row(Row(statement: prepared.statement)) : nil }
  }

  func prepare(_ sql: String) throws -> Prepared {
    if let known = prepared[sql] {
      if !known.busy { return known }
      // The same SQL inside its own loop: one more statement, which is finalized with the last reference to it.
      return Spare(sql, try compile(sql))
    }
    let new = Prepared(sql, try compile(sql))
    prepared[sql] = new
    return new
  }

  private final class Spare: Prepared {
    deinit { sqlite3_finalize(statement) }
  }

  private func compile(_ sql: String) throws -> OpaquePointer {
    var statement: OpaquePointer?
    let code = sqlite3_prepare_v3(connection, sql, -1, UInt32(SQLITE_PREPARE_PERSISTENT), &statement, nil)
    guard code == SQLITE_OK, let statement else { throw error(code, sql) }
    return statement
  }

  private func running<T>(_ prepared: Prepared, _ args: [(any Bindable)?], _ body: () throws -> T) throws -> T {
    let statement = prepared.statement
    guard args.count == Int(sqlite3_bind_parameter_count(statement)) else {
      throw DatabaseError(code: SQLITE_RANGE, message: "\(args.count) values", statement: firstLine(prepared.text))
    }
    if refusesWrites, sqlite3_stmt_readonly(statement) == 0 {
      throw DatabaseError(code: SQLITE_READONLY, message: "writes past the transaction", statement: firstLine(prepared.text))
    }
    prepared.busy = true
    defer {
      sqlite3_reset(statement)
      sqlite3_clear_bindings(statement)
      prepared.busy = false
    }
    for (i, value) in args.enumerated() {
      let code = value?.bind(to: statement, at: Int32(i + 1)) ?? sqlite3_bind_null(statement, Int32(i + 1))
      guard code == SQLITE_OK else { throw error(code, prepared.text) }
    }
    return try body()
  }

  private func step(_ prepared: Prepared) throws -> Bool {
    switch sqlite3_step(prepared.statement) {
    case SQLITE_ROW: return true
    case SQLITE_DONE: return false
    case let code: throw error(code, prepared.text)
    }
  }

  private func error(_ code: Int32, _ sql: String?) -> DatabaseError {
    DatabaseError(code: code, message: String(cString: sqlite3_errmsg(connection)), statement: sql.map(firstLine))
  }

  private func firstLine(_ sql: String) -> String {
    sql.split(whereSeparator: \.isNewline).first.map { $0.trimmingCharacters(in: .whitespaces) } ?? ""
  }

  // Tables

  func tables(_ sql: String) throws -> Tables { try tables(prepare(sql)) }

  func tables(_ prepared: Prepared) throws -> Tables {
    if let known = prepared.tables { return known }
    let names = try rootPages()
    var reads: Set<String> = []
    var writes: Set<String> = []
    // addr, opcode, p1, p2, p3, ...: the root page is p2 and the database p3, except for Clear.
    let program = try compile("EXPLAIN " + prepared.text)
    defer { sqlite3_finalize(program) }
    while true {
      let code = sqlite3_step(program)
      if code == SQLITE_DONE { break }
      guard code == SQLITE_ROW else { throw error(code, prepared.text) }
      let row = Row(statement: program)
      switch row.text(1) {
      case "OpenRead", "ReopenIdx": if row.long(4) == 0, let name = names[row.long(3)] { reads.insert(name) }
      case "OpenWrite": if row.long(4) == 0, let name = names[row.long(3)] { writes.insert(name) }
      case "Clear": if row.long(3) == 0, let name = names[row.long(2)] { writes.insert(name) }
      default: break
      }
    }
    let tables = Tables(reads: reads.subtracting(writes), writes: writes)
    prepared.tables = tables
    return tables
  }

  private func rootPages() throws -> [Int64: String] {
    if let roots { return roots }
    let pairs = try query("SELECT rootpage, tbl_name FROM sqlite_schema WHERE rootpage > 0") { ($0.long(0), $0.text(1)) }
    let names = Dictionary(pairs) { first, _ in first }
    roots = names
    return names
  }

  func schemaChanged() {
    roots = nil
    for prepared in prepared.values { prepared.tables = nil }
  }

  // Transactions

  var totalChanges: Int64 { sqlite3_total_changes64(connection) }

  func transaction<T>(_ begin: String, _ body: () throws -> T) throws -> T {
    try execute(begin)
    do {
      let result = try body()
      try execute("COMMIT")
      return result
    } catch {
      // A full disk may have rolled back already. A failed rollback must not hide what went wrong first.
      if sqlite3_get_autocommit(connection) == 0 { try? execute("ROLLBACK") }
      throw error
    }
  }

  /// Runs several statements, which take no parameters.
  func script(_ sql: String) throws {
    var failure: Error?
    sql.withCString { start in
      var rest: UnsafePointer<CChar>? = start
      while failure == nil, let here = rest, here.pointee != 0 {
        var statement: OpaquePointer?
        var code = sqlite3_prepare_v2(connection, here, -1, &statement, &rest)
        if code == SQLITE_OK, let statement {
          repeat { code = sqlite3_step(statement) } while code == SQLITE_ROW
          sqlite3_finalize(statement)
        }
        if code != SQLITE_OK && code != SQLITE_DONE { failure = error(code, String(cString: here)) }
      }
    }
    schemaChanged()
    if let failure { throw failure }
  }
}
