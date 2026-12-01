import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// The bytes of a request, as they are read. No more than about `most` wait for the connection: whoever writes waits for it.
/// What is never finished is never whole for the server either, which was told the length.
public final class UploadBody: Sendable {
  /// Nobody takes any more.
  public struct Over: Error { public init() {} }
  /// Not the bytes that were announced. The request never becomes whole.
  public struct WrongLength: Error { public init() {} }

  private struct State {
    var kept: [Data] = []
    var count = 0
    var written: Int64 = 0
    var isFinished = false
    var isOver = false
    var taken: Int64 = 0
    var output: Output?
    var looksAgain = false
  }

  /// Only used on the queue. The stream holds its delegate weakly.
  private struct Output: @unchecked Sendable {
    let stream: OutputStream
    let mouth: Mouth
  }

  private static let most = 1 << 20, piece = 64 * 1024
  private let state = Mutex(State())
  private let room = DispatchSemaphore(value: 0)
  private let queue = DispatchQueue(label: "upload-body")
  public let length: Int64

  public init(length: Int64) { self.length = length }

  deinit { end() }

  /// Waits while the connection is behind, so not from a thread that other tasks need. For one thread at a time.
  public func write(_ data: Data) throws {
    while true {
      let isIn = try state.withLock { state in
        if state.isOver || state.isFinished { throw Over() }
        if state.written + Int64(data.count) > length { throw WrongLength() }
        if state.count >= Self.most { return false }
        // Small pieces become larger ones, but not the first, which may be going out now.
        if state.kept.count > 1, let last = state.kept.last, last.count + data.count <= Self.piece {
          state.kept[state.kept.count - 1].append(data)
        } else {
          state.kept.append(data)
        }
        state.count += data.count
        state.written += Int64(data.count)
        return true
      }
      if isIn { break }
      room.wait()
    }
    queue.async { [weak self] in self?.feed() }
  }

  /// That was all of it.
  public func finish() throws {
    try state.withLock { state in
      if state.isOver { throw Over() }
      if state.written != length { throw WrongLength() }
      state.isFinished = true
    }
    queue.async { [weak self] in self?.feed() }
  }

  /// Bytes that went to the connection.
  public var taken: Int64 { state.withLock { $0.taken } }

  /// The connection has taken all there was and waits for more.
  public var isHungry: Bool { state.withLock { $0.output != nil && $0.count == 0 && !$0.isFinished && !$0.isOver } }

  /// Once. From then on bytes go out.
  func open() throws -> InputStream {
    var input: InputStream?, output: OutputStream?
    Stream.getBoundStreams(withBufferSize: Self.piece, inputStream: &input, outputStream: &output)
    guard let input, let output else { throw URLError(.cannotCreateFile) }
    let mouth = Mouth { [weak self] in self?.feed() } onEnd: { [weak self] in self?.end() }
    CFWriteStreamSetDispatchQueue(output as CFWriteStream, queue)
    output.delegate = mouth
    let box = Output(stream: output, mouth: mouth)
    state.withLock { $0.output = box }
    queue.async { box.stream.open() }
    return input
  }

  /// The request is over, however it went. Nobody is kept waiting.
  public func end() {
    let output = state.withLock { state -> Output? in
      state.isOver = true
      state.kept = []
      state.count = 0
      defer { state.output = nil }
      return state.output
    }
    room.signal()
    guard let output else { return }
    queue.async { Self.close(output) }
  }

  private static func close(_ output: Output) {
    output.stream.delegate = nil
    CFWriteStreamSetDispatchQueue(output.stream as CFWriteStream, nil)
    output.stream.close()
  }

  /// On the queue. The stream says when it has room again; that it might not costs a look now and then.
  private func feed() {
    while let output = state.withLock({ $0.output }) {
      if !output.stream.hasSpaceAvailable { return lookAgain() }
      let (next, isLast) = state.withLock { ($0.kept.first, $0.kept.isEmpty && $0.isFinished) }
      if isLast {
        state.withLock { ($0.output, $0.isOver) = (nil, true) }
        return Self.close(output)
      }
      guard let next else { return }
      let written = next.withUnsafeBytes { bytes -> Int in
        guard let start = bytes.bindMemory(to: UInt8.self).baseAddress else { return 0 }
        return output.stream.write(start, maxLength: min(bytes.count, Self.piece))
      }
      if written < 0 || (written == 0 && !next.isEmpty) { return }
      let hasRoom = state.withLock { state in
        guard !state.kept.isEmpty else { return false }
        if written == next.count { state.kept.removeFirst() } else { state.kept[0] = next.dropFirst(written) }
        let wasFull = state.count >= Self.most
        state.count -= written
        state.taken += Int64(written)
        return wasFull && state.count < Self.most
      }
      if hasRoom { room.signal() }
    }
  }

  private func lookAgain() {
    let isNew = state.withLock { state in
      defer { state.looksAgain = true }
      return !state.looksAgain
    }
    guard isNew else { return }
    queue.asyncAfter(deadline: .now() + .milliseconds(100)) { [weak self] in
      guard let self else { return }
      state.withLock { $0.looksAgain = false }
      feed()
    }
  }

  private final class Mouth: NSObject, StreamDelegate {
    private let onSpace: @Sendable () -> Void
    private let onEnd: @Sendable () -> Void

    init(onSpace: @escaping @Sendable () -> Void, onEnd: @escaping @Sendable () -> Void) {
      self.onSpace = onSpace
      self.onEnd = onEnd
    }

    /// On the queue.
    func stream(_: Stream, handle event: Stream.Event) {
      if event.contains(.hasSpaceAvailable) { onSpace() }
      if event.contains(.errorOccurred) || event.contains(.endEncountered) { onEnd() }
    }
  }
}

/// How an upload ended without an answer.
public struct UploadFailure: Error, Sendable {
  public enum Extent: Sendable {
    /// Nothing went out.
    case nothing
    /// Nothing went out: the network costs, and this must not go over one that does.
    case networkCosts
    /// The server may have all of it.
    case unknown
  }

  public let error: AppError
  public let extent: Extent
}

extension Wire {
  /// How long nothing may move. The server reads and stores for long after the last byte.
  static let uploadSilence = 300.0

  /// The system holds to it too, also while it runs and before the app hears of another network.
  static func restrict(_ request: inout URLRequest, onAnyNetwork: Bool) {
    request.allowsCellularAccess = onAnyNetwork
    request.allowsExpensiveNetworkAccess = onAnyNetwork
    request.allowsConstrainedNetworkAccess = onAnyNetwork
  }

  func upload(_ outgoing: Outgoing, _ body: UploadBody, onAnyNetwork: Bool, onSent: @escaping @Sendable (Int64) -> Void)
    async throws -> Answer
  {
    var (request, scope) = try request(outgoing)
    request.timeoutInterval = Self.uploadSilence
    request.httpBodyStream = try body.open()
    defer { body.end() }
    request.setValue("\(body.length)", forHTTPHeaderField: "Content-Length")
    Self.restrict(&request, onAnyNetwork: onAnyNetwork)
    let what = "\(outgoing.method) \(outgoing.url.path)"
    let flight = Flight(outgoing, upload: body, onSent: onSent)
    try launch(flight, outgoing, request, scope)
    let (data, response): (Data, HTTPURLResponse)
    do {
      (data, response) = try await withTaskCancellationHandler { try await flight.later.value() } onCancel: {
        flight.end(nil)
        body.end()
      }
    } catch let error as URLError {
      if error.networkUnavailableReason != nil, body.taken == 0 { throw UploadFailure(error: .offline, extent: .networkCosts) }
      let failure = failure(error, flight)
      log.warning("http", "\(what) failed", failure)
      throw failure
    }
    if let objection = scope?.guardian.answered(outgoing.url) { throw objection }
    log.write((200..<300).contains(response.statusCode) ? .debug : .warning, "http", "\(what) \(response.statusCode)", nil)
    return answer(data, response, outgoing, scope)
  }
}

extension ServerConnection {
  /// Sends `body` to the session's server, through the same gate as everything. Throws `UploadFailure`, or
  /// `CancellationError` when the caller is cancelled, which ends the request. Any status is the caller's to judge.
  public func upload(
    _ session: Session, _ path: [String], headers: [(String, String)], _ body: UploadBody, onAnyNetwork: Bool,
    onSent: @escaping @Sendable (Int64) -> Void = { _ in }
  ) async throws -> Answer {
    let ready: Ready
    do {
      ready = try await prepare(session)
    } catch let error as ServerUnavailable {
      throw UploadFailure(error: error.error, extent: .nothing)
    }
    var outgoing = Outgoing(url: ready.endpoint.appending(path).clean, method: "POST", scope: ready.scope, limit: Outgoing.small)
    outgoing.headers += headers
    // It fills the line, so a probe that gets no answer meanwhile proves nothing.
    countUploads(1)
    defer { countUploads(-1) }
    do {
      let answer = try await proceeding(outgoing.url, ready.active) {
        try await wire.upload(outgoing, body, onAnyNetwork: onAnyNetwork, onSent: onSent)
      }
      return try judge(answer, ready.active)
    } catch let error as ServerUnavailable {
      throw UploadFailure(error: error.error, extent: body.taken == 0 ? .nothing : .unknown)
    }
  }
}
