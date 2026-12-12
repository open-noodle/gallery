import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

typealias SyncLog = @Sendable (LogLevel, String) -> Void

/// Consecutive lines of one type, decoded. Written together, then acknowledged with `acks`: the newest ack of each entity type
/// they name, in the order the server has to hear them. Empty where the server must not take this as received. `held` are the
/// types that were held back so far in the stream, because a line of theirs could not be read.
struct Run: Sendable {
  struct Ack: Sendable {
    let type: String
    let ack: String
  }

  let entity: SyncEntity
  let changes: [Change]
  let acks: [Ack]
  let held: Set<String>
}

/// The stream broke, or what came is not a stream.
struct BrokenStream: Error {
  let why: String
}

/// The server's side of a sync, for one session and the address it has now: what came from one is not acknowledged at another.
final class SyncServer: Sendable {
  struct Limits: Sendable {
    /// A run is cut here, so that memory stays bounded and a slow connection makes progress.
    var lines = 5_000
    var bytes = 4_000_000
    /// The server may think for minutes before the next line. After this much silence it is asked whether it is still there.
    var doubtAfter = Duration.seconds(15)
    var longestLine = 16_000_000
    /// Names of types are short, and a server has not many that this version does not know.
    var longestType = 100
    var held = 200
  }

  private let connection: ServerConnection
  private let session: Session
  private let log: SyncLog
  private let limits: Limits
  private let transport: any HTTPTransport
  private let address: String?

  init(_ connection: ServerConnection, _ session: Session, limits: Limits = Limits(), log: @escaping SyncLog) {
    self.connection = connection
    self.session = session
    self.limits = limits
    self.log = log
    address = connection.address(of: session)
    transport = connection.transport(session, at: address)
  }

  func version() async throws -> JSONObject { try await get("version") }
  func features() async throws -> JSONObject { try await get("features") }

  private func get(_ what: String) async throws -> JSONObject {
    guard let json = JSONObject(parsing: try await transport.execute(ApiRequest(method: "GET", path: ["server", what]))) else {
      throw AppError.unreachable
    }
    return json
  }

  func ack(_ acks: [Run.Ack]) async throws {
    let body = try JSONSerialization.data(withJSONObject: ["acks": acks.map(\.ack)])
    _ = try await transport.execute(ApiRequest(method: "POST", path: ["sync", "ack"], body: body))
  }

  /// Opens one stream. Throws `AppError` until it begins.
  func stream(_ types: [SyncRequest], reset: Bool) async throws -> RunStream {
    var body: [String: Any] = ["types": types.map(\.rawValue)]
    if reset { body["reset"] = true }
    let request = ApiRequest(method: "POST", path: ["sync", "stream"], body: try JSONSerialization.data(withJSONObject: body))
    let answer = try await connection.stream(session, request, accept: "application/jsonlines+json", at: address)
    let reader = RunReader(answer, limits: limits, log: log) { [connection] in await connection.check() }
    return RunStream(reader) { answer.cancel() }
  }
}

/// The runs of one stream. While one is written the next is read, and no further: the server waits with us. Used by one task.
/// Must be cancelled when it is not read to its end.
final class RunStream {
  private let reader: RunReader
  private let close: @Sendable () -> Void
  private var ahead: Task<Run?, any Error>?

  init(_ reader: RunReader, close: @escaping @Sendable () -> Void) {
    self.reader = reader
    self.close = close
  }

  /// Nil when the server ended the stream. Fails with `BrokenStream`, after the runs that arrived whole.
  func next() async throws -> Run? {
    let task = ahead ?? read()
    let run = try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
    ahead = run == nil ? task : read()
    return run
  }

  private func read() -> Task<Run?, any Error> { Task { [reader] in try await reader.next() } }

  func cancel() {
    ahead?.cancel()
    close()
  }
}

/// Reads the body into runs. An actor only because the next run is read in a task of its own.
actor RunReader {
  private let body: BodyStream
  private let limits: SyncServer.Limits
  private let log: SyncLog
  /// Whether the server still answers.
  private let isThere: @Sendable () async -> Bool
  private var lines = Lines()
  private var runs: RunBuilder
  private var end: Result<Void, any Error>?

  init(_ body: BodyStream, limits: SyncServer.Limits, log: @escaping SyncLog, isThere: @escaping @Sendable () async -> Bool) {
    self.body = body
    self.limits = limits
    self.log = log
    self.isThere = isThere
    runs = RunBuilder(limits: limits, log: log)
  }

  func next() async throws -> Run? {
    while end == nil {
      do {
        if let run = try await read() { return run }
      } catch let error as BrokenStream {
        end = .failure(error)
      }
    }
    // What came whole is kept, or a connection that always breaks would never get anywhere.
    if let run = runs.take() { return run }
    try end?.get()
    return nil
  }

  /// The next run, or nil when there may be one later, or `end` is known.
  private func read() async throws -> Run? {
    while let line = lines.next() {
      if line.isEmpty { continue }
      // While there is always a next piece this task never pauses, and the parser's objects pile up.
      if let run = try autoreleasepool(invoking: { try runs.add(line) }) { return run }
    }
    if lines.rest > limits.longestLine { throw BrokenStream(why: "an endless line") }
    // A line that the end of the stream cut off is no line.
    if let piece = try await more() { lines.append(piece) } else { end = .success(()) }
    return nil
  }

  private func more() async throws -> Data? {
    let watch = Task { [body, limits, isThere] in
      repeat { try await Task.sleep(for: limits.doubtAfter) } while await isThere()
      try Task.checkCancellation()
      body.cancel()
    }
    defer { watch.cancel() }
    do {
      return try await body.next()
    } catch is CancellationError {
      throw CancellationError()
    } catch {
      try Task.checkCancellation()
      throw BrokenStream(why: "\((error as? URLError).map { "\($0.code.rawValue)" } ?? "\(error)")")
    }
  }
}

/// Lines out of pieces, whatever the pieces.
struct Lines {
  private var buffer = Data()
  private var start = 0
  /// Up to here there is no line end.
  private var searched = 0

  var rest: Int { buffer.count - start }

  mutating func append(_ piece: Data) {
    if start > 0 {
      buffer.removeSubrange(0..<start)
      searched -= start
      start = 0
    }
    buffer.append(piece)
  }

  /// Nil while the next is not whole.
  mutating func next() -> Data? {
    let found = buffer.withUnsafeBytes { bytes -> Int? in
      guard let base = bytes.baseAddress, searched < bytes.count,
            let at = memchr(base + searched, 0x0A, bytes.count - searched) else { return nil }
      return UnsafeRawPointer(at) - base
    }
    guard let found else {
      searched = buffer.count
      return nil
    }
    var end = found
    if end > start, buffer[end - 1] == 0x0D { end -= 1 }
    defer {
      start = found + 1
      searched = start
    }
    return buffer.subdata(in: start..<end)
  }
}

/// Gathers lines into runs.
struct RunBuilder {
  private let limits: SyncServer.Limits
  private let log: SyncLog
  private var entity: SyncEntity?
  private var changes: [Change] = []
  private var acks: [Run.Ack] = []
  private var bytes = 0
  private var held: Set<String> = []

  init(limits: SyncServer.Limits, log: @escaping SyncLog) {
    self.limits = limits
    self.log = log
  }

  /// The run before, when `line` is not part of it.
  mutating func add(_ line: Data) throws -> Run? {
    // Not a line of this server's: whatever follows cannot be trusted either.
    guard let json = JSONObject(parsing: line) else { throw BrokenStream(why: "a line that is no JSON") }
    guard let type = json.text("type") else { throw BrokenStream(why: "a line without a type") }
    guard type.utf8.count <= limits.longestType, held.count <= limits.held else { throw BrokenStream(why: "types of no server") }
    guard let entity = SyncEntity(rawValue: type), let change = read(entity, json.object("data") ?? .empty) else {
      // The server keeps it for a version that can read it: nothing of this type is acknowledged from here on.
      if held.insert(type).inserted { log(.error, "held back: \(type)") }
      return take()
    }
    let isDone = entity != self.entity || changes.count >= limits.lines || bytes >= limits.bytes
    let done = isDone ? take() : nil
    self.entity = entity
    changes.append(change)
    bytes += line.count
    if let ack = json.text("ack") { note(ack, of: type, entity) }
    return done
  }

  private mutating func note(_ ack: String, of type: String, _ entity: SyncEntity) {
    let acked = String(ack.prefix { $0 != "|" })
    // Without every type the sync is not complete for the server: it must not forget the deletes of the held ones.
    guard !held.contains(acked), !held.contains(type), entity != .SyncCompleteV1 || held.isEmpty else { return }
    if let last = acks.last, last.type == acked { acks.removeLast() } else { acks.removeAll { $0.type == acked } }
    acks.append(Run.Ack(type: acked, ack: ack))
  }

  private func read(_ entity: SyncEntity, _ data: JSONObject) -> Change? {
    do {
      return try entity.read(Payload(data))
    } catch {
      if !held.contains(entity.rawValue) { log(.error, "unreadable \(entity): \((error as? Undecodable)?.why ?? "\(error)")") }
      return nil
    }
  }

  mutating func take() -> Run? {
    guard let entity else { return nil }
    defer {
      self.entity = nil
      changes = []
      acks = []
      bytes = 0
    }
    return Run(entity: entity, changes: changes, acks: acks, held: held)
  }
}
