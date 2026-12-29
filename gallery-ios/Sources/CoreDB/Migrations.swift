import CSQLite

/// Numbered scripts; `user_version` says which have run. A script that has shipped is never edited: add the next one.
///
/// They are Swift literals and not files, so no build can lack one.
struct Migrations: Sendable {
  let scripts: [String]
  var latest: Int { scripts.count }

  static let core = Migrations(scripts: [schema1, schema2, schema3, schema4, schema5, schema6, schema7, schema8, schema9, schema10])

  func run(_ sql: Sql, upTo target: Int? = nil) throws {
    let target = target ?? latest
    let from = Int(try sql.long("PRAGMA user_version"))
    if from > latest { throw NewerDatabaseError(found: from, known: latest) }
    guard from < target else { return }
    for version in from + 1...target {
      try sql.transaction("BEGIN EXCLUSIVE") {
        try sql.script(scripts[version - 1])
        try sql.script("PRAGMA user_version = \(version)")
      }
    }
    let broken = try sql.query("PRAGMA foreign_key_check") { $0.text(0) }
    guard broken.isEmpty else {
      throw DatabaseError(code: SQLITE_CONSTRAINT, message: "dangling references in \(broken)", statement: nil)
    }
  }
}

/// The app was downgraded. The caller decides: remote data can be dropped and synced again, choices about the device cannot.
public struct NewerDatabaseError: Error, Equatable {
  public let found: Int
  public let known: Int
}
