/// What remote tables, the journal, caches, jobs and album choices belong to. `local` is generated at the first sign-in of
/// this user, because servers expose no id of their own and a server's address changes with endpoint switching.
public struct AccountKey: Hashable, Codable, Sendable {
  public let userId: RemoteId
  public let local: String
  public init(userId: RemoteId, local: String) {
    self.userId = userId
    self.local = local
  }
}

/// One sign-in. `generation` only ever grows, across process restarts too.
public struct Session: Hashable, Codable, Sendable {
  public let account: AccountKey
  public let generation: Int64
  public init(account: AccountKey, generation: Int64) {
    self.account = account
    self.generation = generation
  }
}

public enum SessionState: Hashable, Codable, Sendable {
  case signedOut
  case active(Session)
  /// The server confirmed that the session is over. Backup stays on for this account and resumes at its next sign-in.
  case expired(AccountKey)
}
