import CoreModel
import Foundation

/// A header the user wants on every request to the server, for a proxy in front of it.
public struct CustomHeader: Hashable, Codable, Sendable {
  public var name: String
  public var value: String
  public init(_ name: String, _ value: String) {
    self.name = name
    self.value = value
  }
}

/// Printing or dumping it does not show its value.
extension CustomHeader: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
  public var description: String { "CustomHeader(\(name))" }
  public var debugDescription: String { description }
  public var customMirror: Mirror { Mirror(self, children: ["name": name]) }
}

public struct ClientCertificate: Hashable, Codable, Sendable {
  public let name: String
  public let origin: String
  public init(name: String, origin: String) {
    self.name = name
    self.origin = origin
  }
}

/// How this device reaches servers. Survives sign-out and can be changed before sign-in. Headers and certificate belong to
/// one server each, by its origin (scheme, host and port), and are shown to no other.
public protocol ConnectionSettings: Sendable {
  /// Nil for what is no address.
  func originOf(_ address: String) -> String?

  /// By origin.
  var headers: LiveValue<[String: [CustomHeader]]> { get }
  func setHeaders(_ origin: String, _ headers: [CustomHeader]) async throws

  /// Nil when the user has chosen none.
  var certificate: LiveValue<ClientCertificate?> { get }

  /// A PKCS12 file. False when it, or its password, is wrong.
  func importCertificate(_ origin: String, pkcs12: Data, password: String) async throws -> Bool
  func removeCertificate() async throws
}

/// Whether the server answers. Being online without it is `unreachable` too (Android spec 4.12).
public enum ServerState: Sendable { case unknown, reachable, unreachable }

/// Which network a question is about.
public struct UnverifiedNetwork: Hashable, Sendable, CustomStringConvertible, CustomDebugStringConvertible {
  public let id: String
  public init(_ id: String) { self.id = id }
  public var description: String { "UnverifiedNetwork" }
  public var debugDescription: String { description }
}

/// The address behind the session, as screens may know it.
public struct ServerLink: Hashable, Sendable {
  public var address: String
  public var state: ServerState
  /// The device has no network at all.
  public var offline: Bool
  /// Something answers at the address, but not as this account's server. Nothing is sent to it.
  public var notThisServer: Bool
  /// The address is a plain http one on a private network, and this network is new. Nothing is sent before the user says yes,
  /// which counts for this network alone.
  public var unverifiedNetwork: UnverifiedNetwork?
  /// The server is on the local network and the user has not let this app use it.
  public var localNetworkDenied: Bool

  public init(
    address: String, state: ServerState = .unknown, offline: Bool = false, notThisServer: Bool = false,
    unverifiedNetwork: UnverifiedNetwork? = nil, localNetworkDenied: Bool = false
  ) {
    self.address = address
    self.state = state
    self.offline = offline
    self.notThisServer = notThisServer
    self.unverifiedNetwork = unverifiedNetwork
    self.localNetworkDenied = localNetworkDenied
  }

  public var isAvailable: Bool { state != .unreachable && !notThisServer && unverifiedNetwork == nil }
}

/// The session's server, as a screen may ask about it.
public protocol ServerLinks: Sendable {
  /// Nil while nobody is signed in.
  var link: LiveValue<ServerLink?> { get }

  /// The user says that the server is this account's on `shown`, the network the question was about. True when it agrees.
  func approveNetwork(_ session: Session, _ shown: UnverifiedNetwork) async -> Bool

  /// Asks the server now. True when it answers.
  func check() async -> Bool
}

/// The log, at the level the user chose.
public protocol LogSettings: AppLog {
  var level: LiveValue<LogLevel> { get }
  func chooseLevel(_ level: LogLevel) async throws
}

/// Small documents of the server's, kept across restarts, so that a start without it knows what it can do.
public protocol ServerCache: Sendable {
  func read(_ account: AccountKey, _ key: String) async throws -> String?
  func write(_ account: AccountKey, _ key: String, _ value: String) async throws
  func clear(_ account: AccountKey) async throws
}
