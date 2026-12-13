@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation

/// Everything behind the sign-in screen, as the app wires it, over one device. A new one is the process starting again.
final class SignInRig: Sendable {
  /// What outlives the process.
  final class Device: Sendable {
    let folder = Folder()
    let vault = MemoryVault()
    let network = FakeNetwork()
    let clock = Shared(Date(timeIntervalSince1970: 1_000_000))
    var sessionFile: URL { folder.url.appendingPathComponent("session.json") }
  }

  let device: Device
  let redactor = Redactor()
  let log: FileLog
  let store: DeviceSessionStore
  let failures = Shared<[String]>([])
  let ended = Events()
  let sessions: SessionManager
  let settings: NetworkSettings
  let cookies: ProxyCookies
  let foreground = LiveValue(false)
  let connection: ServerConnection
  let facts: LiveServerFacts
  let signIn: ServerSignIn

  /// Every host name is this machine, with `names`.
  init(_ device: Device, demo: String = "http://127.0.0.1:1", names: Names? = nil, logoutTimeout: Double = 7) async throws {
    self.device = device
    log = FileLog(folder: device.folder.url.appendingPathComponent("log"), redactor: redactor)
    store = DeviceSessionStore(file: device.sessionFile, vault: device.vault, log: log)
    cookies = ProxyCookies(device.vault)
    sessions = try await SessionManager.restore(
      store, hooks: [SessionEndHook { [ended] in ended.add("\($0.local) \($1)") }, SessionEndHook { [cookies] _, _ in try cookies.clear() }]
    ) { [failures] error in failures.change { $0.append("\(error)") } }
    settings = try NetworkSettings(device.vault)
    let wire = Wire(ClientIdentity(version: "5.11.1", deviceModel: "test"), log, nil, device.network, anchors: .init()) { names?.apply($0) }
    let here: Resolve = { _ in [IPAddress("127.0.0.1")!] }
    let resolve = names == nil ? systemResolve : here
    connection = ServerConnection(
      sessions, wire, device.network, foreground: foreground, log: log, cookies: cookies, resolve: resolve,
      headers: { [settings] in settings.headers(for: $0) }, onServer: { [store] in try? store.link($0, $1) }
    )
    facts = LiveServerFacts(sessions, link: connection.link) { [connection] in connection.transport($0) }
    signIn = ServerSignIn(
      sessions, store, wire.another(), settings, device.network, redactor, cookies, resolve: resolve, demoServer: demo,
      now: { [clock = device.clock] in clock.value }, logoutTimeout: logoutTimeout
    )
  }

  func call(_ path: String...) async throws -> String {
    guard case let .active(session) = sessions.state.value else { throw AppError.unauthorized }
    return String(decoding: try await connection.transport(session).execute(ApiRequest(method: "GET", path: path)), as: UTF8.self)
  }

  var account: AccountKey? { if case let .active(session) = sessions.state.value { session.account } else { nil } }
  func logText() async -> String { String(decoding: await log.export(about: []), as: UTF8.self) }
}

/// What the three servers really answer (recorded with `gallery-android/tools/testserver.sh`).
func recorded(_ server: String, _ what: String) throws -> Data {
  var root = URL(fileURLWithPath: #filePath)
  for _ in 1...4 { root.deleteLastPathComponent() }
  return try Data(contentsOf: root.appendingPathComponent("gallery-android/core/rest/src/test/resources/servers/\(server)/\(what).json"))
}

extension LocalServer {
  /// A server whose accounts sign in with the password `password`, and where each token is one user's.
  func accounts(_ id: RemoteId, _ token: String, _ more: [String: Any] = [:]) {
    var answer: [String: Any] = [
      "accessToken": token, "userId": "\(id)", "userEmail": "u@test", "name": NSNull(), "isAdmin": false, "shouldChangePassword": false,
      "isOnboarded": true, "profileImagePath": NSNull(),
    ]
    answer.merge(more) { $1 }
    let login = String(decoding: (try? JSONSerialization.data(withJSONObject: answer)) ?? Data(), as: UTF8.self)
    self["/api/auth/login"] = { request in
      request.json["password"] as? String == "password" ? .json(login, 201) : .json(#"{"message":"Incorrect email or password"}"#, 401)
    }
    self["/api/users/me"] = { request in
      request.cookie.contains("immich_access_token=\(token)")
        ? .json(#"{"id":"\#(id)","email":"u@test","name":"U","isAdmin":false}"#) : .json(#"{"message":"Invalid user token"}"#, 401)
    }
    set("/api/auth/logout", .json(#"{"successful":true}"#))
  }

  func facts(_ server: String = "gallery-5.11.1") throws {
    for what in ["version", "features", "config"] { set("/api/server/\(what)", .json(String(decoding: try recorded(server, what), as: UTF8.self))) }
  }
}

func name(_ result: SignInResult) -> String {
  switch result {
  case .signedIn: "signedIn"
  case let .mustChangePassword(pending): "mustChangePassword \(pending.name)"
  case .cancelled: "cancelled"
  case let .sameServer(pending): "sameServer \(pending.address) \(pending.user)"
  case .notOurs: "notOurs"
  case let .failed(error): "failed \(kind(error) ?? "")"
  }
}

func name(_ result: FindResult) -> String {
  switch result {
  case let .found(server): "found \(server.address)"
  case let .redirects(from, to): "redirects \(from) \(to)"
  case let .failed(reason): "failed \(reason)"
  }
}

func name(_ start: OAuthStart) -> String {
  switch start {
  case let .ready(url): "ready \(url)"
  case .disabled: "disabled"
  case let .failed(error): "failed \(kind(error) ?? "")"
  }
}
