import Foundation

/// The tables whose rows are on screen.
let assetTables: Set<String> = ["remote_asset", "device_asset"]

/// The writer inside `CoreDatabase.write`: statements, plus what they changed.
public final class Transaction {
  let sql: Sql
  private var touched: Set<String> = []
  private var retiled: Set<Int64>? = []
  private var pending: Set<String> = []
  private var before: Int64 = 0

  private static let maxRetiled = 500

  private var anyPatches: Bool?
  private var streamNow: Int64?

  init(_ sql: Sql) { self.sql = sql }

  /// What only reads, such as the questions of `Sql`'s extensions. A statement that writes is refused: nobody would hear of it.
  public func read<T>(_ body: (Sql) throws -> T) throws -> T {
    sql.refusesWrites = true
    defer { sql.refusesWrites = false }
    return try body(sql)
  }

  public func execute(_ statement: String, _ args: (any Bindable)?...) throws { try execute(statement, args) }

  public func query<T>(_ statement: String, _ args: (any Bindable)?..., row: (Row) throws -> T) throws -> [T] {
    try sql.query(noted(statement, rearranges: true), args, row)
  }

  public func single<T>(_ statement: String, _ args: (any Bindable)?..., row: (Row) throws -> T) throws -> T? {
    try sql.single(noted(statement, rearranges: true), args, row)
  }

  public func long(_ statement: String, _ args: (any Bindable)?...) throws -> Int64 {
    try sql.single(noted(statement, rearranges: true), args) { $0.long(0) } ?? 0
  }

  func execute(_ statement: String, _ args: [(any Bindable)?]) throws { try sql.execute(noted(statement, rearranges: true), args) }

  /// For a statement on an asset table whose caller also says, with `retile`, that it changes nothing but tiles.
  func run(_ statement: String, _ args: (any Bindable)?...) throws { try run(statement, args) }

  func run(_ statement: String, _ args: [(any Bindable)?]) throws { try sql.execute(noted(statement, rearranges: false), args) }

  /// The flags or the color of `row` changed, and nothing that decides whether or where it shows.
  func retile(_ row: Int64) {
    guard retiled != nil else { return }
    if retiled?.count ?? 0 < Self.maxRetiled { retiled?.insert(row) } else { retiled = nil }
  }

  /// Asset rows came, went or moved.
  func rearranged() { retiled = nil }

  /// Whether anything is patched at all (Patches.swift): usually nothing is, and then a line costs no more than it did.
  func hasPatches() throws -> Bool {
    if let anyPatches { return anyPatches }
    let any = try long("SELECT EXISTS (SELECT 1 FROM patch)") != 0
    anyPatches = any
    return any
  }

  func patchesChanged() { anyPatches = nil }

  /// The number of the stream that is written.
  func stream() throws -> Int64 {
    if let streamNow { return streamNow }
    let now = try long("SELECT stream FROM sync_state")
    streamNow = now
    return now
  }

  /// A statement that changed no row changed no table: an idle sync must not rebuild a timeline.
  private func noted(_ statement: String, rearranges: Bool) throws -> Sql.Prepared {
    let prepared = try sql.prepare(statement)
    let tables = try sql.tables(prepared)
    if rearranges, tables.writesAssets { retiled = nil }
    if tables.writes != pending {
      settle()
      if !tables.writes.isSubset(of: touched) {
        pending = tables.writes
        before = sql.totalChanges
      }
    }
    return prepared
  }

  private func settle() {
    if !pending.isEmpty, sql.totalChanges != before { touched.formUnion(pending) }
    pending = []
  }

  func changes() -> Changes {
    settle()
    return Changes(tables: touched, retiled: retiled)
  }
}
