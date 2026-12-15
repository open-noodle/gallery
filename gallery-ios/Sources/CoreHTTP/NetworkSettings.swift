import CoreAPI
import Foundation
import Security
import Synchronization

/// What is kept across sign-outs: the server's address, headers, certificate, log level. And the addresses of the session's
/// server, which its end clears (`clearAddresses`).
struct StoredNetwork: Codable, Hashable, Sendable {
  var lastServer: String?
  /// By origin.
  var headersByOrigin: [String: [CustomHeader]] = [:]
  var certificate: ClientCertificate?
  var logLevel = LogLevel.info
  var addresses = StoredAddresses()

  /// Only what the user set for this server, or for it before it moved to https.
  func headers(for url: ServerURL) -> [CustomHeader] {
    headersByOrigin[url.origin] ?? headersByOrigin.first { ServerURL($0.key)?.isSecured(by: url) == true }?.value ?? []
  }

  func certificateIsFor(_ host: String, _ port: Int) -> Bool {
    guard let origin = certificate.flatMap({ ServerURL($0.origin) }) else { return false }
    return origin.host == host.lowercased() && (origin.port == port || (!origin.isHTTPS && origin.port == 80 && port == 443))
  }
}

extension StoredNetwork {
  /// What an older build saved lacks what came later.
  init(from decoder: any Decoder) throws {
    let keys = try decoder.container(keyedBy: CodingKeys.self)
    lastServer = try keys.decodeIfPresent(String.self, forKey: .lastServer)
    headersByOrigin = try keys.decodeIfPresent([String: [CustomHeader]].self, forKey: .headersByOrigin) ?? [:]
    certificate = try keys.decodeIfPresent(ClientCertificate.self, forKey: .certificate)
    logLevel = try keys.decodeIfPresent(LogLevel.self, forKey: .logLevel) ?? .info
    addresses = try keys.decodeIfPresent(StoredAddresses.self, forKey: .addresses) ?? StoredAddresses()
  }
}

extension StoredNetwork: CustomStringConvertible, CustomReflectable {
  var description: String { "StoredNetwork(…)" }
  var customMirror: Mirror { Mirror(self, children: []) }
}

public final class NetworkSettings: Sendable {
  private let item: SealedValue<StoredNetwork>
  private let current: LiveValue<StoredNetwork>
  private let access = Mutex(())
  static let name = "network"

  /// Fails only while the device is locked: starting empty then would lose what is there at the next change.
  public convenience init(_ vault: any SecretVault, onProblem: @escaping @Sendable (any Error) -> Void = { _ in }) throws {
    try self.init(SealedValue(vault, Self.name, onProblem: onProblem))
  }

  init(_ item: SealedValue<StoredNetwork>) throws {
    self.item = item
    current = LiveValue(try item.readOrLocked() ?? StoredNetwork())
  }

  var state: StoredNetwork { current.value }
  func observe(_ observer: @escaping @Sendable () -> Void) { current.observe(observer) }

  func update(_ change: (inout StoredNetwork) -> Void) throws {
    try access.withLock { _ in
      var next = current.value
      change(&next)
      try item.write(next)
      current.set(next)
    }
  }

  public var lastServer: String? { state.lastServer }
  public func remember(server: String) throws { try update { $0.lastServer = server } }
  public func headers(for url: ServerURL) -> [CustomHeader] { state.headers(for: url) }

  /// An empty list removes them.
  public func setHeaders(_ origin: String, _ headers: [CustomHeader]) throws {
    let kept = headers.filter(\.canBeSent)
    try update { $0.headersByOrigin[origin] = kept.isEmpty ? nil : kept }
  }
}

extension CustomHeader {
  /// One that cannot would end the request with its value in the error.
  var canBeSent: Bool {
    !name.isEmpty && name.utf8.allSatisfy { Self.token.contains($0) }
      && value.unicodeScalars.allSatisfy { ("\u{20}"..."\u{7E}").contains($0) || $0 == "\t" }
  }

  private static let token = Set("!#$%&'*+.^_`|~-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".utf8)
}

/// The certificate shown to the server it was chosen for.
public protocol ClientIdentities: Sendable {
  /// Nil for a server it was not chosen for, and when there is none.
  func identity(_ host: String, _ port: Int) -> SecIdentity?
}

/// One imported certificate, kept as its file and password: an identity made from them never enters the keychain by itself.
public final class ClientCertificates: ClientIdentities {
  private struct Imported: Codable {
    let pkcs12: Data
    let password: String
  }

  private struct Ready: @unchecked Sendable {  // SecIdentity never changes.
    let identity: SecIdentity
  }

  private let settings: NetworkSettings
  private let item: SealedValue<Imported>
  private let ready = Mutex<Ready?>(nil)
  static let name = "certificate"

  public init(_ vault: any SecretVault, _ settings: NetworkSettings, onProblem: @escaping @Sendable (any Error) -> Void = { _ in }) {
    item = SealedValue(vault, Self.name, onProblem: onProblem)
    self.settings = settings
  }

  public func identity(_ host: String, _ port: Int) -> SecIdentity? {
    ready.withLock { ready in
      // In the lock: while somebody waits for it another server's may be imported.
      guard settings.state.certificateIsFor(host, port) else { return nil }
      if ready == nil { ready = item.read().flatMap { Self.open($0.pkcs12, $0.password) } }
      return ready?.identity
    }
  }

  /// False when the file or its password is wrong.
  func importFile(_ origin: String, _ pkcs12: Data, _ password: String) throws -> Bool {
    guard let opened = Self.open(pkcs12, password) else { return false }
    var certificate: SecCertificate?
    SecIdentityCopyCertificate(opened.identity, &certificate)
    let name = certificate.flatMap { SecCertificateCopySubjectSummary($0) as String? } ?? ""
    // Nobody's until it is all there: the other server's must not be shown this one.
    try settings.update { $0.certificate = nil }
    try ready.withLock { ready in
      ready = nil
      try item.write(Imported(pkcs12: pkcs12, password: password))
      ready = opened
    }
    try settings.update { $0.certificate = ClientCertificate(name: name, origin: origin) }
    return true
  }

  func remove() throws {
    try settings.update { $0.certificate = nil }
    try ready.withLock { ready in
      ready = nil
      try item.delete()
    }
  }

  private static func open(_ pkcs12: Data, _ password: String) -> Ready? {
    var items: CFArray?
    let options = [kSecImportExportPassphrase: password, kSecImportToMemoryOnly: true] as [CFString: Any]
    guard SecPKCS12Import(pkcs12 as CFData, options as CFDictionary, &items) == errSecSuccess,
          let found = (items as? [[String: Any]])?.first?[kSecImportItemIdentity as String],
          CFGetTypeID(found as CFTypeRef) == SecIdentityGetTypeID() else { return nil }
    return Ready(identity: unsafeDowncast(found as AnyObject, to: SecIdentity.self))
  }
}

/// What screens change: headers and certificate, by server.
public final class DeviceConnectionSettings: ConnectionSettings {
  public let headers: LiveValue<[String: [CustomHeader]]>
  public let certificate: LiveValue<ClientCertificate?>
  private let settings: NetworkSettings
  private let certificates: ClientCertificates
  private let redactor: Redactor
  /// A connection made with the old certificate must not be used again.
  private let reconnect: @Sendable () -> Void

  public init(_ settings: NetworkSettings, _ certificates: ClientCertificates, _ redactor: Redactor, reconnect: @escaping @Sendable () -> Void) {
    self.settings = settings
    self.certificates = certificates
    self.redactor = redactor
    self.reconnect = reconnect
    headers = LiveValue(settings.state.headersByOrigin)
    certificate = LiveValue(settings.state.certificate)
    for header in settings.state.headersByOrigin.values.joined() { redactor.rememberHeader(header.name, header.value) }
    settings.observe { [weak self] in
      guard let self else { return }
      headers.set(self.settings.state.headersByOrigin)
      certificate.set(self.settings.state.certificate)
    }
  }

  public func originOf(_ address: String) -> String? { ServerAddress.parse(address)?.url.origin }

  public func setHeaders(_ origin: String, _ headers: [CustomHeader]) async throws {
    for header in headers { redactor.rememberHeader(header.name, header.value) }
    try settings.setHeaders(origin, headers)
  }

  public func importCertificate(_ origin: String, pkcs12: Data, password: String) async throws -> Bool {
    guard try certificates.importFile(origin, pkcs12, password) else { return false }
    reconnect()
    return true
  }

  public func removeCertificate() async throws {
    try certificates.remove()
    reconnect()
  }
}

/// The app's log with its level in the settings. `about` is the app and the device, on top of an export; what the system
/// reported (`reports`) follows the log in it.
public final class LogBook: LogSettings {
  public let level: LiveValue<LogLevel>
  private let log: FileLog
  private let settings: NetworkSettings
  private let about: @Sendable () -> [String]
  private let reports: SystemReports?

  public init(
    _ log: FileLog, _ settings: NetworkSettings, reports: SystemReports? = nil, about: @escaping @Sendable () -> [String] = { [] }
  ) {
    self.log = log
    self.settings = settings
    self.about = about
    self.reports = reports
    level = LiveValue(settings.state.logLevel)
    log.setLevel(settings.state.logLevel)
  }

  public func chooseLevel(_ level: LogLevel) async throws {
    setLevel(level)
    try settings.update { $0.logLevel = level }
  }

  public func setLevel(_ level: LogLevel) {
    log.setLevel(level)
    self.level.set(level)
  }

  public func write(_ level: LogLevel, _ tag: String, _ message: String, _ error: (any Error)?) { log.write(level, tag, message, error) }
  public func read(limit: Int) async -> [String] { await log.read(limit: limit) }
  public func export(about more: [String]) async -> Data {
    let own = await log.export(about: more + about())
    return await reports?.export(after: own) ?? own
  }

  public func clear() async {
    await log.clear()
    await reports?.clear()
  }
}
