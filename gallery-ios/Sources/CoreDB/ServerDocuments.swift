import CoreModel

// Server config, features, version and the like, as the server sent them, by account. They outlive the remote tables.

extension Sql {
  public func serverDocument(_ key: String, of account: AccountKey) throws -> String? {
    try single(
      "SELECT c.value FROM server_cache c JOIN account a ON a.id = c.account WHERE a.user_id = ?1 AND a.local = ?2 AND c.key = ?3",
      account.userId, account.local, key
    ) { $0.text(0) }
  }

  /// The user's preferences as the server sent them.
  public func preferences(of user: RemoteId) throws -> String? { try single(preferencesStatement, user) { $0.text(0) } }
}

/// What `preferences` reads, for `CoreDatabase.observe`.
public let preferencesStatement = "SELECT value FROM user_metadata WHERE user_id = ?1 AND key = 'preferences'"

extension Transaction {
  public func setServerDocument(_ key: String, of account: AccountKey, to value: String, now: Int64) throws {
    try execute(
      "INSERT INTO server_cache VALUES (?1, ?2, ?3, ?4) "
        + "ON CONFLICT (account, key) DO UPDATE SET value = excluded.value, fetched_at = excluded.fetched_at",
      accountId(account), key, value, now
    )
  }

  public func clearServerDocuments(of account: AccountKey) throws {
    try execute(
      "DELETE FROM server_cache WHERE account = (SELECT id FROM account WHERE user_id = ?1 AND local = ?2)", account.userId,
      account.local
    )
  }

  /// What the server takes, lower case with the dot. Nil: it sent no list, and everything is accepted.
  public func setServerMediaTypes(_ extensions: Set<String>?, of account: AccountKey) throws {
    let id = try accountId(account)
    try execute("DELETE FROM server_media_type WHERE account = ?1", id)
    for one in extensions ?? [] { try execute("INSERT INTO server_media_type VALUES (?1, ?2)", id, one) }
  }
}
