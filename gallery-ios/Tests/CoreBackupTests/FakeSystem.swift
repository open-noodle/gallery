@testable import CoreAPI
@testable import CoreBackup
@testable import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// The system's background session: it has files and sends them when the test says so, whatever becomes of the process. The
/// requests are the real ones.
final class FakeSystem: BackgroundUploads {
  struct File: Sendable {
    let request: URLRequest
    let url: URL
    let onAnyNetwork: Bool
    var sent: Int64 = 0
  }

  private struct State {
    var connection: ServerConnection?
    var files: [String: File] = [:]
    var unsettled = Set<String>()
    /// What ended while no process listened.
    var early: [BackgroundEvent] = []
    var post: AsyncStream<BackgroundEvent>.Continuation?
    var canSend = true
    var cancelled: [String] = []
    var onStart: (@Sendable () async throws -> Void)?
  }

  private let state = Mutex(State())

  func begin(_ connection: ServerConnection) {
    state.withLock {
      $0.connection = connection
      $0.post = nil
      // What an earlier process heard is not said again.
      $0.unsettled = []
    }
  }

  var files: [String: File] { state.withLock { $0.files } }
  var cancelled: [String] { state.withLock { $0.cancelled } }
  func allow(_ can: Bool) { state.withLock { $0.canSend = can } }
  func onStart(_ body: (@Sendable () async throws -> Void)?) { state.withLock { $0.onStart = body } }
  func moved(_ id: String, _ bytes: Int64) { state.withLock { $0.files[id]?.sent = bytes } }
  /// As after a restart of the device, or when the user swiped the app away.
  func forget() { state.withLock { $0.files = [:] } }

  func canSend(_: Session) -> Bool { state.withLock { $0.canSend } }

  func start(
    _ session: Session, id: String, path: [String], headers: [(String, String)], file: URL, onAnyNetwork: Bool
  ) async throws -> Bool {
    guard canSend(session) else { return false }
    if let onStart = state.withLock({ $0.onStart }) { try await onStart() }
    guard let connection = state.withLock({ $0.connection }) else { return false }
    var request = try await connection.backgroundRequest(session, path, headers: headers)
    Wire.restrict(&request, onAnyNetwork: onAnyNetwork)
    let made = request
    state.withLock { $0.files[id] = File(request: made, url: file, onAnyNetwork: onAnyNetwork) }
    return true
  }

  func running() async -> [String: Int64] {
    state.withLock { state in
      var out = state.files.mapValues(\.sent)
      for id in state.unsettled { out[id] = .max }
      return out
    }
  }

  func cancel(_ ids: Set<String>) async {
    for id in ids where state.withLock({ $0.files.removeValue(forKey: id) }) != nil {
      state.withLock { $0.cancelled.append(id) }
      end(id, .cancelled)
    }
  }

  func events() -> AsyncStream<BackgroundEvent> {
    let (stream, post) = AsyncStream<BackgroundEvent>.makeStream()
    // Under the lock, so that nothing told meanwhile goes before what waited: a `finished` must come after the answers.
    state.withLock { state in
      state.post = post
      state.early.forEach { post.yield($0) }
      state.early = []
    }
    return stream
  }

  func settled(_ id: String) { state.withLock { _ = $0.unsettled.remove(id) } }

  private func tell(_ event: BackgroundEvent) {
    let post = state.withLock { state in
      if state.post == nil { state.early.append(event) }
      return state.post
    }
    post?.yield(event)
  }

  private func end(_ id: String, _ end: BackgroundAnswer.End) {
    state.withLock { _ = $0.unsettled.insert(id) }
    tell(.answer(BackgroundAnswer(id: id, end: end)))
  }

  /// Sends all it has. `heard` false: the answer is lost.
  func send(heard: Bool = true) async {
    for (id, file) in files.sorted(by: { $0.key < $1.key }) {
      let result = try? await URLSession.shared.upload(for: file.request, fromFile: file.url)
      guard state.withLock({ $0.files.removeValue(forKey: id) }) != nil else { continue }
      if let (data, response) = result, heard {
        end(id, SystemBackgroundUploads.end(response as? HTTPURLResponse, file.request.url, data, nil))
      } else {
        end(id, .unknown)
      }
    }
  }

  /// It woke the app and waits until it has heard everything.
  func finish() async {
    await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
      tell(.finished { done.resume() })
    }
  }
}
