import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// What the server answered to a file the system sent, or that there is no answer.
public struct BackgroundAnswer: Sendable {
  public enum End: Sendable {
    /// `isServers` is false for what something else answered, such as a captive portal.
    case answered(code: Int, body: Data, isServers: Bool)
    /// It was taken back.
    case cancelled
    /// The server may have it.
    case unknown
  }

  public let id: String
  public let end: End

  public init(id: String, end: End) {
    self.id = id
    self.end = end
  }
}

public enum BackgroundEvent: Sendable {
  case answer(BackgroundAnswer)
  /// Nothing is left of what the process was woken for. The system is told by calling it, once everything is written down.
  case finished(@Sendable () -> Void)
}

/// Files the system sends while the app may not run. Each has an id that outlives the process.
public protocol BackgroundUploads: Sendable {
  /// Whether this session's server may be sent to without anybody looking.
  func canSend(_ session: Session) -> Bool

  /// False when it may not. The file stays until the end is known. Throws `AppError` when the server must not be asked now.
  func start(
    _ session: Session, id: String, path: [String], headers: [(String, String)], file: URL, onAnyNetwork: Bool
  ) async throws -> Bool

  /// What the system still has or has not said the end of, with how many bytes of it went out.
  func running() async -> [String: Int64]

  func cancel(_ ids: Set<String>) async

  /// For one reader. What ended while no process of the app ran comes first.
  func events() -> AsyncStream<BackgroundEvent>

  /// What the event with this id said is written down.
  func settled(_ id: String)
}

/// The system's background session. Nobody of the app is asked when it sends: not whether the network is still the one
/// the user approved, nor before it follows a redirect, which cannot be turned off there. So it is only used where neither can
/// tell anybody else the session's secrets: over https, without a client certificate, which it would have to be handed by a
/// process that is not there, and without a proxy that keeps sign-in cookies, which answers with redirects to its own pages
/// once they are old.
public final class SystemBackgroundUploads: BackgroundUploads {
  private struct State {
    var tasks: [String: URLSessionUploadTask] = [:]
    var bodies: [Int: Data] = [:]
    var unsettled = Set<String>()
    var completion: (@Sendable () -> Void)?
    /// The system said it had told everything before anybody waited for that.
    var isFinishedUnheard = false
  }

  private let connection: ServerConnection
  private let sessions: SessionManager
  private let certificates: (any ClientIdentities)?
  private let log: any AppLog
  private let state = Mutex(State())
  private let stream: AsyncStream<BackgroundEvent>
  private let post: AsyncStream<BackgroundEvent>.Continuation
  private let session: Mutex<URLSession?>

  /// Once per process, at its start: the system hands over what ended as soon as there is one with this name.
  public convenience init(
    _ name: String, _ connection: ServerConnection, _ sessions: SessionManager, _ certificates: (any ClientIdentities)?,
    log: any AppLog
  ) {
    self.init(connection, sessions, certificates, log: log) {
      let configuration = URLSessionConfiguration.background(withIdentifier: name)
      configuration.sessionSendsLaunchEvents = true
      // As soon as it may: the app has already decided that it should go now.
      configuration.isDiscretionary = false
      configuration.waitsForConnectivity = true
      return configuration
    }
  }

  /// The longest a file is tried. Then it is planned anew.
  static let longest = 86_400.0

  init(
    _ connection: ServerConnection, _ sessions: SessionManager, _ certificates: (any ClientIdentities)?, log: any AppLog,
    configuration: () -> URLSessionConfiguration
  ) {
    self.connection = connection
    self.sessions = sessions
    self.certificates = certificates
    self.log = log
    (stream, post) = AsyncStream<BackgroundEvent>.makeStream()
    session = Mutex(nil)
    let settings = configuration()
    settings.httpCookieStorage = nil
    settings.httpShouldSetCookies = false
    settings.httpCookieAcceptPolicy = .never
    settings.urlCredentialStorage = nil
    settings.urlCache = nil
    settings.timeoutIntervalForResource = Self.longest
    settings.timeoutIntervalForRequest = Wire.uploadSilence
    settings.httpMaximumConnectionsPerHost = 2
    // The app allows plain http, which turns off the system's own minimum.
    settings.tlsMinimumSupportedProtocolVersion = .TLSv12
    let made = URLSession(configuration: settings, delegate: Delegate(self), delegateQueue: nil)
    session.withLock { $0 = made }
  }

  /// For a test: the process is over.
  func invalidate() { session.withLock { $0 }?.invalidateAndCancel() }

  /// The system woke the app for its sake, and waits for `completion`. After a launch in the background this session is made only
  /// with the app's core, and the system may have finished telling before the app said it waits.
  public func woken(_ completion: @escaping @Sendable () -> Void) {
    let isFinished = state.withLock { state in
      defer { state.isFinishedUnheard = false }
      if !state.isFinishedUnheard { state.completion = completion }
      return state.isFinishedUnheard
    }
    if isFinished { post.yield(.finished(completion)) }
  }

  public func events() -> AsyncStream<BackgroundEvent> { stream }
  public func settled(_ id: String) { state.withLock { _ = $0.unsettled.remove(id) } }

  public func canSend(_ session: Session) -> Bool {
    guard sessions.active?.session == session, let endpoint = sessions.secret.flatMap({ ServerURL($0.endpoint) }) else { return false }
    return Self.canSend(
      endpoint, hasCertificate: certificates?.identity(endpoint.host, endpoint.port) != nil, hasCookies: connection.keepsCookies(endpoint))
  }

  static func canSend(_ endpoint: ServerURL, hasCertificate: Bool, hasCookies: Bool) -> Bool {
    (endpoint.isHTTPS || endpoint.isLoopback) && !hasCertificate && !hasCookies
  }

  public func start(
    _ session: Session, id: String, path: [String], headers: [(String, String)], file: URL, onAnyNetwork: Bool
  ) async throws -> Bool {
    guard canSend(session) else { return false }
    var request = try await connection.backgroundRequest(session, path, headers: headers)
    Wire.restrict(&request, onAnyNetwork: onAnyNetwork)
    let made = self.session.withLock { $0?.uploadTask(with: request, fromFile: file) }
    guard let task = made else { return false }
    task.taskDescription = id
    // Signed out while it was made: the hooks have cancelled what there was, and this was not there yet.
    let isLate = state.withLock { state in
      state.tasks[id] = task
      return sessions.active?.session != session
    }
    if isLate {
      state.withLock { _ = $0.tasks.removeValue(forKey: id) }
      task.cancel()
      throw AppError.unauthorized
    }
    task.resume()
    return true
  }

  public func running() async -> [String: Int64] {
    guard let session = session.withLock({ $0 }) else { return [:] }
    var out: [String: Int64] = [:]
    for task in await session.allTasks {
      if let id = task.taskDescription, task.state == .running || task.state == .suspended { out[id] = task.countOfBytesSent }
    }
    for id in state.withLock({ $0.unsettled }) where out[id] == nil { out[id] = .max }
    return out
  }

  public func cancel(_ ids: Set<String>) async {
    guard !ids.isEmpty, let session = session.withLock({ $0 }) else { return }
    for task in await session.allTasks { if let id = task.taskDescription, ids.contains(id) { task.cancel() } }
  }

  // What the system says

  fileprivate func received(_ task: URLSessionTask, _ data: Data) {
    let isTooMuch = state.withLock { state in
      let have = state.bodies[task.taskIdentifier]?.count ?? 0
      if have + data.count > Outgoing.small { return true }
      state.bodies[task.taskIdentifier, default: Data()].append(data)
      return false
    }
    if isTooMuch { task.cancel() }
  }

  fileprivate func ended(_ task: URLSessionTask, _ error: (any Error)?) {
    let body = state.withLock { state in
      if let id = task.taskDescription {
        state.tasks[id] = nil
        state.unsettled.insert(id)
      }
      return state.bodies.removeValue(forKey: task.taskIdentifier) ?? Data()
    }
    guard let id = task.taskDescription else { return }
    let end = Self.end(task.response as? HTTPURLResponse, task.originalRequest?.url, body, error)
    log.write(.info, "http", "a file of the background session: \(Self.word(end))", nil)
    post.yield(.answer(BackgroundAnswer(id: id, end: end)))
  }

  private static func word(_ end: BackgroundAnswer.End) -> String {
    switch end {
    case let .answered(code, _, isServers): isServers ? "\(code)" : "\(code), not the server's"
    case .cancelled: "cancelled"
    case .unknown: "no answer"
    }
  }

  static func end(_ response: HTTPURLResponse?, _ asked: URL?, _ body: Data, _ error: (any Error)?) -> BackgroundAnswer.End {
    if let error = error as? URLError { return error.code == .cancelled ? .cancelled : .unknown }
    guard error == nil, let response else { return .unknown }
    let type = response.value(forHTTPHeaderField: "Content-Type")?.lowercased() ?? ""
    let came = response.url.flatMap { ServerURL($0.absoluteString) }, meant = asked.flatMap { ServerURL($0.absoluteString) }
    let isHere = came.flatMap { came in meant.map { came.sameOrigin($0) } } ?? false
    let isPage = type.hasPrefix("text/html") && response.statusCode != 413
    return .answered(
      code: response.statusCode, body: body, isServers: isHere && !isPage && response.statusCode != 511
        && !(502...504).contains(response.statusCode))
  }

  func finishedEvents() {
    let completion = state.withLock { state in
      defer { state.completion = nil }
      state.isFinishedUnheard = state.completion == nil
      return state.completion
    }
    if let completion { post.yield(.finished(completion)) }
  }

  private final class Delegate: NSObject, URLSessionDataDelegate {
    private weak let owner: SystemBackgroundUploads?
    init(_ owner: SystemBackgroundUploads) { self.owner = owner }

    func urlSession(_: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) { owner?.received(dataTask, data) }
    func urlSession(_: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) { owner?.ended(task, error) }
    func urlSessionDidFinishEvents(forBackgroundURLSession _: URLSession) { owner?.finishedEvents() }

    /// Only asked while the process lives, and not of a background session, but whoever asks is told no.
    func urlSession(
      _: URLSession, task _: URLSessionTask, willPerformHTTPRedirection _: HTTPURLResponse, newRequest _: URLRequest,
      completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) { completionHandler(nil) }
  }
}

extension ServerConnection {
  /// The request as every other one of the session is made, through the same gate. Throws `AppError`.
  func backgroundRequest(_ session: Session, _ path: [String], headers: [(String, String)]) async throws -> URLRequest {
    do {
      let ready = try await prepare(session)
      var outgoing = Outgoing(url: ready.endpoint.appending(path).clean, method: "POST", scope: ready.scope, limit: Outgoing.small)
      outgoing.headers += headers
      let (request, scope) = try wire.request(outgoing)
      if let objection = scope?.guardian.objection(outgoing.url, nil) { throw objection }
      return request
    } catch let error as ServerUnavailable {
      throw error.error
    }
  }

  func keepsCookies(_ endpoint: ServerURL) -> Bool { cookies?.epoch().load(endpoint).isEmpty == false }
}
