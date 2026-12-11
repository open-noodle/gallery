import CoreAPI
import CoreModel
import CryptoKit
import Foundation
import Synchronization

/// The session in a file and a keychain item. Who is signed in is readable without the item, so that a session whose secret is
/// lost can still be ended in order. The item names the session it belongs to, so that it can never be taken for another's,
/// and ends by being replaced, in one step, with the note of why.
public final class DeviceSessionStore: SessionStore {
  /// `servers` are the addresses of one server, each confirmed by the user, as hashes: the file is not secret.
  private struct KnownAccount: Codable {
    let userId: RemoteId
    let local: String
    var servers: Set<String>
    var lastUsed = 0
  }

  private struct Content: Codable {
    var state = SessionState.signedOut
    var lastGeneration: Int64 = 0
    var unfinished: UnfinishedEnd?
    /// Outlives the sign-out, so the same user of the same server gets the same account back.
    var known: [KnownAccount] = []
  }

  private enum Kept: Codable {
    case secret(Session, SessionSecret)
    case ended(SessionEnd, generation: Int64)
  }

  private let file: URL
  private let vault: any SecretVault
  private let log: any AppLog
  private let now: @Sendable () -> Date
  private let access = Mutex(())
  static let item = "session"

  public init(file: URL, vault: any SecretVault, log: any AppLog, now: @escaping @Sendable () -> Date = { Date() }) {
    self.file = file
    self.vault = vault
    self.log = log
    self.now = now
  }

  public func load() async throws -> StoredSession {
    try access.withLock { _ in
      let content = try read()
      let session: Session?, account: AccountKey?
      switch content.state {
      case let .active(active): (session, account) = (active, active.account)
      case let .expired(expired): (session, account) = (nil, expired)
      case .signedOut: (session, account) = (nil, nil)
      }
      let (kept, exists) = try open()
      var secret: SessionSecret?, ended: SessionEnd?
      switch kept {
      case let .secret(owner, found): if owner == session { secret = found }
      case let .ended(reason, generation): if generation == content.lastGeneration { ended = reason }
      case nil: break
      }
      // Nobody's, or of a session that is not the one in the file.
      if case .secret = kept, secret == nil { try? vault.delete(Self.item) }
      let reason: SessionEnd? = if account == nil { nil }
        else if let ended { ended }
        else if session == nil || secret != nil { nil }
        // Missing is signed out: only an item that fails, like a 401, lets backup wait for the account.
        else { exists ? .expired : .signedOut }
      guard let account, let reason else {
        return StoredSession(content.state, lastGeneration: content.lastGeneration, unfinished: content.unfinished, secret: secret)
      }
      let state: SessionState = reason == .expired ? .expired(account) : .signedOut
      return StoredSession(state, lastGeneration: content.lastGeneration, unfinished: UnfinishedEnd(account, reason))
    }
  }

  public func save(_ stored: StoredSession) async throws {
    try access.withLock { _ in
      if let secret = stored.secret, case let .active(session) = stored.state {
        try write(.secret(session, secret))
      } else {
        try removeSecret(stored.unfinished?.reason ?? .signedOut)
      }
      var content = try read()
      content.state = stored.state
      content.lastGeneration = stored.lastGeneration
      content.unfinished = stored.unfinished
      try write(content)
      // The state says so itself now.
      if stored.secret == nil { try? vault.delete(Self.item) }
    }
  }

  public func destroySecret(_ reason: SessionEnd) async throws { try access.withLock { _ in try destroy(reason) } }

  /// What is known of a user at a server.
  public struct Lookup: Sendable {
    /// The user's account on that server.
    public let account: AccountKey?
    /// Otherwise the one the user last had, on whatever server: the same at another address, or another one.
    public let last: AccountKey?
  }

  /// A server has no id of its own, so it is known by the addresses the user confirmed for it. `before` are the same address
  /// from when it had no https. An exact address decides before those, and an address belongs to one account only.
  public func lookUp(_ userId: RemoteId, server: String?, before: [String]) throws -> Lookup {
    try access.withLock { _ in
      let mine = try read().known.filter { $0.userId == userId }
      let exact = server.flatMap { server in mine.first { $0.servers.contains(Self.hash(server)) } }
      let found = exact ?? mine.first { account in before.contains { account.servers.contains(Self.hash($0)) } }
      let last = mine.max { $0.lastUsed < $1.lastUsed }
      return Lookup(
        account: found.map { AccountKey(userId: userId, local: $0.local) }, last: last.map { AccountKey(userId: userId, local: $0.local) }
      )
    }
  }

  /// The first sign-in of the user on a server that is none of those known.
  public func newAccount(_ userId: RemoteId) -> AccountKey { AccountKey(userId: userId, local: UUID().uuidString) }

  /// The user, or a server's own move to https, made `server` an address of `account`, and of no other.
  public func link(_ account: AccountKey, _ server: String) throws {
    try access.withLock { _ in
      var content = try read()
      let key = Self.hash(server)
      var linked = content.known.first { $0.userId == account.userId && $0.local == account.local }
        ?? KnownAccount(userId: account.userId, local: account.local, servers: [])
      linked.servers.insert(key)
      linked.lastUsed = (content.known.map(\.lastUsed).max() ?? 0) + 1
      content.known = content.known.filter { $0.local != account.local }.map { other in
        guard other.userId == account.userId else { return other }
        var other = other
        other.servers.remove(key)
        return other
      } + [linked]
      try write(content)
    }
  }

  private static func hash(_ text: String) -> String {
    SHA256.hash(data: Data(text.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
  }

  private func open() throws -> (Kept?, exists: Bool) {
    do {
      guard let data = try vault.read(Self.item) else { return (nil, false) }
      guard let kept = try? JSONDecoder().decode(Kept.self, from: data) else {
        log.error("session", "the secret cannot be read")
        return (nil, true)
      }
      return (kept, true)
    } catch VaultError.locked {
      throw VaultError.locked
    } catch {
      log.error("session", "reading the secret failed: \(error)")
      return (nil, true)
    }
  }

  private func removeSecret(_ reason: SessionEnd) throws {
    let isReadable: Bool
    do {
      guard try vault.read(Self.item) != nil else { return }
      isReadable = true
    } catch {
      isReadable = false
    }
    do {
      try destroy(reason)
    } catch {
      // One that cannot even be read keeps no session alive: the file says that it ended, and the next start removes it.
      if isReadable { throw error }
    }
  }

  private func write(_ kept: Kept) throws { try vault.write(Self.item, JSONEncoder().encode(kept)) }

  /// The note replaces the secret. A process that dies, or a disk that is full, still leaves the one or the other.
  private func destroy(_ reason: SessionEnd) throws {
    do {
      try write(.ended(reason, generation: read().lastGeneration))
    } catch {
      try vault.delete(Self.item)
    }
  }

  private func read() throws -> Content {
    guard FileManager.default.fileExists(atPath: file.path) else { return Content() }
    let data = try Data(contentsOf: file)
    do {
      return try JSONDecoder().decode(Content.self, from: data)
    } catch {
      log.error("session", "the session file is unreadable")
      // The last generation is lost with it. The clock is far above any that was handed out.
      return Content(lastGeneration: Int64(now().timeIntervalSince1970 * 1000))
    }
  }

  private func write(_ content: Content) throws {
    try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
    try JSONEncoder().encode(content).write(to: file, options: storageOptions)
  }
}
