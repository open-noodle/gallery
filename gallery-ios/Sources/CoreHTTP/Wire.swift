import CoreAPI
import CoreModel
import Foundation
import Security
import Synchronization

/// Who this app says it is. `x-gallery-app` makes a Gallery server answer as Gallery and not as the Immich it is based on
/// (`server/src/gallery/utils/client-version.ts`); the user agent has the form the server reads the app version from; the
/// device headers fill the sessions list.
public struct ClientIdentity: Sendable {
  public let headers: [(String, String)]

  public init(version: String, deviceModel: String) {
    let model = String(deviceModel.filter { ("\u{20}"..."\u{7E}").contains($0) }).trimmingCharacters(in: .whitespaces)
    headers = [
      ("x-gallery-app", version), ("User-Agent", "immich-ios/\(version)"),
      ("deviceModel", model.isEmpty ? "Unknown" : model), ("deviceType", "iOS"),
    ]
  }
}

/// What one request may carry, and to which server, so a token can neither change under a request nor reach another origin.
/// `guardian` is asked in the moment the request is handed over.
package struct RequestScope: Sendable {
  let server: ServerURL
  var headers: [CustomHeader] = []
  var token: String?
  /// The cookies of one time between two clearings.
  var cookies: ProxyCookies.Epoch?
  var guardian = Guardian.none

  func apply(_ request: inout URLRequest, _ url: ServerURL) {
    // Checked when they are entered, too.
    let sent = headers.filter(\.canBeSent)
    for header in sent where header.name.lowercased() != "cookie" { request.setValue(header.value, forHTTPHeaderField: header.name) }
    if !server.user.isEmpty || !server.password.isEmpty {
      let pair = Data("\(server.user):\(server.password)".utf8).base64EncodedString()
      request.setValue("Basic \(pair)", forHTTPHeaderField: "Authorization")
    }
    var all = [String]()
    if let kept = cookies?.load(url), !kept.isEmpty { all.append(kept.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")) }
    if let own = sent.first(where: { $0.name.lowercased() == "cookie" }) { all.append(own.value) }
    if let token, CookieText.isValue(token) { all.append("immich_access_token=\(token); immich_auth_type=password; immich_is_authenticated=true") }
    if !all.isEmpty { request.setValue(all.joined(separator: "; "), forHTTPHeaderField: "Cookie") }
  }
}

extension RequestScope: CustomStringConvertible, CustomReflectable {
  package var description: String { "RequestScope(\(server))" }
  package var customMirror: Mirror { Mirror(self, children: ["server": server]) }
}

/// A cookie's value (RFC 6265): nothing that ends it or begins another.
package enum CookieText {
  package static func isValue(_ text: String) -> Bool {
    !text.isEmpty && text.utf8.allSatisfy { (0x21...0x7E).contains($0) && ![0x22, 0x2C, 0x3B, 0x5C].contains($0) }
  }
}

struct Outgoing: Sendable, CustomReflectable {
  var url: ServerURL
  var method = "GET"
  var headers = [("Accept", "application/json")]
  var body: Data?
  var scope: RequestScope?
  /// The machine it is for, whatever else the name means by then.
  var pinned: IPAddress?
  /// For the whole answer, in seconds.
  var deadline: Double?
  /// Of the answer's body, as it is after decompression.
  var limit = Outgoing.data

  /// An answer of one thing, of many, and of one picture. Larger ones are nobody's.
  static let small = 1_000_000, data = 128_000_000, media = 256_000_000

  var customMirror: Mirror { Mirror(self, children: ["method": method, "url": url]) }
}

/// A whole answer.
public struct Answer: Sendable {
  public let code: Int
  public let body: Data
  let url: ServerURL
  let response: HTTPURLResponse
  /// It is not the server's, such as a captive portal's or a proxy's sign-in page. Too large a body is refused by proxies with
  /// a page, too.
  let isForeign: Bool

  var isRedirect: Bool { (300..<400).contains(code) && code != 304 && response.value(forHTTPHeaderField: "Location") != nil }
  var redirect: ServerURL? { isRedirect ? response.value(forHTTPHeaderField: "Location").flatMap(url.resolve) : nil }

  /// Nil for anything but a JSON object of the server's.
  var json: [String: Any]? { isForeign ? nil : parsedJSON(body) as? [String: Any] }
  func text(_ name: String) -> String? { json?[name] as? String }

  /// A 401 of the server itself, which numbers what it answers: in a header (`x-immich-cid` on Immich 2), before 5.0 in the body. A gateway's in front of it
  /// may be JSON with a message, too, and one that takes the header away leaves the server's own words.
  var isServersRefusal: Bool {
    guard code == 401, let json, let message = json["message"] as? String else { return false }
    return message == "Invalid user token" || ["X-Correlation-ID", "x-immich-cid"].contains { response.value(forHTTPHeaderField: $0) != nil }
      || json["correlationId"] is String
  }
}

/// The only place with a `URLSession`. It keeps no cookie, no password and no answer, follows no redirect, and shows the client
/// certificate to its own server alone. After a network change it goes on with a new session object, because the socket a
/// request uses cannot be seen; what was under way over plain http ends with the old one.
public final class Wire: Sendable {
  private struct Open {
    var session: URLSession
    var flights: Flights
  }

  private let identity: ClientIdentity
  let log: any AppLog
  private let certificates: (any ClientIdentities)?
  private let network: any NetworkState
  private let configure: @Sendable (URLSessionConfiguration) -> Void
  private let anchors: Anchors
  private let open: Mutex<Open>
  private let family: Family

  /// Every wire made from one another.
  private final class Family: Sendable {
    private struct Member { weak var wire: Wire? }
    private let members = Mutex<[Member]>([])
    func add(_ wire: Wire) { members.withLock { $0 = $0.filter { $0.wire != nil } + [Member(wire: wire)] } }
    var all: [Wire] { members.withLock { $0 }.compactMap(\.wire) }
  }

  struct Anchors: @unchecked Sendable {  // SecCertificate never changes.
    var certificates: [SecCertificate] = []
  }

  public convenience init(_ identity: ClientIdentity, _ log: any AppLog, _ certificates: any ClientIdentities, _ network: any NetworkState) {
    self.init(identity, log, certificates, network, anchors: Anchors()) { _ in }
  }

  /// `anchors` are trusted besides the system's.
  convenience init(
    _ identity: ClientIdentity, _ log: any AppLog, _ certificates: (any ClientIdentities)?, _ network: any NetworkState,
    anchors: Anchors, configure: @escaping @Sendable (URLSessionConfiguration) -> Void
  ) { self.init(identity, log, certificates, network, anchors, configure, Family()) }

  private init(
    _ identity: ClientIdentity, _ log: any AppLog, _ certificates: (any ClientIdentities)?, _ network: any NetworkState,
    _ anchors: Anchors, _ configure: @escaping @Sendable (URLSessionConfiguration) -> Void, _ family: Family
  ) {
    self.family = family
    self.identity = identity
    self.log = log
    self.certificates = certificates
    self.network = network
    self.anchors = anchors
    self.configure = configure
    open = Mutex(Self.make(certificates, anchors, configure))
    family.add(self)
    network.onChange { [weak self] in self?.renew(ending: \.isExposed) }
  }

  deinit { open.withLock { $0.session.invalidateAndCancel() } }

  /// One more of the same, with connections of its own.
  public func another() -> Wire { Wire(identity, log, certificates, network, anchors, configure, family) }

  private static func make(
    _ certificates: (any ClientIdentities)?, _ anchors: Anchors, _ configure: @Sendable (URLSessionConfiguration) -> Void
  ) -> Open {
    let configuration = URLSessionConfiguration.ephemeral
    configuration.httpCookieStorage = nil
    configuration.httpShouldSetCookies = false
    configuration.httpCookieAcceptPolicy = .never
    configuration.urlCredentialStorage = nil
    configuration.urlCache = nil
    configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
    configuration.waitsForConnectivity = false
    configuration.httpMaximumConnectionsPerHost = 16
    // The app allows plain http, which turns off the system's own minimum.
    configuration.tlsMinimumSupportedProtocolVersion = .TLSv12
    configure(configuration)
    let flights = Flights(certificates, anchors)
    return Open(session: URLSession(configuration: configuration, delegate: flights, delegateQueue: nil), flights: flights)
  }

  /// No connection there is will be used again.
  public func reconnect() { renew { _ in false } }

  /// Nothing under way goes on.
  func endAll() { renew { _ in true } }

  /// The process may be suspended now. What it would find broken when it goes on, perhaps on another network, must not be sent
  /// again before anyone looked. Of every wire of the app, sign-in's too.
  func endWhatIsSentAgain() { family.all.forEach { $0.renew { $0.isExposed && $0.isSentAgain } } }

  private func renew(ending ends: @Sendable (Flight) -> Bool) {
    let old = open.withLock { open in
      defer { open = Self.make(certificates, anchors, configure) }
      return open
    }
    old.flights.end(where: ends)
    old.session.finishTasksAndInvalidate()
  }

  /// Starts with what gives the request up, and returns what ends the watch: that is when the answer begins, because a large
  /// one takes its time.
  typealias Watch = @Sendable (_ giveUp: @escaping @Sendable () -> Void) -> @Sendable () -> Void

  func send(_ outgoing: Outgoing, watch: Watch? = nil) async throws -> Answer {
    let what = "\(outgoing.method) \(outgoing.url.path)"
    let start = ContinuousClock.now
    func millis() -> Int { Int((ContinuousClock.now - start) / .milliseconds(1)) }
    do {
      let answer = try await exchange(outgoing, watch)
      log.write((200..<300).contains(answer.code) ? .debug : .warning, "http", "\(what) \(answer.code) \(millis()) ms", nil)
      return answer
    } catch is CancellationError {
      throw CancellationError()
    } catch {
      log.warning("http", "\(what) failed after \(millis()) ms: \(error)")
      throw error
    }
  }

  func request(_ outgoing: Outgoing) throws -> (URLRequest, RequestScope?) {
    var target = outgoing.url
    if let pinned = outgoing.pinned { target.host = pinned.text }
    guard let url = target.url else { throw unavailable("no such address") }
    var request = URLRequest(url: url, timeoutInterval: 60)
    request.httpMethod = outgoing.method
    request.httpBody = outgoing.body
    request.httpShouldHandleCookies = false
    for (name, value) in outgoing.headers + identity.headers { request.setValue(value, forHTTPHeaderField: name) }
    let scope = outgoing.scope.flatMap { $0.server.sameOrigin(outgoing.url) ? $0 : nil }
    scope?.apply(&request, outgoing.url)
    if outgoing.pinned != nil {
      let standard = outgoing.url.port == (outgoing.url.isHTTPS ? 443 : 80)
      request.setValue(outgoing.url.host + (standard ? "" : ":\(outgoing.url.port)"), forHTTPHeaderField: "Host")
    }
    return (request, scope)
  }

  private func exchange(_ outgoing: Outgoing, _ watch: Watch?) async throws -> Answer {
    let (request, scope) = try request(outgoing)
    let flight = Flight(outgoing)
    try launch(flight, outgoing, request, scope)
    let deadline = outgoing.deadline.map { seconds in
      Task {
        try await Task.sleep(for: .seconds(seconds))
        flight.end(.timedOut)
      }
    }
    if let watch { flight.watched(watch { flight.end(.gaveUp) }) }
    defer {
      deadline?.cancel()
      flight.unwatch()
    }
    let (data, response): (Data, HTTPURLResponse)
    do {
      (data, response) = try await withTaskCancellationHandler { try await flight.later.value() } onCancel: { flight.end(nil) }
    } catch is CancellationError {
      throw CancellationError()
    } catch let error as URLError {
      throw failure(error, flight)
    }
    if let objection = scope?.guardian.answered(outgoing.url) { throw objection }
    return answer(data, response, outgoing, scope)
  }

  func launch(_ flight: Flight, _ outgoing: Outgoing, _ request: URLRequest, _ scope: RequestScope?) throws {
    // In the lock a change of the network waits until the request is with the old session, which it then ends.
    try open.withLock { open in
      let before = network.use
      if let objection = scope?.guardian.objection(outgoing.url, outgoing.pinned) { throw objection }
      let task = open.session.dataTask(with: confined(request, outgoing, to: before.and(network.use)))
      open.flights.add(flight, task)
      task.resume()
    }
  }

  /// What is secret and goes over plain http may be repeated only over the kind of network it was sent on: that one was
  /// verified. Wi-Fi gives way to the phone network within milliseconds, and the system does so by itself where Wi-Fi is weak.
  func confined(_ request: URLRequest, _ outgoing: Outgoing, to use: NetworkUse) -> URLRequest {
    if outgoing.scope == nil || outgoing.url.isHTTPS || outgoing.url.isLoopback { return request }
    var request = request
    // What the request itself must not use stays out, whatever is in use.
    request.allowsCellularAccess = request.allowsCellularAccess && use.isCellular
    request.allowsExpensiveNetworkAccess = request.allowsExpensiveNetworkAccess && use.isExpensive
    request.allowsConstrainedNetworkAccess = request.allowsConstrainedNetworkAccess && use.isConstrained
    return request
  }

  func failure(_ error: URLError, _ flight: Flight) -> ServerUnavailable {
    switch flight.ending {
    case .networkChanged: unavailable("the network changed")
    case .timedOut, .gaveUp: unavailable("no answer in time", .timedOut)
    case .tooLarge: unavailable("too large an answer")
    case nil: unavailable("no answer", error.code, isHandshake: flight.isHandshake(error.code))
    }
  }

  func answer(_ data: Data, _ response: HTTPURLResponse, _ outgoing: Outgoing, _ scope: RequestScope?) -> Answer {
    let type = response.value(forHTTPHeaderField: "Content-Type")?.lowercased() ?? ""
    let came = response.url.flatMap { ServerURL($0.absoluteString) }
    var meant = outgoing.url.clean
    if let pinned = outgoing.pinned { meant.host = pinned.text }
    let isForeign = (type.hasPrefix("text/html") && response.statusCode != 413) || response.statusCode == 511 || came?.sameOrigin(meant) != true
    if !isForeign { scope?.cookies?.save(outgoing.url, response) }
    return Answer(code: response.statusCode, body: data, url: outgoing.url, response: response, isForeign: isForeign)
  }

  /// A web socket. Its handshake follows no redirect, like everything else.
  func socket(_ outgoing: Outgoing) throws -> EventSocket {
    let (request, scope) = try request(outgoing)
    return try open.withLock { open in
      let before = network.use
      if let objection = scope?.guardian.objection(outgoing.url, outgoing.pinned) { throw objection }
      let task = open.session.webSocketTask(with: confined(request, outgoing, to: before.and(network.use)))
      let flight = Flight(outgoing)
      open.flights.add(flight, task)
      task.resume()
      return EventSocket(task, opened: flight)
    }
  }

  private func unavailable(_ why: String, _ cause: URLError.Code? = nil, isHandshake: Bool = false) -> ServerUnavailable {
    ServerUnavailable(error: network.isConnected ? .unreachable : .offline, why: why, cause: cause, isHandshake: isHandshake)
  }
}

/// Text in both directions, until either side ends it.
public final class EventSocket: Sendable {
  private let task: URLSessionWebSocketTask
  private let opened: Flight

  init(_ task: URLSessionWebSocketTask, opened: Flight) {
    self.task = task
    self.opened = opened
  }

  /// Returns when the handshake is done, and fails when there was none.
  public func open() async throws { _ = try await opened.later.value() }
  public func send(_ text: String) async throws { try await task.send(.string(text)) }

  /// Nil for what is no text.
  public func receive() async throws -> String? {
    if case let .string(text) = try await task.receive() { text } else { nil }
  }

  public func close() { task.cancel(with: .goingAway, reason: nil) }
}

/// A request on its way.
final class Flight: Sendable {
  enum Ending { case networkChanged, timedOut, gaveUp, tooLarge }
  private struct State {
    weak var task: URLSessionTask?
    var data = Data()
    var response: HTTPURLResponse?
    var ending: Ending?
    var ended = false
    /// The server asked for a certificate, and there was none for it.
    var lacksCertificate = false
    var unwatch: (@Sendable () -> Void)?
    var began = false
  }

  let later = Later<(Data, HTTPURLResponse)>()
  /// Where the body goes as it comes, instead of into the answer.
  private let body: BodyStream?
  /// Over plain http to another machine.
  let isExposed: Bool
  /// `URLSession` sends a GET again by itself when its connection breaks, twice, on new connections within milliseconds
  /// (measured, macOS 26), and may do so with what can be repeated.
  let isSentAgain: Bool
  private let limit: Int
  /// A body that is sent as it is read, and who is told how many bytes of it went out.
  private let upload: UploadBody?
  let onSent: (@Sendable (Int64) -> Void)?
  private let state = Mutex(State())

  init(_ outgoing: Outgoing, into body: BodyStream? = nil, upload: UploadBody? = nil, onSent: (@Sendable (Int64) -> Void)? = nil) {
    self.body = body
    self.upload = upload
    self.onSent = onSent
    isExposed = !outgoing.url.isHTTPS && !outgoing.url.isLoopback
    isSentAgain = outgoing.method != "POST" && outgoing.method != "PATCH"
    limit = outgoing.limit
  }

  func watched(_ unwatch: @escaping @Sendable () -> Void) {
    let late = state.withLock { state in
      state.unwatch = unwatch
      return state.began
    }
    if late { unwatch() }
  }

  func unwatch() { state.withLock { $0.unwatch }?() }

  var ending: Ending? { state.withLock { $0.ending } }

  func start(_ task: URLSessionTask) {
    state.withLock { $0.task = task }
    body?.start(task)
  }

  func end(_ why: Ending?) {
    let task = state.withLock { state -> URLSessionTask? in
      if !state.ended { state.ending = why }
      state.ended = true
      return state.task
    }
    task?.cancel()
  }

  func lacksCertificate() { state.withLock { $0.lacksCertificate = true } }

  /// A server that wanted a certificate simply hangs up.
  func isHandshake(_ code: URLError.Code) -> Bool {
    switch code {
    case .secureConnectionFailed, .serverCertificateHasBadDate, .serverCertificateUntrusted, .serverCertificateHasUnknownRoot,
         .serverCertificateNotYetValid, .clientCertificateRejected, .clientCertificateRequired: true
    case .networkConnectionLost: state.withLock { $0.lacksCertificate }
    default: false
    }
  }

  func began(_ response: URLResponse) {
    state.withLock { state in
      state.response = response as? HTTPURLResponse
      state.began = true
    }
    unwatch()
    if body != nil, let response = response as? HTTPURLResponse { later.finish(.success((Data(), response))) }
    endIfAnswered()
  }

  /// A server may answer before it has read the body, which would otherwise go on being sent.
  private func endIfAnswered() {
    guard let upload, upload.taken < upload.length else { return }
    let (data, response, task) = state.withLock { ($0.data, $0.response, $0.task) }
    guard let response, response.value(forHTTPHeaderField: "Content-Encoding") == nil,
          response.expectedContentLength == Int64(data.count) else { return }
    later.finish(.success((data, response)))
    task?.cancel()
  }

  func received(_ data: Data) {
    if let body { return body.received(data) }
    let fits = state.withLock { state in
      guard state.data.count + data.count <= limit else {
        state.data = Data()
        return false
      }
      if !state.ended { state.data.append(data) }
      return true
    }
    if !fits { end(.tooLarge) }
    endIfAnswered()
  }

  func finished(_ error: (any Error)?) {
    body?.finished(error)
    let (data, response) = state.withLock { ($0.data, $0.response) }
    if let error {
      later.finish(.failure(error as? URLError ?? URLError(.unknown)))
    } else if let response {
      later.finish(.success((data, response)))
    } else {
      later.finish(.failure(URLError(.badServerResponse)))
    }
  }

  /// There is an answer, without a body.
  func opened(_ response: HTTPURLResponse?) {
    later.finish(.success((Data(), response ?? HTTPURLResponse())))
  }
}

/// What one `URLSession` has under way.
private final class Flights: NSObject, URLSessionDataDelegate, URLSessionWebSocketDelegate, Sendable {
  private let flights = Mutex<[Int: Flight]>([:])
  private let certificates: (any ClientIdentities)?
  private let anchors: Wire.Anchors

  init(_ certificates: (any ClientIdentities)?, _ anchors: Wire.Anchors) {
    self.certificates = certificates
    self.anchors = anchors
  }

  func add(_ flight: Flight, _ task: URLSessionTask) {
    flight.start(task)
    flights.withLock { $0[task.taskIdentifier] = flight }
  }

  func end(where ends: (Flight) -> Bool) {
    flights.withLock { Array($0.values) }.filter(ends).forEach { $0.end(.networkChanged) }
  }

  private subscript(task: URLSessionTask) -> Flight? { flights.withLock { $0[task.taskIdentifier] } }

  func urlSession(
    _: URLSession, task _: URLSessionTask, willPerformHTTPRedirection _: HTTPURLResponse, newRequest _: URLRequest,
    completionHandler: @escaping (URLRequest?) -> Void
  ) { completionHandler(nil) }

  func urlSession(
    _: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
  ) {
    let space = challenge.protectionSpace
    switch space.authenticationMethod {
    case NSURLAuthenticationMethodClientCertificate:
      if let identity = certificates?.identity(space.host, space.port) {
        return completionHandler(.useCredential, URLCredential(identity: identity, certificates: nil, persistence: .none))
      }
      self[task]?.lacksCertificate()
      completionHandler(.performDefaultHandling, nil)
    case NSURLAuthenticationMethodServerTrust:
      guard !anchors.certificates.isEmpty, let trust = space.serverTrust else { return completionHandler(.performDefaultHandling, nil) }
      SecTrustSetAnchorCertificates(trust, anchors.certificates as CFArray)
      SecTrustSetAnchorCertificatesOnly(trust, false)
      if SecTrustEvaluateWithError(trust, nil) {
        completionHandler(.useCredential, URLCredential(trust: trust))
      } else {
        completionHandler(.performDefaultHandling, nil)
      }
    default:
      // Who asks for a password gets none: the system would look for one, such as a Kerberos ticket, and send the request
      // again in any case. A proxy of the device's settings is the system's to answer.
      guard !space.isProxy(), let refusal = challenge.failureResponse as? HTTPURLResponse else {
        return completionHandler(.performDefaultHandling, nil)
      }
      if !(task is URLSessionWebSocketTask) { self[task]?.opened(refusal) }
      completionHandler(.cancelAuthenticationChallenge, nil)
    }
  }

  func urlSession(
    _: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
  ) {
    self[dataTask]?.began(response)
    completionHandler(.allow)
  }

  func urlSession(_: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) { self[dataTask]?.received(data) }

  func urlSession(
    _: URLSession, task: URLSessionTask, didSendBodyData _: Int64, totalBytesSent: Int64, totalBytesExpectedToSend _: Int64
  ) { self[task]?.onSent?(totalBytesSent) }

  /// Never a second time by itself: whoever sends a body asks first whether it arrived.
  func urlSession(_: URLSession, task _: URLSessionTask, needNewBodyStream completionHandler: @escaping (InputStream?) -> Void) {
    completionHandler(nil)
  }

  func urlSession(_: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol _: String?) {
    self[webSocketTask]?.opened(webSocketTask.response as? HTTPURLResponse)
  }

  func urlSession(_: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
    flights.withLock { $0.removeValue(forKey: task.taskIdentifier) }?.finished(error)
  }
}
