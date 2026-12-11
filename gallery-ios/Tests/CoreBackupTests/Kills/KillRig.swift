import BackupKillHarness
import CoreModel
import CryptoKit
import Foundation
import Synchronization
import Testing

// G1: the backup is killed for real. The engine runs in a process of its own (`Harness/BackupKillHarness`), which sends
// itself SIGKILL at a named point, or is killed by this process when the server has answered and before the answer reaches it.
// Then it starts again, as the app does, until everything is backed up, and what the server has is held against the phone.

/// Where the kill tests get their server: `fake` (default) is `Cloud` in this process, with the harness writing what it lists as
/// a sync would; `gallery` and `immich` are the servers of `gallery-android/tools/testserver.sh`, at the port offset in
/// `GNA_TESTSERVERS`, behind a proxy of this process, with the app's own sync.
enum KillSettings {
  static let environment = ProcessInfo.processInfo.environment
  /// "seeded", "random" or "both". Unset: the kill tests do not run (`swift test` stays quick).
  static let which = environment["GALLERY_KILLS"] ?? ""
  static let server = environment["GALLERY_KILL_SERVER"] ?? "fake"
  /// Random runs: how many seeds are drawn now.
  static let runs = environment["GALLERY_KILL_RUNS"].flatMap { Int($0) } ?? 20
  /// Or the seeds to run again, instead: "17,4242".
  static let seeds = environment["GALLERY_KILL_SEEDS"] ?? ""
  /// Lives at once, each with its own user and phone.
  static let parallel = environment["GALLERY_KILL_PARALLEL"].flatMap { Int($0) } ?? 3
  static let offset = environment["GNA_TESTSERVERS"].flatMap { Int($0) }

  static var seeded: Bool { which == "seeded" || which == "both" }
  static var random: Bool { which == "random" || which == "both" }

  static var harness: URL {
    if let path = environment["GALLERY_KILL_HARNESS"] { return URL(fileURLWithPath: path) }
    for bundle in Bundle.allBundles where bundle.bundlePath.hasSuffix(".xctest") {
      let candidate = bundle.bundleURL.deletingLastPathComponent().appendingPathComponent("BackupKillHarness")
      if FileManager.default.isExecutableFile(atPath: candidate.path) { return candidate }
    }
    return GraphRoot.url.appendingPathComponent(".build/debug/BackupKillHarness")
  }
}

enum GraphRoot {
  static let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    .deletingLastPathComponent()
}

/// A request the server answered, by the name of its kind: ids are left out.
func serverPoint(_ method: String, _ path: String) -> String? {
  guard path.hasPrefix("/api/assets") || path == "/api/stacks" || path.hasPrefix("/api/sync/") else { return nil }
  let parts = path.split(separator: "/").map { part in
    part.count >= 8 && part.allSatisfy({ $0.isHexDigit || $0 == "-" }) || Int(part) != nil ? ":id" : String(part)
  }
  return "server \(method) /" + parts.joined(separator: "/")
}

/// What the server has of one user's assets.
struct ServerAsset: Sendable, Hashable {
  let id: String
  let sha1: String
  let visibility: String
  let video: String?
}

/// Counts the server's answers and, at the chosen one, kills the process that asked before it hears it.
final class ServerFate: Sendable {
  private struct State {
    var counts: [String: Int] = [:]
    var target: (point: String, nth: Int)?
    var pid: pid_t?
    var killed: String?
    var timeline: [String] = []
  }

  private let state = Mutex(State())

  func aim(_ point: String?, _ nth: Int) {
    state.withLock { state in
      state.counts = [:]
      state.target = point.map { ($0, nth) }
      state.killed = nil
      state.timeline = []
    }
  }

  func running(_ pid: pid_t?) { state.withLock { $0.pid = pid } }
  var killed: String? { state.withLock { $0.killed } }
  var points: [String] { state.withLock { $0.timeline } }

  /// True when the answer must not reach the process: it was killed.
  func answered(_ method: String, _ path: String) -> Bool {
    guard let point = serverPoint(method, path) else { return false }
    return state.withLock { state in
      state.counts[point, default: 0] += 1
      state.timeline.append(point)
      guard let target = state.target, target.point == point, target.nth == state.counts[point], let pid = state.pid else { return false }
      state.killed = "\(point) #\(target.nth)"
      kill(pid, SIGKILL)
      return true
    }
  }
}

/// One fate per user, so that runs side by side do not kill each other's process.
final class Fates: Sendable {
  private let all = Mutex<[String: ServerFate]>([:])

  func of(_ user: KillUser) -> ServerFate {
    all.withLock { all in
      if let fate = all[user.token] { return fate }
      let fate = ServerFate()
      all[user.token] = fate
      return fate
    }
  }

  /// The token is the cookie's, as the app sends it.
  func answered(_ request: Received) -> Bool {
    guard let at = request.cookie.range(of: "immich_access_token=") else { return false }
    let token = String(request.cookie[at.upperBound...].prefix { $0 != ";" })
    guard let fate = all.withLock({ $0[token] }) else { return false }
    return fate.answered(request.method, request.path)
  }
}

protocol KillBackend: Sendable {
  /// Without "/api": what the harness talks to.
  var address: String { get }
  /// The harness's sync: "listed" or "real".
  var sync: String { get }
  var fates: Fates { get }
  /// A user of its own for each run.
  func newUser() async throws -> KillUser
  /// As another client of the user uploads it.
  func upload(_ user: KillUser, _ content: Data, name: String) async throws
  func assets(_ user: KillUser) async throws -> [ServerAsset]
  /// How often each checksum was created on the server by what went through here.
  func created(_ user: KillUser) -> [String: Int]
  /// How often its bytes were sent whole and answered, created or not.
  func sent(_ user: KillUser) -> [String: Int]
  func stop()
}

struct KillUser: Sendable {
  let id: String
  let token: String
  /// The name the fake server knows the user by.
  let name: String
}

// MARK: The fake server

final class FakeKillBackend: KillBackend {
  let cloud: Cloud
  let fates = Fates()
  private let users = Mutex(0)

  init() async throws {
    cloud = try await Cloud()
    let cloud = cloud, fates = fates
    cloud.after.value = { request, reply in fates.answered(request) ? Reply(hangsUp: true) : reply }
    cloud.server["/api/kill-test/assets"] = { request in
      guard let at = request.cookie.range(of: "immich_access_token=") else { return .json("[]", 401) }
      let parts = request.cookie[at.upperBound...].prefix { $0 != ";" }.split(separator: "-")
      guard parts.count == 3 else { return .json("[]", 401) }
      let owner = String(parts[1])
      let listed: [[String: Any]] = cloud.of(owner).map { asset in
        [
          "id": "\(asset.id)", "ownerId": "\(Cloud.id(owner))", "checksum": asset.sha1.base64EncodedString(), "name": asset.name,
          "visibility": asset.visibility, "isTrashed": asset.isTrashed,
          "livePhotoVideoId": asset.video.map { "\($0)" as Any } ?? NSNull(), "stackId": asset.stack.map { "\($0)" as Any } ?? NSNull(),
        ]
      }
      let data = (try? JSONSerialization.data(withJSONObject: listed)) ?? Data("[]".utf8)
      return .json(String(decoding: data, as: UTF8.self))
    }
  }

  var address: String { cloud.server.base }
  var sync: String { "listed" }

  func newUser() async throws -> KillUser {
    let number = users.withLock { users in
      users += 1
      return users
    }
    // Letters only: the fake server's tokens are "token-<name>-<n>".
    let name = "user" + String(String(number).compactMap { $0.wholeNumberValue.flatMap { UnicodeScalar(97 + $0).map(Character.init) } })
    return KillUser(id: "\(Cloud.id(name))", token: Cloud.token(name, 1), name: name)
  }

  func upload(_ user: KillUser, _ content: Data, name: String) async throws {
    cloud.change { state in
      state.next += 1
      let asset = Cloud.Asset(id: .number(state.next), owner: user.name, sha1: CoreBackupTests.sha1(content), name: name, fields: [:])
      state.assets[asset.id] = asset
      state.order.append(asset.id)
    }
  }

  func assets(_ user: KillUser) async throws -> [ServerAsset] {
    cloud.of(user.name).map { ServerAsset(id: "\($0.id)", sha1: hex($0.sha1), visibility: $0.visibility, video: $0.video.map { "\($0)" }) }
  }

  func created(_ user: KillUser) -> [String: Int] {
    let mine = Set(cloud.of(user.name).map { hex($0.sha1) })
    var created: [String: Int] = [:]
    for case let .uploaded(sha1, true, _) in cloud.events where mine.contains(sha1) { created[sha1, default: 0] += 1 }
    return created
  }

  func sent(_ user: KillUser) -> [String: Int] {
    let mine = Set(cloud.of(user.name).map { hex($0.sha1) })
    var sent: [String: Int] = [:]
    for case let .uploaded(sha1, _, _) in cloud.events where mine.contains(sha1) { sent[sha1, default: 0] += 1 }
    return sent
  }

  func stop() { cloud.stop() }
}

// MARK: A real server

/// A server of `testserver.sh`, behind a proxy of this process, which counts what it created and kills on its answers.
final class RealKillBackend: KillBackend {
  let target: String
  let proxy: LocalServer
  let fates = Fates()
  private let made = Shared<[String: [String: Int]]>([:])
  private let whole = Shared<[String: [String: Int]]>([:])
  private let session: URLSession

  init(port: Int) async throws {
    target = "http://127.0.0.1:\(port)"
    proxy = try await LocalServer()
    let configuration = URLSessionConfiguration.ephemeral
    configuration.httpCookieStorage = nil
    configuration.httpShouldSetCookies = false
    configuration.urlCache = nil
    configuration.timeoutIntervalForRequest = 120
    session = URLSession(configuration: configuration)
    let target = target, session = session, fates = fates, made = made, whole = whole
    proxy["*"] = { request in
      guard let url = URL(string: target + request.target) else { return Reply(hangsUp: true) }
      var forward = URLRequest(url: url)
      forward.httpMethod = request.method
      for (name, value) in request.headers where !["host", "content-length", "connection", "accept-encoding"].contains(name.lowercased()) {
        forward.addValue(value, forHTTPHeaderField: name)
      }
      if !request.body.isEmpty { forward.httpBody = request.body }
      guard let (data, response) = try? await session.data(for: forward), let http = response as? HTTPURLResponse else {
        return Reply(hangsUp: true)
      }
      if request.method == "POST", request.path == "/api/assets", http.statusCode < 300, let form = Form(request) {
        let token = String(request.cookie.components(separatedBy: "immich_access_token=").last?.prefix { $0 != ";" } ?? "")
        let sha1 = hex(CoreBackupTests.sha1(form.file))
        whole.change { $0[token, default: [:]][sha1, default: 0] += 1 }
        if http.statusCode == 201 { made.change { $0[token, default: [:]][sha1, default: 0] += 1 } }
      }
      if fates.answered(request) { return Reply(hangsUp: true) }
      var headers: [(String, String)] = []
      for (name, value) in http.allHeaderFields {
        let name = "\(name)"
        if ["content-length", "transfer-encoding", "connection", "content-encoding", "keep-alive"].contains(name.lowercased()) { continue }
        headers.append((name, "\(value)"))
      }
      return Reply(code: http.statusCode, headers: headers, body: data)
    }
  }

  var address: String { proxy.base }
  var sync: String { "real" }

  struct Refused: Error { let text: String }

  private func call(_ method: String, _ path: String, token: String = "", _ body: [String: Any]? = nil) async throws -> Any? {
    var request = URLRequest(url: URL(string: target + "/api" + path)!)
    request.httpMethod = method
    if !token.isEmpty { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
    if let body {
      request.httpBody = try JSONSerialization.data(withJSONObject: body)
      request.setValue("application/json", forHTTPHeaderField: "Content-Type")
    }
    let (data, response) = try await session.data(for: request)
    let code = (response as? HTTPURLResponse)?.statusCode ?? 0
    guard (200..<300).contains(code) else { throw Refused(text: "\(method) \(path) \(code) \(String(decoding: data, as: UTF8.self))") }
    return try? JSONSerialization.jsonObject(with: data)
  }

  private func login(_ email: String) async throws -> (token: String, id: String) {
    let answer = try await call("POST", "/auth/login", ["email": email, "password": "password"]) as? [String: Any] ?? [:]
    return (answer["accessToken"] as? String ?? "", answer["userId"] as? String ?? "")
  }

  func newUser() async throws -> KillUser {
    let admin = try await login("alice@test.local")
    let email = "kill-\(UUID().uuidString.lowercased())@test.local"
    _ = try await call(
      "POST", "/admin/users", token: admin.token,
      ["email": email, "password": "password", "name": "K", "shouldChangePassword": false])
    let user = try await login(email)
    return KillUser(id: user.id, token: user.token, name: email)
  }

  func upload(_ user: KillUser, _ content: Data, name: String) async throws {
    let boundary = "kill-\(UUID().uuidString)"
    var body = Data()
    let time = "2001-01-01T00:00:00.000Z"
    for (field, value) in [
      ("deviceAssetId", UUID().uuidString), ("deviceId", "another client"), ("fileCreatedAt", time), ("fileModifiedAt", time),
    ] {
      body += Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(field)\"\r\n\r\n\(value)\r\n".utf8)
    }
    body += Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"assetData\"; filename=\"\(name)\"\r\n".utf8)
    body += Data("Content-Type: application/octet-stream\r\n\r\n".utf8) + content + Data("\r\n--\(boundary)--\r\n".utf8)
    var request = URLRequest(url: URL(string: target + "/api/assets")!)
    request.httpMethod = "POST"
    request.setValue("Bearer \(user.token)", forHTTPHeaderField: "Authorization")
    request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
    request.httpBody = body
    let (data, response) = try await session.data(for: request)
    guard (response as? HTTPURLResponse)?.statusCode == 201 else { throw Refused(text: String(decoding: data, as: UTF8.self)) }
  }

  /// Timeline, archive and hidden (the videos of Live Photos), trashed ones too.
  func assets(_ user: KillUser) async throws -> [ServerAsset] {
    var all: [ServerAsset] = []
    for visibility in ["timeline", "archive", "hidden"] {
      var page: Int? = 1
      while let number = page {
        let answer = try await call(
          "POST", "/search/metadata", token: user.token,
          ["page": number, "size": 1000, "visibility": visibility, "withDeleted": true]) as? [String: Any]
        let assets = answer?["assets"] as? [String: Any]
        for item in assets?["items"] as? [[String: Any]] ?? [] {
          let sha1 = (item["checksum"] as? String).flatMap { Data(base64Encoded: $0) }.map(hex) ?? ""
          all.append(ServerAsset(
            id: item["id"] as? String ?? "", sha1: sha1, visibility: item["visibility"] as? String ?? visibility,
            video: item["livePhotoVideoId"] as? String))
        }
        page = (assets?["nextPage"] as? String).flatMap { Int($0) }
      }
    }
    return all
  }

  func created(_ user: KillUser) -> [String: Int] { made.value[user.token] ?? [:] }
  func sent(_ user: KillUser) -> [String: Int] { whole.value[user.token] ?? [:] }

  /// The proxy is left to the end of the process: after a few thousand connections, cancelling its listener released a chain of
  /// Network's handlers deep enough to overflow the stack of Network's thread (seen 2026-12-10, twice, after a whole seeded run).
  func stop() { Self.kept.withLock { $0.append(proxy) } }
  private static let kept = Mutex<[LocalServer]>([])
}
