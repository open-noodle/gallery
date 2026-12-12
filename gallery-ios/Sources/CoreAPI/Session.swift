import CoreModel
import Foundation

public protocol SessionPort: Sendable {
  var state: LiveValue<SessionState> { get }

  /// When `secret` cannot be kept, or the caller is cancelled, nobody is signed in.
  @discardableResult
  func signIn(_ account: AccountKey, _ secret: SessionSecret) async throws -> Session

  /// Returns when the session's work has ended and every `SessionEndHook` has run. Fails when the token can neither be
  /// removed nor destroyed; then the session goes on, rather than come back by itself at the next start.
  func signOut() async throws

  /// The server answered 401 to a request of `session`. Does nothing unless `session` is the current one and the answer came
  /// from a host already verified as this account's server: another machine at the local address proves nothing.
  func onUnauthorized(_ session: Session, fromVerifiedServer: Bool) async

  /// Runs `work` as part of `session` and hands its result to `commit`, which never starts once the session is over and
  /// always finishes before sign-out wipes anything. What `work` sends goes through the server client, which sends nothing to
  /// an address that has not answered as this account's server (`GET /users/me`) since it became the address.
  @discardableResult
  func run<T: Sendable>(
    _ session: Session, work: @escaping @Sendable () async throws -> T, commit: @escaping @Sendable (T) async throws -> Void
  ) async throws -> Outcome
}

public enum Outcome: Sendable { case committed, dropped }

public enum SessionEnd: String, Codable, CaseIterable, Sendable { case signedOut, expired, replaced }

/// What a session's end may clear (Android spec 4.4, rule 9). What the user chose is not in it, whoever signs in next.
public enum AccountData: CaseIterable, Sendable {
  case token, cookies, remoteTables, pin, widgetCredentials, endpointSwitching, backupSwitch, caches
  /// Belong to the account and wait for it.
  case albumChoices, deviceAlbumLinks, journal
  /// Belong to the device.
  case hashes, serverAddress, headers, certificate
}

extension SessionEnd {
  /// A `SessionEndHook` clears only what this says. After a 401 backup stays on, for the same account to resume.
  public var clears: Set<AccountData> {
    let always: Set<AccountData> = [.token, .cookies, .remoteTables, .pin, .widgetCredentials, .caches]
    return self == .expired ? always : always.union([.endpointSwitching, .backupSwitch])
  }
}

/// Clears one thing that belongs to `account` after its work has stopped, if the reason clears it. May run again for the same
/// end.
public struct SessionEndHook: Sendable {
  public let onEnd: @Sendable (_ account: AccountKey, _ reason: SessionEnd) async throws -> Void
  public init(_ onEnd: @escaping @Sendable (AccountKey, SessionEnd) async throws -> Void) { self.onEnd = onEnd }
}

/// What a session needs to talk to its server. `endpoint` ends in `/api` and may hold the user name and password of a proxy.
/// `origins` are the servers the user confirmed as this account's; nothing else ever becomes its address. `verified` says
/// where one of them answered as this account's server, oldest first: an origin alone for https, with the network for plain
/// http.
public struct SessionSecret: Hashable, Codable, Sendable {
  public var endpoint: String
  public var token: String
  public var user: SignedInUser
  public var origins: Set<String>
  public var verified: [String]

  public init(endpoint: String, token: String, user: SignedInUser, origins: Set<String> = [], verified: [String] = []) {
    self.endpoint = endpoint
    self.token = token
    self.user = user
    self.origins = origins
    self.verified = verified
  }
}

/// Printing or dumping it, or something that holds it, shows nothing.
extension SessionSecret: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
  public var description: String { "SessionSecret(…)" }
  public var debugDescription: String { description }
  public var customMirror: Mirror { Mirror(self, children: []) }
}

public struct SignedInUser: Hashable, Codable, Sendable {
  public let name: String
  public let email: String
  public let isAdmin: Bool
  public init(name: String, email: String, isAdmin: Bool = false) {
    self.name = name
    self.email = email
    self.isAdmin = isAdmin
  }
}

/// Remembers the session across process death. A `load` that cannot read the secret leaves it out; it fails while the device
/// has not been unlocked since it started, which says nothing about the session.
public protocol SessionStore: Sendable {
  func load() async throws -> StoredSession

  /// A session without a secret has none on the device either, before anything else is written.
  func save(_ stored: StoredSession) async throws

  /// Works where `save` does not, such as on a full disk. The next `load` knows that the session ended, and why.
  func destroySecret(_ reason: SessionEnd) async throws
}

/// `lastGeneration` outlives the session, so a generation is never handed out twice. `unfinished` is a session whose hooks
/// have not all run; the process may have died between them.
public struct StoredSession: Hashable, Sendable {
  public var state: SessionState
  public var lastGeneration: Int64
  public var unfinished: UnfinishedEnd?
  /// Nil unless the session is active.
  public var secret: SessionSecret?

  public init(
    _ state: SessionState = .signedOut, lastGeneration: Int64 = 0, unfinished: UnfinishedEnd? = nil, secret: SessionSecret? = nil
  ) {
    self.state = state
    self.lastGeneration = lastGeneration
    self.unfinished = unfinished
    self.secret = secret
  }
}

public struct UnfinishedEnd: Hashable, Codable, Sendable {
  public let account: AccountKey
  public let reason: SessionEnd
  public init(_ account: AccountKey, _ reason: SessionEnd) {
    self.account = account
    self.reason = reason
  }
}
