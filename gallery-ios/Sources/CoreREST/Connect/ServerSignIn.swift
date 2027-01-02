import CoreAPI
import CoreHTTP
import CoreModel
import CryptoKit
import Foundation
import Synchronization

public final class ServerSignIn: SignIn {
  /// One attempt. Only in memory: the sheet that waits for the answer ends with the process.
  private struct PendingOAuth {
    let endpoint: ServerURL
    let state: String
    let verifier: String
    let place: String?
    let startedAt: Date
    /// Who signed in last when it started.
    let after: Int64
  }

  private let sessions: SessionManager
  private let store: DeviceSessionStore
  private let wire: Wire
  private let settings: NetworkSettings
  private let network: any NetworkState
  private let places: Places
  private let redactor: Redactor
  private let cookies: ProxyCookies
  private let discovery: Discovery
  private let demoServer: String
  private let now: @Sendable () -> Date
  /// In seconds: how long a sign-out waits for the server to hear of it.
  private let logoutTimeout: Double
  private let pendingOAuth = Mutex<PendingOAuth?>(nil)

  public var session: any SessionPort { sessions }
  public var lastServer: String? { settings.lastServer }

  static let oauthMinutes = 15.0

  public convenience init(
    _ sessions: SessionManager, _ store: DeviceSessionStore, _ wire: Wire, _ settings: NetworkSettings, _ network: any NetworkState,
    _ redactor: Redactor, _ cookies: ProxyCookies, localNetwork: LocalNetwork
  ) {
    self.init(sessions, store, wire, settings, network, redactor, cookies, resolve: systemResolve, localNetwork: localNetwork)
  }

  init(
    _ sessions: SessionManager, _ store: DeviceSessionStore, _ wire: Wire, _ settings: NetworkSettings, _ network: any NetworkState,
    _ redactor: Redactor, _ cookies: ProxyCookies, resolve: @escaping Resolve, localNetwork: LocalNetwork = LocalNetwork(),
    demoServer: String = SignInAddress.demo,
    now: @escaping @Sendable () -> Date = { Date() }, logoutTimeout: Double = 7
  ) {
    self.sessions = sessions
    self.logoutTimeout = logoutTimeout
    self.store = store
    self.wire = wire
    self.settings = settings
    self.network = network
    self.redactor = redactor
    self.cookies = cookies
    self.demoServer = demoServer
    self.now = now
    let places = Places(network: network, resolve: resolve)
    self.places = places
    discovery = Discovery(wire, cookies: cookies, localNetwork: localNetwork, guardian: { places.staying(places.place()) }) { settings.headers(for: $0) }
    // Signed in by whatever means, or out: the attempt of before is over.
    sessions.state.observe { [weak self] in self?.cancelOAuth() }
  }

  // MARK: Finding a server

  public func isAddress(_ text: String) -> Bool { ServerAddress.parse(text) != nil }

  public var place: String { places.place() ?? "" }

  public func exposesSecrets(_ text: String) -> Bool {
    guard let url = ServerAddress.parse(text)?.url else { return false }
    return !url.isHTTPS && (url.clean != url || !settings.headers(for: url).isEmpty)
  }

  public func find(_ text: String) async throws -> FindResult {
    guard let address = ServerAddress.parse(text) else { return .failed(.invalidAddress) }
    redactor.remember(address.url)
    switch try await discovery.resolve(address) {
    case let .found(endpoint): return .found(try await refresh(FoundServer(endpoint)))
    case let .elsewhere(to):
      redactor.remember(to)
      return .redirects(from: address.url.forDisplay, to: Self.elsewhere(to).inASCII)
    case .unreachable: return .failed(.unreachable)
    case .handshake: return .failed(.handshake)
    case .notAServer: return .failed(.notAServer)
    case .localNetworkDenied: return .failed(.localNetwork)
    }
  }

  public func localNetworkOpened(_ text: String) async -> Bool {
    guard let address = ServerAddress.parse(text) else { return false }
    return await discovery.opened(address)
  }

  /// An API's path is part of where the server is; a page's is not.
  private static func elsewhere(_ to: ServerURL) -> ServerURL {
    var url = to.clean
    url.query = nil
    if !url.path.hasSuffix("/api") || url.path.utf8.count > ServerURL.longestPath { url.path = "/" }
    return url
  }

  public func refresh(_ server: FoundServer) async throws -> FoundServer {
    guard let url = server.url else { return server }
    let facts = await ServerFacts.load(transport(url, places.place()))
    try Task.checkCancellation()
    return FoundServer(url, facts: server.facts.updated(by: facts))
  }

  public func findDemo() async throws -> FindResult { try await find(demoServer) }

  // MARK: Signing in

  public func withPassword(_ server: FoundServer, _ email: String, _ password: String) async throws -> SignInResult {
    try await attempt { [self] in
      let place = places.place()
      let answer: Login = try await call(server, place, ["auth", "login"], ["email": email, "password": password])
      redactor.remember(answer.accessToken.text)
      if answer.shouldChangePassword == true, answer.isAdmin != true, server.facts.features?.passwordLogin != false {
        return .mustChangePassword(PendingPassword(server, answer.accessToken.text, ServerText.line(answer.name), place))
      }
      return try await complete(try url(server), place, answer)
    }
  }

  public func withDemo(_ server: FoundServer) async throws -> SignInResult {
    try await attempt { [self] in
      let place = places.place()
      return try await complete(try url(server), place, try await call(server, place, ["auth", "demo-login"]))
    }
  }

  public func startOAuth(_ server: FoundServer) async throws -> OAuthStart {
    let place = places.place(), state = randomText(24), verifier = randomText(42)
    let challenge = Self.base64(Data(SHA256.hash(data: Data(verifier.utf8))))
    do {
      let body = ["redirectUri": SignInAddress.callback, "state": state, "codeChallenge": challenge]
      let answer: Authorize = try await call(server, place, ["oauth", "authorize"], body)
      // It is opened in a browser, so it must be a page and not a command to another app.
      guard ServerURL(answer.url) != nil else { return .disabled }
      [state, verifier, challenge].forEach(redactor.remember)
      if case .active = sessions.state.value { return .disabled }
      let pending = PendingOAuth(
        endpoint: try url(server), state: state, verifier: verifier, place: place, startedAt: now(), after: sessions.generation
      )
      pendingOAuth.withLock { $0 = pending }
      return .ready(answer.url)
    } catch let error as CancellationError {
      throw error
    } catch AppError.validation {
      return .disabled
    } catch {
      return .failed(error as? AppError ?? .bug(error))
    }
  }

  private var waiting: PendingOAuth? {
    guard let pending = pendingOAuth.withLock({ $0 }), (0...Self.oauthMinutes * 60).contains(now().timeIntervalSince(pending.startedAt)),
          pending.after == sessions.generation else { return nil }
    if case .active = sessions.state.value { return nil }
    return pending
  }

  /// False when it was taken already.
  private func take(_ pending: PendingOAuth) -> Bool {
    pendingOAuth.withLock { now in
      guard now?.state == pending.state else { return false }
      now = nil
      return true
    }
  }

  public func cancelOAuth() { pendingOAuth.withLock { $0 = nil } }

  public func finishOAuth(_ callback: String) async throws -> SignInResult {
    let url = Self.normalize(callback)
    let answer = url.hasPrefix("\(SignInAddress.callback)?") ? Self.query(url) : [:]
    // Anyone can send one. Whoever does not know the state changes nothing, least of all the attempt.
    guard let pending = waiting, answer["state"] == [pending.state], take(pending) else { return .notOurs }
    return try await attempt { [self] in
      if answer["error"]?.first == "access_denied" { return .cancelled }
      if let error = answer["error"] { return .failed(.validation(ServerText.lines((answer["error_description"] ?? error).first))) }
      answer["code"]?.forEach(redactor.remember)
      let body = ["url": url, "state": pending.state, "codeVerifier": pending.verifier]
      let request = ApiRequest(method: "POST", path: ["oauth", "callback"], body: try JSONEncoder().encode(body))
      let login: Login = try decode(try await transport(pending.endpoint, pending.place).execute(request))
      return try await complete(pending.endpoint, pending.place, login, after: pending.after)
    }
  }

  private func complete(_ endpoint: ServerURL, _ place: String?, _ login: Login, after: Int64? = nil) async throws -> SignInResult {
    redactor.remember(login.accessToken.text)
    return try await orLogOut(endpoint, place, login.accessToken.text) { [self] in
      let me: Me = try decode(try await transport(endpoint, place, login.accessToken.text).execute(ApiRequest(method: "GET", path: ["users", "me"])))
      guard let id = RemoteId(me.id), id == RemoteId(login.userId) else { throw AppError.bug(SignInProblem.anotherUser) }
      // A private address says which server it is only on this network, if it still is this network.
      let key = isStill(endpoint, place) ? try await accountKey(endpoint, place) : nil
      let known = try store.lookUp(id, server: key, before: key == nil ? [] : places.accountKeysBefore(endpoint, place))
      if let account = known.account { return try await activate(endpoint, place, login, me, account, key, after) }
      guard let last = known.last else { return try await activate(endpoint, place, login, me, store.newAccount(id), key, after) }
      return .sameServer(PendingAccount(
        address: endpoint.forDisplay, user: [me.name, me.email].map { ServerText.clean($0, limit: 64, keeps: 0) }.first { !$0.isEmpty } ?? "",
        complete: { [self] same in
          try await orLogOut(endpoint, place, login.accessToken.text) { [self] in
            let still = isStill(endpoint, place) ? key : nil
            return try await activate(endpoint, place, login, me, same ? last : store.newAccount(id), still, after)
          }
        },
        forget: { [self] in await logOut(endpoint, place, login.accessToken.text) }
      ))
    }
  }

  private func isStill(_ endpoint: ServerURL, _ place: String?) -> Bool { places.isSafe(endpoint) || places.place() == place }

  private func accountKey(_ endpoint: ServerURL, _ place: String?) async throws -> String? {
    do {
      return try await places.accountKey(endpoint, place)
    } catch let error as ServerUnavailable {
      throw error.error
    }
  }

  private func orLogOut(
    _ endpoint: ServerURL, _ place: String?, _ token: String, _ work: @Sendable () async throws -> SignInResult
  ) async throws -> SignInResult {
    do {
      return try await work()
    } catch {
      Task { await logOut(endpoint, place, token) }
      throw error
    }
  }

  private func activate(
    _ endpoint: ServerURL, _ place: String?, _ login: Login, _ me: Me, _ account: AccountKey, _ key: String?, _ after: Int64?
  ) async throws -> SignInResult {
    try Task.checkCancellation()
    if let key { try store.link(account, key) }
    let entry = isStill(endpoint, place) ? places.entry(endpoint, place) : nil
    let secret = SessionSecret(
      endpoint: endpoint.text, token: login.accessToken.text,
      user: SignedInUser(name: ServerText.line(me.name), email: ServerText.line(me.email), isAdmin: me.isAdmin ?? false),
      origins: [endpoint.origin], verified: entry.map { [$0] } ?? []
    )
    _ = try await sessions.signIn(account, secret, after: after)
    // It only saves typing the address next time.
    try? settings.remember(server: endpoint.forDisplay)
    return .signedIn
  }

  public func answerSameServer(_ pending: PendingAccount, _ same: Bool) async throws -> SignInResult { try await attempt { try await pending.complete(same) } }
  public func forget(_ pending: PendingAccount) async { await pending.forget() }

  // MARK: Forced password change

  public func changePassword(_ pending: PendingPassword, current: String, new: String) async throws -> AppError? {
    do {
      let transport = transport(try url(pending.server), pending.place, pending.token)
      let body = try JSONEncoder().encode(["password": current, "newPassword": new])
      _ = try await transport.execute(ApiRequest(method: "POST", path: ["auth", "change-password"], body: body))
      await clearDemand(transport, new)
      await forget(pending)
      return nil
    } catch let error as CancellationError {
      throw error
    } catch {
      return error as? AppError ?? .bug(error)
    }
  }

  /// Servers before immich-31276 keep demanding a change after it was made, except by the call their web app uses.
  private func clearDemand(_ transport: any HTTPTransport, _ password: String) async {
    // The password is changed; at worst it is asked for once more.
    guard let data = try? await transport.execute(ApiRequest(method: "GET", path: ["users", "me"])), let me: Me = try? decode(data),
          me.shouldChangePassword == true, let body = try? JSONEncoder().encode(["password": password]) else { return }
    _ = try? await transport.execute(ApiRequest(method: "PATCH", path: ["users", "me"], body: body))
  }

  public func forget(_ pending: PendingPassword) async {
    if let url = pending.server.url { await logOut(url, pending.place, pending.token) }
  }

  // MARK: Signing out

  public func signOut() async -> Bool {
    cancelOAuth()
    // Made here, with the cookies of this session: what the answer sets is not the next one's.
    let farewell = farewell
    let told = Task { if let farewell { await Self.logOut(farewell) } }
    var done = true
    do { try await sessions.signOut() } catch { done = !(error is SessionError) }
    await told.value
    return done
  }

  /// Nil where the address was never verified: it is told nothing, and the server keeps a session no one has a token for.
  private var farewell: SignInTransport? {
    let place = places.place()
    guard let secret = sessions.secret, let url = ServerURL(secret.endpoint), let entry = places.entry(url, place),
          secret.verified.contains(entry) else { return nil }
    return transport(url, place, secret.token, deadline: logoutTimeout)
  }

  private func logOut(_ endpoint: ServerURL, _ place: String?, _ token: String) async {
    await Self.logOut(transport(endpoint, place, token, deadline: logoutTimeout))
  }

  /// Best effort. The session ends here whatever the server says.
  private static func logOut(_ transport: SignInTransport) async {
    // In a task of its own: whoever is cancelled still gives the token back.
    await Task.detached { _ = try? await transport.execute(ApiRequest(method: "POST", path: ["auth", "logout"])) }.value
  }

  // MARK: Calls

  private func attempt(_ work: @Sendable () async throws -> SignInResult) async throws -> SignInResult {
    do {
      return try await work()
    } catch let error as CancellationError {
      throw error
    } catch {
      // Not an answer of the server's: the token cannot be kept, or the previous account is not cleared yet.
      return .failed(error as? AppError ?? .bug(error))
    }
  }

  private func url(_ server: FoundServer) throws -> ServerURL {
    guard let url = server.url else { throw AppError.bug(SignInProblem.noAddress) }
    return url
  }

  /// `place` is where the user was when they asked for this; it goes nowhere else.
  private func transport(_ endpoint: ServerURL, _ place: String?, _ token: String? = nil, deadline: Double = 30) -> SignInTransport {
    SignInTransport(
      wire, network, endpoint, headers: settings.headers(for: endpoint), token: token, cookies: cookies,
      guardian: places.guardian(place, allowPrivate: true), deadline: deadline
    )
  }

  private func call<T: Decodable>(_ server: FoundServer, _ place: String?, _ path: [String], _ body: [String: String]? = nil) async throws -> T {
    let request = ApiRequest(method: "POST", path: path, body: try body.map { try JSONEncoder().encode($0) })
    return try decode(try await transport(try url(server), place).execute(request))
  }

  private func decode<T: Decodable>(_ data: Data) throws -> T {
    do { return try JSONDecoder().decode(T.self, from: data) } catch { throw AppError.bug(SignInProblem.undecodable) }
  }

  private func randomText(_ bytes: Int) -> String {
    var random = SystemRandomNumberGenerator()
    return Self.base64(Data((0..<bytes).map { _ in UInt8.random(in: .min ... .max, using: &random) }))
  }

  private static func base64(_ data: Data) -> String {
    data.base64EncodedString().replacing("+", with: "-").replacing("/", with: "_").replacing("=", with: "")
  }

  private struct Login: Decodable {
    let accessToken: Token
    let userId: String
    let name: String?
    let isAdmin: Bool?
    let shouldChangePassword: Bool?
  }

  /// It becomes a cookie, and nothing but its value.
  private struct Token: Decodable {
    let text: String
    init(from decoder: any Decoder) throws {
      text = try decoder.singleValueContainer().decode(String.self)
      guard CookieText.isValue(text) else { throw SignInProblem.undecodable }
    }
  }

  private struct Me: Decodable {
    let id: String
    let email: String?
    let name: String?
    let isAdmin: Bool?
    let shouldChangePassword: Bool?
  }

  private struct Authorize: Decodable { let url: String }

  // MARK: Callbacks

  /// Providers keep any number of slashes; the server wants three.
  static func normalize(_ url: String) -> String {
    guard let match = url.prefixMatch(of: /([A-Za-z][A-Za-z0-9+.\-]*):\/{1,3}oauth-callback(?=[?#]|$)/),
          !["http", "https"].contains(match.output.1.lowercased()) else { return url }
    return "\(match.output.1):///oauth-callback\(url[match.range.upperBound...])"
  }

  private static func query(_ url: String) -> [String: [String]] {
    var found: [String: [String]] = [:]
    guard let start = url.firstIndex(of: "?") else { return found }
    for pair in url[url.index(after: start)...].prefix(while: { $0 != "#" }).split(separator: "&") {
      let halves = pair.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
      found[decode(halves[0]), default: []].append(halves.count > 1 ? decode(halves[1]) : "")
    }
    return found
  }

  private static func decode(_ text: Substring) -> String { text.replacing("+", with: " ").removingPercentEncoding ?? String(text) }
}

enum SignInProblem: Error { case anotherUser, noAddress, undecodable }
