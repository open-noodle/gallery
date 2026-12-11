@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing

/// The keychain in memory; what `fails` is set to is what a broken one does.
final class MemoryVault: SecretVault {
  private struct State {
    var items: [String: Data] = [:]
    var failsRead: VaultError?
    var failsWrite: VaultError?
    var failsDelete: VaultError?
    var calls = 0
    var before: (@Sendable (_ call: Int, _ what: String) throws -> Void)?
  }

  private let state = Mutex(State())

  /// Runs in front of every call, which are counted from 1; what it throws is what the call throws.
  func beforeCall(_ action: (@Sendable (_ call: Int, _ what: String) throws -> Void)?) {
    state.withLock { ($0.before, $0.calls) = (action, 0) }
  }

  private func called(_ what: String) throws {
    let (call, action) = state.withLock { state in
      state.calls += 1
      return (state.calls, state.before)
    }
    try action?(call, what)
  }

  var items: [String: Data] { state.withLock { $0.items } }

  func fail(_ error: VaultError?) { fail(read: error, write: error, delete: error) }

  func fail(read: VaultError? = nil, write: VaultError? = nil, delete: VaultError? = nil) {
    state.withLock { ($0.failsRead, $0.failsWrite, $0.failsDelete) = (read, write, delete) }
  }

  func read(_ name: String) throws -> Data? {
    try called("read \(name)")
    return try state.withLock { state in
      if let error = state.failsRead { throw error }
      return state.items[name]
    }
  }

  func write(_ name: String, _ value: Data) throws {
    try called("write \(name)")
    try state.withLock { state in
      if let error = state.failsWrite { throw error }
      state.items[name] = value
    }
  }

  func delete(_ name: String) throws {
    try called("delete \(name)")
    try state.withLock { state in
      if let error = state.failsDelete { throw error }
      state.items[name] = nil
    }
  }

  func wipe() throws { state.withLock { $0.items = [:] } }
  var names: Set<String> { state.withLock { Set($0.items.keys) } }
  subscript(name: String) -> Data? {
    get { state.withLock { $0.items[name] } }
    set { state.withLock { $0.items[name] = newValue } }
  }
}

final class FakeNetwork: NetworkState {
  private let state: Mutex<(place: String?, observers: [@Sendable () -> Void])>
  private let kind = Mutex(NetworkUse.unknown)
  private let asked = Mutex<(@Sendable () -> Void)?>(nil)
  private let tailnet = Mutex(false)
  init(_ place: String? = "home") { state = Mutex((place, [])) }

  var isOnTailnet: Bool {
    get { tailnet.withLock { $0 } }
    set { tailnet.withLock { $0 = newValue } }
  }

  var use: NetworkUse {
    get { kind.withLock { $0 } }
    set { kind.withLock { $0 = newValue } }
  }

  /// Runs whenever somebody asks which network this is.
  func onAsked(_ action: (@Sendable () -> Void)?) { asked.withLock { $0 = action } }

  /// Set alone, nobody has told the app yet.
  var place: String? {
    get { state.withLock { $0.place } }
    set { state.withLock { $0.place = newValue } }
  }

  func moveTo(_ place: String?) {
    self.place = place
    state.withLock { $0.observers }.forEach { $0() }
  }

  func onChange(_ observer: @escaping @Sendable () -> Void) { state.withLock { $0.observers.append(observer) } }
  var isConnected: Bool { place != nil }

  func fingerprint() -> String? {
    asked.withLock { $0 }?()
    return place
  }
}

final class Folder: Sendable {
  let url = FileManager.default.temporaryDirectory.appendingPathComponent("gallery-tests-\(UUID().uuidString)")
  init() { try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true) }
  deinit { try? FileManager.default.removeItem(at: url) }
}

/// Text that can be added to from anywhere.
final class Events: Sendable {
  private let list = Mutex<[String]>([])
  func add(_ event: String) { list.withLock { $0.append(event) } }
  var all: [String] { list.withLock { $0 } }
  func clear() { list.withLock { $0 = [] } }
}

/// A value of a test that its closures read and write.
final class Shared<T: Sendable>: Sendable {
  private let box: Mutex<T>
  init(_ value: T) { box = Mutex(value) }
  var value: T {
    get { box.withLock { $0 } }
    set { box.withLock { $0 = newValue } }
  }

  func change(_ change: (inout T) -> Void) { box.withLock { change(&$0) } }
}

/// Opened once, for whoever waits.
final class Latch: Sendable {
  private let later = Later<Bool>()
  func open() { later.finish(.success(true)) }
  var isOpen: Bool { later.isFinished }
  /// Gives up after some seconds, so that a failing test ends.
  func wait(_ seconds: Double = 8) async {
    let timeout = Task {
      try await Task.sleep(for: .seconds(seconds))
      later.finish(.success(false))
    }
    _ = try? await Task.detached { [later] in try await later.value() }.value
    timeout.cancel()
  }
}

func eventually(
  _ what: Comment, within seconds: Double = 8, sourceLocation: SourceLocation = #_sourceLocation, _ condition: () async -> Bool
) async {
  let end = ContinuousClock.now + .seconds(seconds)
  while await !condition() {
    if ContinuousClock.now > end {
      Issue.record(what, sourceLocation: sourceLocation)
      return
    }
    try? await Task.sleep(for: .milliseconds(10))
  }
}

/// Long enough for what must not happen to happen.
func aMoment() async { try? await Task.sleep(for: .milliseconds(300)) }

/// How an error is named in expectations: `AppError` holds errors and is not equatable.
func kind(_ error: (any Error)?) -> String? {
  guard let error else { return nil }
  let app = (error as? ServerUnavailable)?.error ?? error as? AppError
  return switch app {
  case .offline: "offline"
  case .unreachable: "unreachable"
  case .localNetworkNotAllowed: "localNetworkNotAllowed"
  case .unverifiedNetwork: "unverifiedNetwork"
  case .unauthorized: "unauthorized"
  case .forbidden: "forbidden"
  case .gone: "gone"
  case .unsupported: "unsupported"
  case .quota: "quota"
  case let .validation(text): "validation(\(text ?? "-"))"
  case .bug: "bug"
  case nil: "\(type(of: error))"
  }
}

func kind(_ work: () async throws -> some Any) async -> String? {
  do {
    _ = try await work()
    return nil
  } catch {
    return kind(error)
  }
}

extension RemoteId {
  static func number(_ n: UInt64) -> RemoteId { RemoteId(high: 0x0A00_0000_0000_4000, low: 0x8000_0000_0000_0000 + n) }
}

extension ServerURL {
  func at(_ host: String, https: Bool? = nil, user: String = "", password: String = "") -> ServerURL {
    var copy = self
    copy.host = host
    if let https { copy.isHTTPS = https }
    copy.user = user
    copy.password = password
    return copy
  }
}

extension LocalServer {
  var endpoint: ServerURL { ServerURL(url("/api"))! }
  func at(_ host: String, _ path: String = "/api") -> ServerURL { ServerURL(url(path))!.at(host) }

  /// `GET /users/me` as a server does it: who the token belongs to, or 401.
  func me(_ token: String, _ account: AccountKey) {
    self["/api/users/me"] = { request in
      request.cookie.contains("immich_access_token=\(token)")
        ? .json(#"{"id":"\#(account.userId)","email":"x","name":"x"}"#) : .json(#"{"message":"Invalid user token"}"#, 401)
    }
  }
}
