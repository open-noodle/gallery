import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// A server that answered. What is written of it holds no secret: a proxy's user name and password stay in memory, and are
/// lost with it.
public struct FoundServer: Hashable, Codable, Sendable {
  let endpoint: String
  public let address: String
  public let isPlainHTTP: Bool
  public let facts: ServerFacts
  private let hasUserInfo: Bool
  /// With user name and password.
  var secretEndpoint: String?

  private enum CodingKeys: CodingKey { case endpoint, address, isPlainHTTP, facts, hasUserInfo }

  /// For screens and their tests. `ServerSignIn` makes the ones that work.
  public init(endpoint: String, address: String, isPlainHTTP: Bool, facts: ServerFacts) {
    self.endpoint = endpoint
    self.address = address
    self.isPlainHTTP = isPlainHTTP
    self.facts = facts
    hasUserInfo = false
  }

  init(_ url: ServerURL, facts: ServerFacts = ServerFacts()) {
    endpoint = url.clean.text
    address = url.forDisplay
    isPlainHTTP = !url.isHTTPS
    self.facts = facts
    hasUserInfo = url.clean != url
    secretEndpoint = url.text
  }

  /// Plain http that others on the network could read: not this device's own address, which nothing leaves (the warning once said so for
  /// 127.0.0.1).
  public var isExposed: Bool { isPlainHTTP && ServerURL(endpoint)?.isLoopback != true }

  /// It came back from saved state without the proxy's password; the address has to be typed again.
  public var isIncomplete: Bool { hasUserInfo && secretEndpoint == nil }
  var url: ServerURL? { ServerURL(secretEndpoint ?? endpoint) }
}

extension FoundServer: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
  public var description: String { "FoundServer(\(address))" }
  public var debugDescription: String { description }
  public var customMirror: Mirror { Mirror(self, children: ["address": address]) }
}

public enum FindResult: Sendable {
  case found(FoundServer)
  /// The address sends to `to`. Nothing was sent there.
  case redirects(from: String, to: String)
  case failed(Reason)

  public enum Reason: CaseIterable, Sendable { case invalidAddress, unreachable, handshake, notAServer, localNetwork }
}

public enum SignInResult: Sendable {
  case signedIn
  /// Signed in only as far as to change the password, which ends at sign-in again.
  case mustChangePassword(PendingPassword)
  /// The user stopped at the identity provider.
  case cancelled
  /// The user is known from another address, and only the user can say whether it is the same server.
  case sameServer(PendingAccount)
  /// An OAuth answer to something this app did not ask. Nothing happened.
  case notOurs
  case failed(AppError)
}

public struct PendingPassword: Sendable {
  let server: FoundServer
  let token: String
  public let name: String
  let place: String?

  public init(server: FoundServer, token: String, name: String) { self.init(server, token, name, nil) }

  init(_ server: FoundServer, _ token: String, _ name: String, _ place: String?) {
    self.server = server
    self.token = token
    self.name = name
    self.place = place
  }
}

extension PendingPassword: CustomStringConvertible, CustomReflectable {
  public var description: String { "PendingPassword(\(server))" }
  public var customMirror: Mirror { Mirror(self, children: ["server": server]) }
}

/// Signed in, and waiting to know whose data it is.
public struct PendingAccount: Sendable {
  public let address: String
  public let user: String
  let complete: @Sendable (_ sameServer: Bool) async throws -> SignInResult
  let forget: @Sendable () async -> Void

  /// For screens and their tests.
  public init(address: String, user: String) { self.init(address: address, user: user, complete: { _ in .signedIn }, forget: {}) }

  init(
    address: String, user: String, complete: @escaping @Sendable (Bool) async throws -> SignInResult, forget: @escaping @Sendable () async -> Void
  ) {
    self.address = address
    self.user = user
    self.complete = complete
    self.forget = forget
  }
}

public enum OAuthStart: Sendable {
  /// The page to open. The rest of the attempt is kept until it ends.
  case ready(String)
  case disabled
  case failed(AppError)
}

/// Getting a session, and giving it back. Nothing here touches the session there is until a new one is complete. Throws only
/// when the caller is cancelled.
public protocol SignIn: Sendable {
  var session: any SessionPort { get }

  /// Where the last sign-in went, to start from.
  var lastServer: String? { get }
  func isAddress(_ text: String) -> Bool

  /// Which network this is, as far as it can be told: a warning counts for one.
  var place: String { get }

  /// The address would carry the proxy's password or custom headers without encryption.
  func exposesSecrets(_ text: String) -> Bool
  func find(_ text: String) async throws -> FindResult

  /// Waits, after `find` said the local network is not allowed, until the user allows it. False when that will not be known.
  func localNetworkOpened(_ text: String) async -> Bool

  /// Reads again what could not be read.
  func refresh(_ server: FoundServer) async throws -> FoundServer
  func findDemo() async throws -> FindResult
  func withPassword(_ server: FoundServer, _ email: String, _ password: String) async throws -> SignInResult
  func withDemo(_ server: FoundServer) async throws -> SignInResult
  func startOAuth(_ server: FoundServer) async throws -> OAuthStart

  /// `callback` is the whole URL the browser came back with. An attempt ends with whatever signs in or out, and its answer, if
  /// one still comes, is nobody's.
  func finishOAuth(_ callback: String) async throws -> SignInResult
  func cancelOAuth()
  func answerSameServer(_ pending: PendingAccount, _ same: Bool) async throws -> SignInResult

  /// Gives it up; nobody is signed in.
  func forget(_ pending: PendingAccount) async

  /// Nil when it worked.
  func changePassword(_ pending: PendingPassword, current: String, new: String) async throws -> AppError?

  /// Gives it up without changing anything.
  func forget(_ pending: PendingPassword) async

  /// Works without the server; the server is told if it can be. False when the token could not be removed from this device.
  func signOut() async -> Bool
}

extension SignIn {
  public var place: String { "" }
  public func localNetworkOpened(_: String) async -> Bool { false }
}

public enum SignInAddress {
  /// `address` as it may be shown and saved, by the parser that decides where it goes. Empty for what is no address (yet).
  public static func withoutPassword(_ address: String) -> String {
    guard let url = ServerAddress.parse(address)?.url else { return "" }
    // "name:1234#word@host": the parser saw a port, and it may be a password with a "#", "/" or "?" in it.
    if url.clean == url, address.contains("@"), address.contains(/^\s*([A-Za-z]+:\/\/)?[^\/?#@]*:\d/) { return "" }
    if url.clean == url, !address.contains(where: { "?#".contains($0) }) { return address }
    let text = url.clean.text
    return text.hasSuffix("/") ? String(text.dropLast()) : text
  }

  public static let demo = "https://demo.opennoodle.de"

  /// What every identity provider has registered (`specs/2026-07-13-oauth-mobile-callback-dual-scheme.md`). The app registers
  /// no scheme: the system's sign-in sheet hands the redirect to the app that opened it, and to no other.
  public static let callbackScheme = "app.immich"
  public static let callback = "\(callbackScheme):///oauth-callback"
}
