import CryptoKit
import Foundation
import Network
import Synchronization

/// A request as the server saw it.
struct Asked: Sendable {
  let method: String
  let target: String
  let headers: [(name: String, value: String)]
  let body: Data

  var path: String { String(target.prefix { $0 != "?" }) }
  var json: J { (try? J(parsing: body)) ?? .null }
  func header(_ name: String) -> String? { headers.first { $0.name.lowercased() == name.lowercased() }?.value }
  func query(_ name: String) -> String? { URLComponents(string: target)?.queryItems?.first { $0.name == name }?.value }
}

/// The client went away, or the test says that the connection breaks here.
struct Gone: Error {}

/// Writes an answer's body, one chunk of HTTP at a time.
struct Sink: Sendable {
  fileprivate let connection: NWConnection
  fileprivate var isChunked = true

  func write(_ text: String) async throws {
    let data = Data(text.utf8)
    guard !data.isEmpty else { return }
    guard isChunked else { return try await raw(data) }
    try await raw(Data("\(String(data.count, radix: 16))\r\n".utf8) + data + Data("\r\n".utf8))
  }

  fileprivate func raw(_ data: Data) async throws { guard await connection.sends(data) else { throw Gone() } }
}

struct ModelAnswer: Sendable {
  var code = 200
  var type = "application/jsonlines+json"
  var location: String?
  /// Said to be, whatever comes; else the body is chunked.
  var length: Int?
  /// Before the headers.
  var before: @Sendable () async -> Void = {}
  /// Leaves the body without its end when it throws, and breaks the connection.
  var body: @Sendable (Sink) async throws -> Void

  static func json(_ body: J, _ code: Int = 200) -> ModelAnswer { text(body.json, code) }

  static func text(_ body: String, _ code: Int = 200, type: String = "application/json; charset=utf-8") -> ModelAnswer {
    ModelAnswer(code: code, type: type) { try await $0.write(body) }
  }

  /// In pieces that no line fits into.
  static func lines(_ body: String, size: Int = 37) -> ModelAnswer {
    ModelAnswer { sink in
      var out = Data()
      let bytes = Data(body.utf8)
      for start in stride(from: 0, to: bytes.count, by: size) {
        let piece = bytes[start..<min(start + size, bytes.count)]
        out += Data("\(String(piece.count, radix: 16))\r\n".utf8) + piece + Data("\r\n".utf8)
        if out.count > 1 << 16 {
          try await sink.raw(out)
          out = Data()
        }
      }
      if !out.isEmpty { try await sink.raw(out) }
    }
  }
}

/// What a stream brings.
protocol Streams: Sendable {
  func stream(_ types: [String], reset: Bool) -> ModelAnswer
  func acked(_ acks: [String])
}

/// As much of the server as a sync talks to. What it streams is a `Script` or comes from a `Model`.
final class SyncServerModel: Sendable {
  struct Settings: Sendable {
    var version = (5, 12, 0)
    var featureLevel: Int?
    /// Nil: the server does not declare its types.
    var types: [String]?
    /// What tells a Gallery that declares nothing from Immich. Nil: not said.
    var peopleStatistics: Bool? = false
    var streams: any Streams = Model()
    var features: ModelAnswer?
    var ping: ModelAnswer = alive
    var beforeAck: @Sendable ([String]) async -> ModelAnswer? = { _ in nil }
    var handshake = #"{"sid":"1","upgrades":[],"pingInterval":25000,"pingTimeout":20000}"#
    /// Nil: the user this server is made for.
    var me: ModelAnswer?
    /// Instead of the socket.
    var refusal: ModelAnswer?
    /// Every other request.
    var other: @Sendable (Asked) -> ModelAnswer? = { _ in nil }
  }

  static let alive = ModelAnswer.json(["res": "pong"])

  private struct State {
    var settings = Settings()
    var requests: [Asked] = []
    var sockets: [WebSocket] = []
    var received: [String] = []
    var hold: Hold?
    var holding = 0
    var connections: [NWConnection] = []
  }

  let userId: String
  private let state = Mutex(State())
  private let listener: NWListener
  private let queue = DispatchQueue(label: "sync-server", attributes: .concurrent)
  let port: UInt16

  init(_ userId: String = uuid("viewer")) async throws {
    self.userId = userId
    let parameters = NWParameters.tcp
    parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
    let listener = try NWListener(using: parameters)
    self.listener = listener
    let accept = Accept()
    listener.newConnectionHandler = { accept.take($0) }
    port = try await withCheckedThrowingContinuation { done in
      let once = Mutex(false)
      listener.stateUpdateHandler = { state in
        switch state {
        case .ready: if once.withLock({ was in defer { was = true }; return !was }) { done.resume(returning: listener.port?.rawValue ?? 0) }
        case let .failed(error): if once.withLock({ was in defer { was = true }; return !was }) { done.resume(throwing: error) }
        default: break
        }
      }
      listener.start(queue: DispatchQueue(label: "sync-listener"))
    }
    accept.set { [weak self] in self?.accept($0) }
  }

  private final class Accept: Sendable {
    private let state = Mutex<(handler: (@Sendable (NWConnection) -> Void)?, waiting: [NWConnection])>((nil, []))

    func set(_ handler: @escaping @Sendable (NWConnection) -> Void) {
      let waiting = state.withLock { state in
        state.handler = handler
        defer { state.waiting = [] }
        return state.waiting
      }
      waiting.forEach(handler)
    }

    func take(_ connection: NWConnection) {
      let handler = state.withLock { state in
        if state.handler == nil { state.waiting.append(connection) }
        return state.handler
      }
      handler?(connection)
    }
  }

  var address: String { "http://127.0.0.1:\(port)/api" }
  var requests: [Asked] { state.withLock { $0.requests } }
  func asked(_ path: String) -> [Asked] { requests.filter { $0.path == path } }
  /// Open event sockets.
  var sockets: Int { state.withLock { $0.sockets.count } }
  /// What event sockets sent.
  var received: [String] { state.withLock { $0.received } }
  /// How many streams are open and silent.
  var held: Int { state.withLock { $0.holding } }

  func set(_ change: (inout Settings) -> Void) { state.withLock { change(&$0.settings) } }
  var settings: Settings { state.withLock { $0.settings } }

  var model: Model { settings.streams as? Model ?? Model() }

  @discardableResult
  func script(_ bodies: ModelAnswer...) -> Script {
    let script = Script(bodies)
    set { $0.streams = script }
    return script
  }

  @discardableResult
  func script(_ bodies: [String]) -> Script {
    let script = Script(bodies.map { .lines($0) })
    set { $0.streams = script }
    return script
  }

  /// Opened once.
  final class Hold: Sendable {
    private let open = Mutex(false)
    var isOpen: Bool { open.withLock { $0 } }
    func release() { open.withLock { $0 = true } }
  }

  /// Streams opened from now on say nothing until it is released.
  func holdStreams() -> Hold {
    let hold = Hold()
    state.withLock { $0.hold = hold }
    return hold
  }

  func holdNoStreams() { state.withLock { $0.hold = nil } }

  func emit(_ event: String, _ data: J) {
    let sockets = state.withLock { $0.sockets }
    sockets.forEach { $0.send("42" + J.list([.text(event), data]).json) }
  }

  func send(_ text: String) { state.withLock { $0.sockets }.forEach { $0.send(text) } }
  func dropSockets() { state.withLock { $0.sockets }.forEach { $0.close() } }

  func stop() {
    listener.cancel()
    let open = state.withLock { state in
      state.hold?.release()
      defer { state.connections = [] }
      return state.connections
    }
    open.forEach { $0.forceCancel() }
  }

  deinit {
    listener.cancel()
    state.withLock { $0.connections }.forEach { $0.forceCancel() }
  }

  // MARK: Connections

  private func accept(_ connection: NWConnection) {
    state.withLock { $0.connections.append(connection) }
    connection.begin(on: queue)
    Task { [weak self] in
      let reader = HTTPReader(connection)
      while let request = await reader.next() {
        guard let self else { break }
        state.withLock { $0.requests.append(request) }
        let refusal = request.header("Upgrade") == nil ? nil : settings.refusal
        if refusal == nil, request.header("Upgrade") == "websocket", request.path == "/api/socket.io/" {
          await serve(request, reader, connection)
          break
        }
        let answer = if let refusal { refusal } else { await answer(request) }
        do { try await Self.write(answer, connection) } catch { break }
      }
      connection.cancel()
      self?.forget(connection)
    }
  }

  private func forget(_ connection: NWConnection) { state.withLock { $0.connections.removeAll { $0 === connection } } }

  private static func write(_ answer: ModelAnswer, _ connection: NWConnection) async throws {
    await answer.before()
    var sink = Sink(connection: connection)
    sink.isChunked = answer.length == nil
    if answer.code == 204 { return try await sink.raw(Data("HTTP/1.1 204 X\r\n\r\n".utf8)) }
    let location = answer.location.map { "Location: \($0)\r\n" } ?? ""
    let head = "HTTP/1.1 \(answer.code) X\r\nContent-Type: \(answer.type)\r\n\(location)"
    let form = answer.length.map { "Content-Length: \($0)" } ?? "Transfer-Encoding: chunked"
    try await sink.raw(Data("\(head)\(form)\r\n\r\n".utf8))
    try await answer.body(sink)
    if sink.isChunked { try await sink.raw(Data("0\r\n\r\n".utf8)) }
  }

  private func answer(_ request: Asked) async -> ModelAnswer {
    let settings = settings
    switch request.path {
    case "/api/server/ping": return settings.ping
    case "/api/users/me": return settings.me ?? .json(["id": J(userId)])
    case "/api/server/version":
      let (major, minor, patch) = settings.version
      var json: J = ["major": J(major), "minor": J(minor), "patch": J(patch)]
      json["featureLevel"] = settings.featureLevel.map { J($0) }
      return .json(json)
    case "/api/server/features":
      var said: J = [:]
      said["syncRequestTypes"] = settings.types.map { J($0) }
      said["peopleStatistics"] = settings.peopleStatistics.map { .bool($0) }
      return settings.features ?? .json(said)
    case "/api/sync/stream":
      let types = request.json["types"]?.items.compactMap(\.string) ?? []
      let answer = settings.streams.stream(types, reset: request.json["reset"] == true)
      guard let hold = state.withLock({ $0.hold }) else { return answer }
      return held(answer, hold)
    case "/api/sync/ack":
      let acks = request.json["acks"]?.items.compactMap(\.string) ?? []
      if let refused = await settings.beforeAck(acks) { return refused }
      settings.streams.acked(acks)
      return ModelAnswer(code: 204) { _ in }
    default:
      return settings.other(request) ?? .json(["message": "Cannot \(request.method) \(request.path)"], 404)
    }
  }

  /// As it was when the stream was opened.
  private func held(_ answer: ModelAnswer, _ hold: Hold) -> ModelAnswer {
    ModelAnswer { [weak self] sink in
      try await sink.write("\n")
      self?.state.withLock { $0.holding += 1 }
      let end = ContinuousClock.now + .seconds(60)
      while !hold.isOpen, ContinuousClock.now < end { try? await Task.sleep(for: .milliseconds(10)) }
      self?.state.withLock { $0.holding -= 1 }
      try await answer.body(sink)
    }
  }

  private func serve(_ request: Asked, _ reader: HTTPReader, _ connection: NWConnection) async {
    let key = request.header("Sec-WebSocket-Key") ?? ""
    let accept = Data(Insecure.SHA1.hash(data: Data((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").utf8))).base64EncodedString()
    let head = "HTTP/1.1 101 X\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: \(accept)\r\n\r\n"
    guard await connection.sends(Data(head.utf8)) else { return }
    let socket = WebSocket(connection)
    socket.send("0" + settings.handshake)
    while let text = await reader.frame() {
      state.withLock { $0.received.append(text) }
      guard text.hasPrefix("40") else { continue }
      socket.send(#"40{"sid":"2"}"#)
      state.withLock { $0.sockets.append(socket) }
    }
    state.withLock { $0.sockets.removeAll { $0 === socket } }
  }
}

final class WebSocket: Sendable {
  private let connection: NWConnection
  init(_ connection: NWConnection) { self.connection = connection }

  func send(_ text: String) {
    let data = Data(text.utf8)
    var frame = Data([0x81])
    switch data.count {
    case ..<126: frame.append(UInt8(data.count))
    case ..<65536: frame.append(contentsOf: [126, UInt8(data.count >> 8), UInt8(data.count & 0xFF)])
    default: frame.append(contentsOf: [127] + (0..<8).reversed().map { UInt8(data.count >> ($0 * 8) & 0xFF) })
    }
    connection.send(content: frame + data, completion: .idempotent)
  }

  func close() { connection.forceCancel() }
}

extension NWConnection {
  fileprivate func sends(_ data: Data) async -> Bool {
    await withCheckedContinuation { done in
      send(content: data, completion: .contentProcessed { done.resume(returning: $0 == nil) })
    }
  }

  fileprivate func reads() async -> Data? {
    await withCheckedContinuation { done in
      receive(minimumIncompleteLength: 1, maximumLength: 65536) { data, _, _, _ in done.resume(returning: data) }
    }
  }
}

private final class HTTPReader {
  private let connection: NWConnection
  private var buffer = Data()

  init(_ connection: NWConnection) { self.connection = connection }

  private func fill(_ count: Int) async -> Bool {
    while buffer.count < count {
      guard let more = await connection.reads() else { return false }
      buffer.append(more)
    }
    return true
  }

  private func take(_ count: Int) -> Data {
    let taken = Data(buffer.prefix(count))
    buffer = Data(buffer.dropFirst(count))
    return taken
  }

  func next() async -> Asked? {
    while true {
      if let end = buffer.range(of: Data("\r\n\r\n".utf8)) {
        let lines = String(decoding: buffer[buffer.startIndex..<end.lowerBound], as: UTF8.self).components(separatedBy: "\r\n")
        _ = take(end.upperBound - buffer.startIndex)
        return await request(lines)
      }
      guard let more = await connection.reads() else { return nil }
      buffer.append(more)
    }
  }

  private func request(_ lines: [String]) async -> Asked? {
    let first = lines[0].split(separator: " ")
    guard first.count >= 2 else { return nil }
    let headers = lines.dropFirst().compactMap { line -> (name: String, value: String)? in
      guard let colon = line.firstIndex(of: ":") else { return nil }
      return (String(line[..<colon]), line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces))
    }
    let length = headers.first { $0.name.lowercased() == "content-length" }.flatMap { Int($0.value) } ?? 0
    guard await fill(length) else { return nil }
    return Asked(method: String(first[0]), target: String(first[1]), headers: headers, body: take(length))
  }

  /// The next text of a web socket; nil when it is closed.
  func frame() async -> String? {
    while true {
      guard await fill(2) else { return nil }
      let start = [UInt8](take(2))
      var length = Int(start[1] & 0x7F)
      if length >= 126 {
        let more = length == 126 ? 2 : 8
        guard await fill(more) else { return nil }
        length = take(more).reduce(0) { $0 << 8 | Int($1) }
      }
      guard await fill(4 + length) else { return nil }
      let mask = [UInt8](take(4))
      let data = Data(take(length).enumerated().map { $1 ^ mask[$0 % 4] })
      switch start[0] & 0x0F {
      case 1: return String(decoding: data, as: UTF8.self)
      case 8: return nil
      default: continue
      }
    }
  }
}

// MARK: What is streamed

/// Bodies in the order they are asked for.
final class Script: Streams {
  struct Request: Sendable {
    let types: [String]
    let reset: Bool
    var acks: [String] = []
  }

  private let state: Mutex<(left: [ModelAnswer], asked: [Request])>

  init(_ bodies: [ModelAnswer]) { state = Mutex((bodies, [])) }

  var asked: [Request] { state.withLock { $0.asked } }
  var acks: [String] { asked.flatMap(\.acks) }

  func stream(_ types: [String], reset: Bool) -> ModelAnswer {
    state.withLock { state in
      state.asked.append(Request(types: types, reset: reset))
      return state.left.isEmpty ? .json(["message": "no more streams"], 500) : state.left.removeFirst()
    }
  }

  func acked(_ acks: [String]) { state.withLock { $0.asked[$0.asked.count - 1].acks += acks } }
}

/// The server's bookkeeping: every row has a number that grows, a session has one checkpoint per entity type, a stream is what
/// lies behind the checkpoints.
final class Model: Streams {
  private struct Row {
    let type: String
    let key: String
    let data: J
    let number: Int
  }

  private struct State {
    var rows: [Row] = []
    var next = 1
    var checkpoints: [String: Int] = [:]
    var pendingReset = false
    var endsAreTooOld = false
    var streamed: [[String]] = []
    var transmit: @Sendable (String) -> ModelAnswer = { .lines($0) }
  }

  private let state = Mutex(State())

  var checkpoints: [String: Int] { state.withLock { $0.checkpoints } }
  func forgetCheckpoints() { state.withLock { $0.checkpoints = [:] } }
  var streamed: [[String]] { state.withLock { $0.streamed } }

  var pendingReset: Bool {
    get { state.withLock { $0.pendingReset } }
    set { state.withLock { $0.pendingReset = newValue } }
  }

  /// As if the last acknowledged end of a sync were always more than 30 days ago.
  var endsAreTooOld: Bool {
    get { state.withLock { $0.endsAreTooOld } }
    set { state.withLock { $0.endsAreTooOld = newValue } }
  }

  /// Given a body, what is really sent.
  func transmit(_ transmit: @escaping @Sendable (String) -> ModelAnswer) { state.withLock { $0.transmit = transmit } }
  func transmitAll() { transmit { .lines($0) } }

  func put(_ type: String, _ data: J, _ key: String...) {
    let named = (key.isEmpty ? ["id"] : key).map { data[$0]?.plain ?? "" }.joined(separator: "|")
    state.withLock { state in
      state.rows.removeAll { $0.type == type && $0.key == named }
      state.rows.append(Row(type: type, key: named, data: data, number: state.next))
      state.next += 1
    }
  }

  /// `of` are the rows that are gone with it.
  func remove(_ type: String, _ data: J, of gone: (String, J) -> Bool) {
    state.withLock { state in
      state.rows.removeAll { gone($0.type, $0.data) }
      state.rows.append(Row(type: type, key: "deletion \(state.next)", data: data, number: state.next))
      state.next += 1
    }
  }

  /// As if the session had begun anew, after whatever was deleted has been forgotten.
  func forgetDeletions() { state.withLock { $0.rows.removeAll { $0.key.hasPrefix("deletion ") } } }

  func stream(_ types: [String], reset: Bool) -> ModelAnswer {
    state.withLock { state in
      if reset {
        state.checkpoints = [:]
        state.pendingReset = false
      }
      let body: [String]
      if state.pendingReset || (state.endsAreTooOld && state.checkpoints["SyncCompleteV1"] != nil) {
        body = [line("SyncResetV1", [:], "SyncResetV1|0")]
      } else {
        let rows = state.rows.filter { $0.number > state.checkpoints[$0.type] ?? 0 }
        body = rows.map { line($0.type, $0.data, "\($0.type)|\($0.number)") }
          + [line("SyncCompleteV1", [:], "SyncCompleteV1|\(state.next)")]
      }
      state.streamed.append(body)
      return state.transmit(body.joined())
    }
  }

  func acked(_ acks: [String]) {
    state.withLock { state in
      for ack in acks {
        let parts = ack.split(separator: "|")
        if parts[0] == "SyncResetV1" {
          state.checkpoints = [:]
          state.pendingReset = false
          return
        }
        state.checkpoints[String(parts[0])] = Int(parts[1])
      }
    }
  }
}
