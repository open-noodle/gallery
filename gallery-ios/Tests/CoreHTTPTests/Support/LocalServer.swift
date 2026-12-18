@testable import CoreHTTP
import Foundation
import Network
import Security
import Synchronization

/// What a local server was sent.
struct Received: Sendable {
  let method: String
  /// With the query.
  let target: String
  let headers: [(name: String, value: String)]
  let body: Data
  /// Common names of the certificates the client showed.
  let certificates: [String]

  var path: String { String(target.prefix { $0 != "?" }) }
  var query: String? { target.firstIndex(of: "?").map { String(target[target.index(after: $0)...]) } }
  var text: String { String(decoding: body, as: UTF8.self) }
  subscript(name: String) -> String? { headers.first { $0.name.lowercased() == name.lowercased() }?.value }
  var cookie: String { self["Cookie"] ?? "" }
  var json: [String: Any] { (try? JSONSerialization.jsonObject(with: body)) as? [String: Any] ?? [:] }
}

struct Reply: Sendable {
  var code = 200
  var headers: [(String, String)] = []
  var body = Data()
  /// Before the headers.
  var delay = 0.0
  /// A byte of the body at a time, this far apart.
  var trickle = 0.0
  /// No answer: the connection breaks.
  var hangsUp = false

  func with(_ name: String, _ value: String) -> Reply {
    var copy = self
    copy.headers.append((name, value))
    return copy
  }

  func after(_ seconds: Double) -> Reply {
    var copy = self
    copy.delay = seconds
    return copy
  }

  static func json(_ body: String, _ code: Int = 200) -> Reply {
    // A server numbers what it refuses.
    Reply(code: code, headers: [("Content-Type", "application/json; charset=utf-8")] + (code < 400 ? [] : [("X-Correlation-ID", "1")]), body: Data(body.utf8))
  }

  static func page(_ code: Int = 200) -> Reply {
    Reply(code: code, headers: [("Content-Type", "text/html")], body: Data("<html><form>Sign in to this Wi-Fi</form></html>".utf8))
  }

  static func redirect(_ to: String, _ code: Int = 308) -> Reply { Reply(code: code, headers: [("Location", to)]) }
  static let silent = Reply(delay: 60)

  static func trickling(_ body: String, every seconds: Double = 1) -> Reply {
    Reply(headers: [("Content-Type", "application/json")], body: Data(body.utf8), trickle: seconds)
  }
}

/// A server of this process on a port of its own, plain or with TLS, as much of HTTP/1.1 as URLSession needs.
final class LocalServer: Sendable {
  typealias Answer = @Sendable (Received) async -> Reply

  private struct State {
    var answers: [String: Answer] = [:]
    var requests: [Received] = []
    var connections: [NWConnection] = []
    var opened = 0
    var cut = Set<String>()
  }

  private let state = Mutex(State())
  private let listener: NWListener
  private let queue = DispatchQueue(label: "local-server", attributes: .concurrent)
  let port: UInt16
  let isSecure: Bool

  init(
    identity: TestIdentity? = nil, requiresClient: Bool = false, newestTLS: tls_protocol_version_t? = nil, onClient: @escaping @Sendable () -> Void = {}
  ) async throws {
    let options: NWProtocolTLS.Options? = try identity.map { try Self.tls($0, requiresClient, onClient) }
    if let newestTLS, let options {
      sec_protocol_options_set_min_tls_protocol_version(options.securityProtocolOptions, newestTLS)
      sec_protocol_options_set_max_tls_protocol_version(options.securityProtocolOptions, newestTLS)
    }
    let parameters = NWParameters(tls: options)
    parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
    listener = try NWListener(using: parameters)
    isSecure = identity != nil
    let box = ConnectionBox()
    port = try await box.start(listener, queue)
    state.withLock { $0.answers["/api/server/ping"] = { _ in .json(#"{"res":"pong"}"#) } }
    box.set { [weak self] in self?.accept($0) }
  }

  private static func tls(_ identity: TestIdentity, _ requiresClient: Bool, _ onClient: @escaping @Sendable () -> Void) throws -> NWProtocolTLS.Options {
    let options = NWProtocolTLS.Options()
    guard let local = sec_identity_create(identity.identity) else { throw URLError(.secureConnectionFailed) }
    sec_protocol_options_set_local_identity(options.securityProtocolOptions, local)
    if requiresClient {
      sec_protocol_options_set_peer_authentication_required(options.securityProtocolOptions, true)
      sec_protocol_options_set_verify_block(options.securityProtocolOptions, { _, _, done in
        onClient()
        done(true)
      }, DispatchQueue(label: "verify"))
    }
    return options
  }

  var base: String { "\(isSecure ? "https" : "http")://\(isSecure ? "localhost" : "127.0.0.1"):\(port)" }
  func url(_ path: String = "") -> String { base + path }
  var requests: [Received] { state.withLock { $0.requests } }
  var paths: [String] { requests.map(\.path) }
  var connections: Int { state.withLock { $0.opened } }
  func forget() { state.withLock { $0.requests = [] } }
  func sent(_ path: String) -> [Received] { requests.filter { $0.path == path } }

  subscript(path: String) -> Answer? {
    get { state.withLock { $0.answers[path] } }
    set { state.withLock { $0.answers[path] = newValue } }
  }

  func set(_ path: String, _ reply: Reply) { self[path] = { _ in reply } }

  /// Requests to `path` lose their connection once their headers are read, before the body: a line that drops mid-upload.
  func cuts(_ path: String, _ isOn: Bool = true) {
    state.withLock { state in
      if isOn { state.cut.insert(path) } else { state.cut.remove(path) }
    }
  }
  var answered: [String] { state.withLock { Array($0.answers.keys) } }

  func stop() {
    listener.cancel()
    let open = state.withLock { state in
      defer { state.connections = [] }
      return state.connections
    }
    open.forEach { $0.forceCancel() }
  }

  deinit {
    listener.cancel()
    state.withLock { $0.connections }.forEach { $0.forceCancel() }
  }

  private func accept(_ connection: NWConnection) {
    state.withLock {
      $0.connections.append(connection)
      $0.opened += 1
    }
    connection.begin(on: queue)
    Task { [weak self] in
      let reader = Reader(connection)
      while let request = await reader.next(cuts: { [weak self] path in self?.state.withLock { $0.cut.contains(path) } ?? false }) {
        guard let self else { break }
        let answer = self.state.withLock { state in
          state.requests.append(request)
          // "*" answers what no path of its own does (a proxy).
          return state.answers[request.path] ?? state.answers["*"]
        }
        let reply = await answer?(request) ?? .json(#"{"message":"Cannot \#(request.method) \#(request.path)"}"#, 404)
        guard !reply.hangsUp, await Self.write(reply, to: connection) else { break }
      }
      connection.cancel()
    }
  }

  private static func write(_ reply: Reply, to connection: NWConnection) async -> Bool {
    if reply.delay > 0 { try? await Task.sleep(for: .seconds(reply.delay)) }
    var head = "HTTP/1.1 \(reply.code) X\r\n"
    for (name, value) in reply.headers { head += "\(name): \(value)\r\n" }
    let closes = reply.headers.contains { $0.0.lowercased() == "connection" && $0.1 == "close" }
    if reply.code != 204 && reply.code != 304 { head += "Content-Length: \(reply.body.count)\r\n" }
    head += "\r\n"
    if reply.trickle == 0 { return await connection.write(Data(head.utf8) + reply.body) && !closes }
    guard await connection.write(Data(head.utf8)) else { return false }
    for byte in reply.body {
      try? await Task.sleep(for: .seconds(reply.trickle))
      guard await connection.write(Data([byte])) else { return false }
    }
    return true
  }
}

/// Hands connections on once there is someone to take them.
private final class ConnectionBox: Sendable {
  private let handler = Mutex<(@Sendable (NWConnection) -> Void)?>(nil)
  private let started = Later<UInt16>()
  func set(_ new: @escaping @Sendable (NWConnection) -> Void) { handler.withLock { $0 = new } }

  func start(_ listener: NWListener, _ queue: DispatchQueue) async throws -> UInt16 {
    listener.newConnectionHandler = { [self] connection in handler.withLock { $0 }?(connection) }
    listener.stateUpdateHandler = { [started, weak listener] state in
      switch state {
      case .ready: started.finish(.success(listener?.port?.rawValue ?? 0))
      case let .failed(error): started.finish(.failure(error))
      default: break
      }
    }
    listener.start(queue: queue)
    return try await started.value()
  }
}

extension NWConnection {
  /// Starts it, and cancels it as soon as it fails or waits; `opened` hears nil once it is ready, or why it never was. A failed
  /// connection does not always end what is under way on it: a send that waits for room when the other side resets is now and
  /// then never completed (measured, macOS 26: in about one run in ten of an endless answer that the client cuts off), and
  /// whoever awaits it waits for ever. Cancelling completes every pending send and receive with an error. A connection that
  /// waits is not coming back by itself either: the system tries again only when the network changes.
  func begin(on queue: DispatchQueue, opened: (@Sendable (NWError?) -> Void)? = nil) {
    stateUpdateHandler = { [weak self] state in
      switch state {
      case .ready: opened?(nil)
      case let .failed(error), let .waiting(error):
        opened?(error)
        self?.cancel()
      case .cancelled: opened?(.posix(.ECANCELED))
      default: break
      }
    }
    start(queue: queue)
  }

  /// A connection to a server of this process, once it is open; nil when it is refused. Left to choose its own local port, the
  /// system now and then picks one whose pair with this port is still taken by a recent connection: the connection then waits
  /// with "Address already in use" for ever (some forty times in a run of all of `CoreHTTPTests` beside other runs), and
  /// another connection is given the same port again. Asked for any port of 127.0.0.1, it picks a free one (measured: 30 runs
  /// of `AttackAddressTests` had 2120 such waits without, none with). A machine short of ports is given a moment more. The
  /// relays of the tests answer their client only once this is open, as SOCKS proxies do, so that nothing the client sends is
  /// left in front of a connection that never opens.
  static func open(_ port: UInt16, on queue: DispatchQueue) async -> NWConnection? {
    for attempt in 0..<20 {
      if attempt > 0 { try? await Task.sleep(for: .milliseconds(50)) }
      let parameters = NWParameters.tcp
      parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
      let connection = NWConnection(host: "127.0.0.1", port: .init(integerLiteral: port), using: parameters)
      let opened = Later<NWError?>()
      connection.begin(on: queue) { opened.finish(.success($0)) }
      guard let outcome = try? await opened.value() as NWError?? else { return nil }
      guard let error = outcome else { return connection }
      guard error == .posix(.EADDRINUSE) || error == .posix(.EADDRNOTAVAIL) else { return nil }
    }
    return nil
  }

  func write(_ data: Data) async -> Bool {
    await withCheckedContinuation { done in
      send(content: data, completion: .contentProcessed { done.resume(returning: $0 == nil) })
    }
  }

  func read(_ limit: Int = 65536) async -> Data? {
    await withCheckedContinuation { done in
      receive(minimumIncompleteLength: 1, maximumLength: limit) { data, _, _, _ in done.resume(returning: data) }
    }
  }
}

private final class Reader {
  private let connection: NWConnection
  private var buffer = Data()

  init(_ connection: NWConnection) { self.connection = connection }

  /// Nil, leaving the body unread, where `cuts` says so of the path.
  func next(cuts: (String) -> Bool = { _ in false }) async -> Received? {
    while buffer.range(of: Data("\r\n\r\n".utf8)) == nil {
      guard let more = await connection.read() else { return nil }
      buffer.append(more)
      // A TLS handshake at a plain server: hang up, as web servers do, rather than wait for a request that never comes (a
      // client would wait out its deadline). A secure server's reader sees the decrypted request, never this.
      if buffer.first == 0x16 { return nil }
    }
    guard let end = buffer.range(of: Data("\r\n\r\n".utf8)) else { return nil }
    let lines = String(decoding: buffer[buffer.startIndex..<end.lowerBound], as: UTF8.self).components(separatedBy: "\r\n")
    buffer.removeSubrange(buffer.startIndex..<end.upperBound)
    let first = lines[0].split(separator: " ")
    guard first.count >= 2 else { return nil }
    let headers = lines.dropFirst().compactMap { line -> (name: String, value: String)? in
      guard let colon = line.firstIndex(of: ":") else { return nil }
      return (String(line[..<colon]), line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces))
    }
    if cuts(String(first[1].prefix { $0 != "?" })) { return nil }
    let length = headers.first { $0.name.lowercased() == "content-length" }.flatMap { Int($0.value) } ?? 0
    while buffer.count < length {
      guard let more = await connection.read() else { return nil }
      buffer.append(more)
    }
    let body = Data(buffer.prefix(length))
    buffer.removeFirst(length)
    return Received(method: String(first[0]), target: String(first[1]), headers: headers, body: body, certificates: peers())
  }

  private func peers() -> [String] {
    guard let tls = connection.metadata(definition: NWProtocolTLS.definition) as? NWProtocolTLS.Metadata else { return [] }
    var names: [String] = []
    sec_protocol_metadata_access_peer_certificate_chain(tls.securityProtocolMetadata) { certificate in
      var name: CFString?
      SecCertificateCopyCommonName(sec_certificate_copy_ref(certificate).takeRetainedValue(), &name)
      names.append(name as String? ?? "")
    }
    return names
  }
}

/// Stands in for a name server: whatever host a session asks for is this machine. Records what was asked.
final class Names: Sendable {
  private let listener: NWListener
  private let queue = DispatchQueue(label: "names", attributes: .concurrent)
  private let hosts = Mutex<[String]>([])
  private let onConnect = Mutex<(@Sendable (String) async -> Void)?>(nil)
  let port: UInt16

  init() async throws {
    let parameters = NWParameters.tcp
    parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
    listener = try NWListener(using: parameters)
    let box = ConnectionBox()
    port = try await box.start(listener, queue)
    box.set { [weak self] in self?.accept($0) }
  }

  deinit { listener.cancel() }

  var asked: [String] { hosts.withLock { $0 } }

  /// Runs when a session opens a connection, before it is open.
  func beforeConnecting(_ action: (@Sendable (String) async -> Void)?) { onConnect.withLock { $0 = action } }

  func apply(_ configuration: URLSessionConfiguration) {
    configuration.proxyConfigurations = [ProxyConfiguration(socksv5Proxy: .hostPort(host: "127.0.0.1", port: .init(integerLiteral: port)))]
  }

  private func accept(_ client: NWConnection) {
    client.begin(on: queue)
    Task {
      guard let hello = await client.read(), hello.first == 5, await client.write(Data([5, 0])), let ask = await client.read(), ask.count > 6 else {
        return client.cancel()
      }
      let bytes = [UInt8](ask)
      let host: String, rest: Int
      switch bytes[3] {
      case 1: host = bytes[4..<8].map(String.init).joined(separator: "."); rest = 8
      case 3: host = String(decoding: bytes[5..<(5 + Int(bytes[4]))], as: UTF8.self); rest = 5 + Int(bytes[4])
      default: host = "v6"; rest = 20
      }
      let port = UInt16(bytes[rest]) << 8 | UInt16(bytes[rest + 1])
      hosts.withLock { $0.append("\(host):\(port)") }
      await onConnect.withLock { $0 }?(host)
      guard let server = await NWConnection.open(port, on: queue) else {
        // 5: refused.
        _ = await client.write(Data([5, 5, 0, 1, 0, 0, 0, 0, 0, 0]))
        return client.cancel()
      }
      guard await client.write(Data([5, 0, 0, 1, 0, 0, 0, 0, 0, 0])) else {
        server.cancel()
        return client.cancel()
      }
      pipe(client, server)
      pipe(server, client)
    }
  }

  private func pipe(_ from: NWConnection, _ to: NWConnection) {
    Task {
      while let data = await from.read() { guard await to.write(data) else { break } }
      from.cancel()
      to.cancel()
    }
  }
}
