import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// An answer's body as it arrives. While nobody asks for more, no more than about `most` is taken from the network, and the
/// server waits. Must be read to its end or cancelled.
public final class BodyStream: Sendable {
  private struct State {
    weak var task: URLSessionTask?
    var waiting: CheckedContinuation<Data?, any Error>?
    var pieces: [Data] = []
    var count = 0
    var isHeld = false
    var end: Result<Data?, any Error>?
  }

  private static let most = 1 << 20
  private static let enough = 1 << 18
  private let state = Mutex(State())

  /// Ends the request too.
  public func cancel() { state.withLock { $0.task }?.cancel() }

  func start(_ task: URLSessionTask) { state.withLock { $0.task = task } }

  func received(_ data: Data) {
    let waiting = state.withLock { state -> CheckedContinuation<Data?, any Error>? in
      if let waiting = state.waiting {
        state.waiting = nil
        return waiting
      }
      state.pieces.append(data)
      state.count += data.count
      if state.count >= Self.most, !state.isHeld {
        state.isHeld = true
        state.task?.suspend()
      }
      return nil
    }
    waiting?.resume(returning: data)
  }

  func finished(_ error: (any Error)?) {
    let end: Result<Data?, any Error> = error.map { .failure($0) } ?? .success(nil)
    let waiting = state.withLock { state -> CheckedContinuation<Data?, any Error>? in
      state.end = end
      defer { state.waiting = nil }
      return state.waiting
    }
    waiting?.resume(with: end)
  }

  /// What has come since, once there is something. Nil at the end. For one caller at a time.
  public func next() async throws -> Data? {
    try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { caller in
        let now = state.withLock { state -> Result<Data?, any Error>? in
          if Task.isCancelled { return .failure(CancellationError()) }
          guard let piece = state.pieces.first else {
            if state.end == nil { state.waiting = caller }
            return state.end
          }
          state.pieces.removeFirst()
          state.count -= piece.count
          if state.isHeld, state.count <= Self.enough {
            state.isHeld = false
            state.task?.resume()
          }
          return .success(piece)
        }
        if let now { caller.resume(with: now) }
      }
    } onCancel: {
      cancel()
      let waiting = state.withLock { state in
        defer { state.waiting = nil }
        return state.waiting
      }
      waiting?.resume(throwing: CancellationError())
    }
  }
}

extension Wire {
  /// An answer whose body is read while it comes, for as long as that takes. `watch` ends when the answer begins.
  func stream(_ outgoing: Outgoing, watch: Watch?) async throws -> (Answer, BodyStream) {
    let what = "\(outgoing.method) \(outgoing.url.path)"
    var (request, scope) = try request(outgoing)
    // How long a pause may be is the reader's to judge.
    request.timeoutInterval = 7 * 86_400
    let body = BodyStream()
    let flight = Flight(outgoing, into: body)
    try launch(flight, outgoing, request, scope)
    if let watch { flight.watched(watch { flight.end(.gaveUp) }) }
    defer { flight.unwatch() }
    let response: HTTPURLResponse
    do {
      (_, response) = try await withTaskCancellationHandler { try await flight.later.value() } onCancel: { flight.end(nil) }
    } catch let error as URLError {
      log.warning("http", "\(what) failed", error)
      throw failure(error, flight)
    }
    if let objection = scope?.guardian.answered(outgoing.url) {
      body.cancel()
      throw objection
    }
    scope?.cookies?.save(outgoing.url, response)
    log.write((200..<300).contains(response.statusCode) ? .debug : .warning, "http", "\(what) \(response.statusCode)", nil)
    return (answer(Data(), response, outgoing), body)
  }
}

extension ServerConnection {
  /// The body of a successful answer, read while it comes. Throws `AppError` until it begins.
  public func stream(_ session: Session, _ request: ApiRequest, accept: String) async throws -> BodyStream {
    do {
      let ready = try await prepare(session)
      var outgoing = Outgoing(
        url: ready.endpoint.appending(request.path, query: request.query).clean, method: request.method, body: request.body,
        scope: ready.scope
      )
      outgoing.headers = [("Accept", accept), ("Content-Type", "application/json")]
      let (answer, body) = try await proceeding(outgoing.url, ready.active) { try await wire.stream(outgoing, watch: reach?.watch) }
      do {
        let judged = try judge(answer, ready.active)
        if (200..<300).contains(judged.code) { return body }
        // What an error says about itself is short.
        var said = Data()
        while said.count < 64 * 1024, let piece = try await body.next() { said.append(piece) }
        throw judged.isRedirect ? .unreachable : AppError(code: judged.code, body: said)
      } catch {
        body.cancel()
        throw error
      }
    } catch let error as ServerUnavailable {
      throw error.error
    } catch is URLError {
      throw network.isConnected ? AppError.unreachable : AppError.offline
    }
  }
}
