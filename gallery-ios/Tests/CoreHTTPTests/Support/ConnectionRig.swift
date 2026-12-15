@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Security
import Synchronization

/// A session, its connection and two local servers. Every host name is this machine (`Names`).
final class ConnectionRig: Sendable {
  final class Store: SessionStore {
    private let kept = Mutex(StoredSession())
    let onSave = Shared<@Sendable (StoredSession) throws -> Void>({ _ in })
    var value: StoredSession { kept.withLock { $0 } }
    func load() async throws -> StoredSession { value }

    func save(_ stored: StoredSession) async throws {
      try onSave.value(stored)
      kept.withLock { $0 = stored }
    }

    func destroySecret(_: SessionEnd) async throws { kept.withLock { $0.secret = nil } }
  }

  let alice = AccountKey(userId: .number(1), local: "a")
  let bob = AccountKey(userId: .number(2), local: "b")
  let server: LocalServer
  let other: LocalServer
  let names: Names
  let network = FakeNetwork()
  let foreground = LiveValue(false)
  let folder = Folder()
  let vault = MemoryVault()
  let store = Store()
  let sessions: SessionManager
  let headers = Shared<[CustomHeader]>([])
  let origins = Events()
  let redactor = Redactor()
  let log: FileLog
  let wire: Wire
  let connection: ServerConnection

  init(
    certificates: (any ClientIdentities)? = nil, anchors: [SecCertificate] = [], cookies: ProxyCookies? = nil,
    resolve: @escaping Resolve = { _ in [IPAddress("127.0.0.1")!] }, denied: @escaping LocalNetworkDenied = { _ in false },
    configure: @escaping @Sendable (URLSessionConfiguration) -> Void = { _ in }, timers: any Timers = SystemTimers(),
    hooks: [SessionEndHook] = [], headersFor: (@Sendable (ServerURL) -> [CustomHeader])? = nil
  ) async throws {
    server = try await LocalServer()
    other = try await LocalServer()
    let names = try await Names()
    self.names = names
    log = FileLog(folder: folder.url, redactor: redactor)
    sessions = try await SessionManager.restore(store, hooks: hooks) { _ in }
    wire = Wire(ClientIdentity(version: "1", deviceModel: "m"), log, certificates, network, anchors: .init(certificates: anchors)) {
      names.apply($0)
      configure($0)
    }
    connection = ServerConnection(
      sessions, wire, network, foreground: foreground, log: log, cookies: cookies, resolve: resolve, timers: timers,
      localNetworkDenied: denied, headers: { [headers] in headersFor?($0) ?? headers.value }, onServer: { [origins] _, key in origins.add(key) }
    )
    server.me("a-token", alice)
    server.set("/api/x", .json("{}"))
    other.set("/api/x", .json("{}"))
  }

  deinit {
    server.stop()
    other.stop()
  }

  /// `on` is the network the address was verified on.
  @discardableResult
  func signIn(_ account: AccountKey? = nil, _ endpoint: ServerURL? = nil, token: String = "a-token", on: String? = "home") async throws -> Session {
    let endpoint = endpoint ?? server.endpoint
    let verified = on.map { [endpoint.isHTTPS || endpoint.isLoopback ? endpoint.origin : "\(endpoint.origin) \($0)"] } ?? []
    let secret = SessionSecret(
      endpoint: endpoint.text, token: token, user: .init(name: "", email: ""), origins: [endpoint.origin], verified: verified
    )
    return try await sessions.signIn(account ?? alice, secret)
  }

  func get(_ path: String = "x", of session: Session? = nil) async -> String? { await call("GET", path, nil, of: session) }

  /// The kind of the error; nil when it worked.
  func call(_ method: String, _ path: String, _ body: String?, of session: Session? = nil) async -> String? {
    let session = session ?? sessions.active?.session ?? Session(account: alice, generation: -1)
    return await kind { try await connection.transport(session).execute(ApiRequest(method: method, path: [path], body: body.map { Data($0.utf8) })) }
  }

  /// What a server got to see that is secret.
  func secrets(at server: LocalServer) -> [String] {
    server.requests.flatMap { request in
      [
        request.cookie.contains("immich_access_token") ? "token on \(request.path)" : nil,
        request["X-Proxy"].map { _ in "header on \(request.path)" },
        request["Authorization"].map { _ in "password on \(request.path)" },
        request.text.contains("secretbody") ? "body on \(request.path)" : nil,
      ].compactMap(\.self)
    }
  }

  func endNow() {
    server.set("/api/users/me", .json(#"{"message":"Invalid user token"}"#, 401))
    server.set("/api/x", .json(#"{"message":"Invalid user token"}"#, 401))
  }
}

/// The system's timers, sooner: what reachability waits for (`Reachability.patience`, `probeTimeout`, `doubtAgain`) in tests
/// that would otherwise sit out the app's seconds.
struct SoonerTimers: Timers {
  let by: Double
  private let system = SystemTimers()
  init(_ by: Double) { self.by = by }
  var now: Double { system.now }
  func after(_ seconds: Double, _ action: @escaping @Sendable () -> Void) -> @Sendable () -> Void { system.after(seconds * by, action) }
}
