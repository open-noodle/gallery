import CoreHTTP
import Foundation
import Synchronization

/// A hand-over's background session, as the app joins it.
public protocol ShareSession: Sendable {
  /// The forms the system still has.
  func running() async -> Set<String>
  /// The system woke the app for it and waits for `done`.
  func woken(_ done: @escaping @Sendable () -> Void)
  /// The process lets go of it; what runs goes on.
  func release()
  func cancel()
}

/// One hand-over's background session (spec 7: "the share extension uploads without opening the app"). The extension starts
/// it; the system sends while neither runs and wakes the app with the same name when it is done. Whichever process hears an
/// answer writes it next to the form, and the app's journal takes it from there.
///
/// It carries only the upload key, never the account's token, and goes only where the app's own background session would:
/// https without a client certificate or proxy cookies. The system follows redirects here without asking, so the key may go
/// along; it can upload and nothing else.
public final class ShareSender: ShareSession {
  private struct State {
    var bodies: [Int: Data] = [:]
    var session: URLSession?
    var onFinished: (@Sendable () -> Void)?
  }

  public let id: String
  private let inbox: ShareInbox
  private let onSent: @Sendable (_ file: String, _ sent: Int64) -> Void
  private let onEnded: @Sendable (_ file: String) -> Void
  private let state = Mutex(State())

  public static func name(_ base: String, _ share: String) -> String { "\(base).share.\(share)" }

  /// The share's id, if `name` is one of these sessions.
  public static func share(of name: String, _ base: String) -> String? {
    guard name.hasPrefix("\(base).share.") else { return nil }
    let id = String(name.dropFirst(base.count + 7))
    return UUID(uuidString: id)?.uuidString == id ? id : nil
  }

  /// Joins the session of that name, which hands over what it heard while nobody listened.
  public init(
    base: String, share: String, group: String?, inbox: ShareInbox,
    onSent: @escaping @Sendable (String, Int64) -> Void = { _, _ in }, onEnded: @escaping @Sendable (String) -> Void = { _ in }
  ) {
    id = share
    self.inbox = inbox
    self.onSent = onSent
    self.onEnded = onEnded
    let settings = URLSessionConfiguration.background(withIdentifier: Self.name(base, share))
    settings.sharedContainerIdentifier = group
    settings.sessionSendsLaunchEvents = true
    settings.isDiscretionary = false
    settings.waitsForConnectivity = true
    settings.httpCookieStorage = nil
    settings.httpShouldSetCookies = false
    settings.httpCookieAcceptPolicy = .never
    settings.urlCredentialStorage = nil
    settings.urlCache = nil
    settings.timeoutIntervalForResource = 86_400
    settings.timeoutIntervalForRequest = 300
    settings.tlsMinimumSupportedProtocolVersion = .TLSv12
    let session = URLSession(configuration: settings, delegate: Delegate(self), delegateQueue: nil)
    state.withLock { $0.session = session }
  }

  /// Whether the extension may send to this address at all. A plain http server on the loopback is a test's.
  public static func canSend(_ endpoint: String) -> Bool {
    guard let url = ServerURL(endpoint) else { return false }
    return (url.isHTTPS || url.isLoopback) && url.user.isEmpty && url.password.isEmpty
  }

  /// Every form of `manifest`, to `grant`'s server with `key`. False when nothing could be handed to the system.
  public func send(_ manifest: ShareManifest, _ grant: ShareGrant, _ key: ShareKey, identity: [(String, String)]) -> Bool {
    guard Self.canSend(grant.endpoint), let server = ServerURL(grant.endpoint),
          let url = URL(string: server.appending(["assets"]).clean.text), let session = state.withLock({ $0.session })
    else { return false }
    for item in manifest.items {
      var request = URLRequest(url: url)
      request.httpMethod = "POST"
      for (name, value) in identity { request.setValue(value, forHTTPHeaderField: name) }
      for header in key.headers { request.setValue(header.value, forHTTPHeaderField: header.name) }
      request.setValue(key.secret, forHTTPHeaderField: "x-api-key")
      request.setValue(item.sha1, forHTTPHeaderField: "x-immich-checksum")
      request.setValue(manifest.contentType, forHTTPHeaderField: "Content-Type")
      let task = session.uploadTask(with: request, fromFile: inbox.form(manifest.id, item))
      task.taskDescription = item.file
      task.resume()
    }
    return true
  }

  public func running() async -> Set<String> {
    guard let session = state.withLock({ $0.session }) else { return [] }
    return Set(await session.allTasks.filter { $0.state == .running || $0.state == .suspended }.compactMap(\.taskDescription))
  }

  public func cancel() {
    state.withLock { $0.session }?.invalidateAndCancel()
  }

  public func release() { state.withLock { $0.session }?.finishTasksAndInvalidate() }

  public func woken(_ done: @escaping @Sendable () -> Void) { state.withLock { $0.onFinished = done } }

  // What the system says

  fileprivate func received(_ task: URLSessionTask, _ data: Data) {
    let isTooMuch = state.withLock { state in
      if (state.bodies[task.taskIdentifier]?.count ?? 0) + data.count > 64 * 1024 { return true }
      state.bodies[task.taskIdentifier, default: Data()].append(data)
      return false
    }
    if isTooMuch { task.cancel() }
  }

  fileprivate func sent(_ task: URLSessionTask, _ bytes: Int64) {
    if let file = task.taskDescription { onSent(file, bytes) }
  }

  fileprivate func ended(_ task: URLSessionTask, _ error: (any Error)?) {
    let body = state.withLock { $0.bodies.removeValue(forKey: task.taskIdentifier) } ?? Data()
    guard let file = task.taskDescription else { return }
    let code = error == nil ? Self.code(task.response as? HTTPURLResponse, task.originalRequest?.url) : nil
    // Nobody may write it any more once the app removed the hand-over.
    try? inbox.write(ShareOutcome(code: code, body: body), id, file: file)
    onEnded(file)
  }

  /// Only the server's own answer counts: not one from another origin, a portal's page or a gateway's.
  static func code(_ response: HTTPURLResponse?, _ asked: URL?) -> Int? {
    guard let response, let came = response.url.flatMap({ ServerURL($0.absoluteString) }),
          let meant = asked.flatMap({ ServerURL($0.absoluteString) }), came.sameOrigin(meant)
    else { return nil }
    let type = response.value(forHTTPHeaderField: "Content-Type")?.lowercased() ?? ""
    if type.hasPrefix("text/html") || response.statusCode == 511 || (502...504).contains(response.statusCode) { return nil }
    return response.statusCode
  }

  fileprivate func finishedEvents() {
    let done = state.withLock { state in
      defer { state.onFinished = nil }
      return state.onFinished
    }
    done?()
  }

  private final class Delegate: NSObject, URLSessionDataDelegate {
    private weak let owner: ShareSender?
    init(_ owner: ShareSender) { self.owner = owner }

    func urlSession(_: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) { owner?.received(dataTask, data) }
    func urlSession(_: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) { owner?.ended(task, error) }
    func urlSessionDidFinishEvents(forBackgroundURLSession _: URLSession) { owner?.finishedEvents() }
    func urlSession(
      _: URLSession, task: URLSessionTask, didSendBodyData _: Int64, totalBytesSent: Int64, totalBytesExpectedToSend _: Int64
    ) { owner?.sent(task, totalBytesSent) }

    /// Only asked while a process lives, and not of a background session, but whoever asks is told no.
    func urlSession(
      _: URLSession, task _: URLSessionTask, willPerformHTTPRedirection _: HTTPURLResponse, newRequest _: URLRequest,
      completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) { completionHandler(nil) }
  }
}
