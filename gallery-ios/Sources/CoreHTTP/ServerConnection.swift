import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// The session's server. `transport` is for JSON calls, `media` for images and video, `openSocket` for events. A request names
/// no host; here it gets the current address, credentials and certificate, and
///
/// - belongs to one session: without one, or with an older one, it is not sent, and ends when the session does;
/// - is not sent to an address that has not answered `GET /users/me` as this account. Over https that holds for good; over
///   plain http only on the network it was seen on, and a private address on a new network is not even asked before the user
///   says yes (`approveNetwork`): another machine may have the same address there (`Places`);
/// - fails at once while the server is known not to answer (`Reachability`);
/// - follows no redirect. The server's own move to https is noticed by the probe. Media may be fetched from another host, which
///   gets nothing of the session;
/// - never takes a web page for the server's answer;
/// - ends the session on a 401, once `GET /users/me` says the same and the address is this account's server.
public final class ServerConnection: ServerLinks, Sendable {
  private struct Trouble: Hashable {
    enum Kind { case notThisServer, unverifiedNetwork, localNetworkDenied }
    let session: Session
    let endpoint: String
    let kind: Kind
    /// Where it was found.
    let place: String?
  }

  private struct Known {
    /// What reachability is about.
    var key: String?
    /// Verified, and not yet in the store.
    var seen: Set<String> = []
    var trouble: Trouble?
    var confirming: Session?
    /// Asked for while one was under way, whose answer may be of before.
    var confirmAgain = false
    var uploads = 0
    var asked = false
  }

  private let sessions: SessionManager
  let wire: Wire
  /// For questions about the server itself.
  private let plain: Wire
  private let headers: @Sendable (ServerURL) -> [CustomHeader]
  let network: any NetworkState
  private let places: Places
  private let foreground: LiveValue<Bool>
  private let log: any AppLog
  let cookies: ProxyCookies?
  private let localNetworkDenied: LocalNetworkDenied
  /// For the search of an address, where the user may be asked for it first.
  private let localNetwork: LocalNetwork
  /// Another address became one of the account's server; by its key of `Places.accountKey`.
  private let onServer: @Sendable (AccountKey, String) -> Void
  private let known = Mutex(Known())
  private let identifying = AsyncMutex()
  private let reachability = Mutex<Reachability?>(nil)
  /// How long the body of an error answer to a stream may take.
  let errorPatience: Duration
  let timers: any Timers

  public let link = LiveValue<ServerLink?>(nil)

  private static let smallBody = 64 * 1024
  private static let maxVerified = 50

  public convenience init(
    _ sessions: SessionManager, _ wire: Wire, _ network: any NetworkState, foreground: LiveValue<Bool>, log: any AppLog,
    cookies: ProxyCookies? = nil, localNetwork: LocalNetwork = LocalNetwork(), headers: @escaping @Sendable (ServerURL) -> [CustomHeader],
    onServer: @escaping @Sendable (AccountKey, String) -> Void = { _, _ in }
  ) {
    self.init(
      sessions, wire, network, foreground: foreground, log: log, cookies: cookies, resolve: systemResolve, timers: SystemTimers(),
      localNetworkDenied: systemLocalNetworkDenied, localNetwork: localNetwork, headers: headers, onServer: onServer
    )
  }

  init(
    _ sessions: SessionManager, _ wire: Wire, _ network: any NetworkState, foreground: LiveValue<Bool>, log: any AppLog,
    cookies: ProxyCookies? = nil, resolve: @escaping Resolve, timers: any Timers = SystemTimers(),
    localNetworkDenied: @escaping LocalNetworkDenied = { _ in false }, localNetwork: LocalNetwork = LocalNetwork(),
    errorPatience: Duration = .seconds(3),
    headers: @escaping @Sendable (ServerURL) -> [CustomHeader], onServer: @escaping @Sendable (AccountKey, String) -> Void = { _, _ in }
  ) {
    self.sessions = sessions
    self.errorPatience = errorPatience
    self.timers = timers
    self.wire = wire
    plain = wire.another()
    self.headers = headers
    self.network = network
    places = Places(network: network, resolve: resolve)
    self.foreground = foreground
    self.log = log
    self.cookies = cookies
    self.localNetworkDenied = localNetworkDenied
    self.localNetwork = localNetwork
    self.onServer = onServer
    let reachability = Reachability(
      foreground: foreground.value, timers: timers, busy: { [weak self] in self?.known.withLock { $0.uploads > 0 } ?? false },
      onChange: { [weak self] in self?.reachabilityChanged() },
      target: { [weak self] in self?.reachabilityKey(self?.sessions.active) }
    ) { [weak self] done in
      let task = Task { done(await self?.probe() ?? nil) }
      return { task.cancel() }
    }
    self.reachability.withLock { $0 = reachability }
    network.onChange { [weak self] in
      self?.known.withLock { $0.trouble = nil }
      reachability.networkChanged()
      self?.refreshLink()
    }
    sessions.state.observe { [weak self] in self?.sessionChanged() }
    foreground.observe { [weak self] in
      guard let self else { return }
      if !self.foreground.value {
        wire.endWhatIsSentAgain()
        plain.endWhatIsSentAgain()
      }
      reachability.foreground(self.foreground.value)
      confirmOnScreen()
    }
    refreshLink()
    reachability.start()
  }

  /// Of `init`, and never nil after it.
  var reach: Reachability? { reachability.withLock { $0 } }

  private func sessionChanged() {
    // What is under way belongs to the session that is over.
    wire.endAll()
    _ = current()
    refreshLink()
    if foreground.value, sessions.active != nil { reach?.check { _ in } }
  }

  private func reachabilityChanged() {
    refreshLink()
    confirmOnScreen()
  }

  /// A session may have been ended on the server while no screen was up; nothing else may ask for a while.
  private func confirmOnScreen() {
    let up = foreground.value && reach?.server == .reachable
    let was = known.withLock { known in
      defer { known.asked = up }
      return known.asked
    }
    if up, !was, let active = current() { confirm(active) }
  }

  /// Whoever sets it last looks again: two at once may finish in another order than they looked.
  private func refreshLink() {
    var now = currentLink
    repeat {
      link.set(now)
      now = currentLink
    } while now != link.value
  }

  private var currentLink: ServerLink? {
    guard let active = sessions.active, let url = ServerURL(active.secret.endpoint) else { return nil }
    let trouble = known.withLock { $0.trouble }
    let found = trouble?.session == active.session && trouble?.endpoint == active.secret.endpoint ? trouble : nil
    return ServerLink(
      address: url.forDisplay, state: reach?.server ?? .unknown, offline: !network.isConnected,
      notThisServer: found?.kind == .notThisServer,
      unverifiedNetwork: found?.kind == .unverifiedNetwork ? UnverifiedNetwork(found?.place ?? "") : nil,
      localNetworkDenied: found?.kind == .localNetworkDenied
    )
  }

  // MARK: Requests

  /// JSON calls of `session`.
  public func transport(_ session: Session) -> any HTTPTransport { transport(session, at: nil) }

  /// With an address, only as long as the session still has it.
  public func transport(_ session: Session, at address: String?) -> any HTTPTransport {
    SessionTransport(connection: self, session: session, address: address)
  }

  /// The address of `session`, for what must stay with it; nil once it is over.
  public func address(of session: Session) -> String? {
    guard let active = sessions.active, active.session == session else { return nil }
    return ServerURL(active.secret.endpoint)?.clean.text
  }

  private struct SessionTransport: HTTPTransport {
    let connection: ServerConnection
    let session: Session
    let address: String?

    func execute(_ request: ApiRequest) async throws -> Data {
      try await answering(isOffline: { !connection.network.isConnected }) {
        try await connection.send(session, request, isMedia: false, at: address)
      }
    }
  }

  /// An image or a video, which the server may keep elsewhere. Any status but a page is the caller's to judge. `limit` is in
  /// bytes and `deadline`, for the whole answer, in seconds.
  public func media(
    _ session: Session, _ path: [String], query: [(String, [String])] = [], headers: [(String, String)] = [], limit: Int? = nil,
    deadline: Double? = nil
  ) async throws -> Answer {
    let request = ApiRequest(method: "GET", path: path, query: query)
    return try await send(session, request, headers: headers, isMedia: true, limit: limit ?? Outgoing.media, deadline: deadline)
  }

  /// The only way to open a socket.
  public func openSocket(_ session: Session, _ path: [String], query: [(String, [String])] = []) async throws -> EventSocket {
    let ready = try await prepare(session)
    let outgoing = Outgoing(url: ready.endpoint.appending(path, query: query).clean, headers: [], scope: ready.scope)
    let socket = try wire.socket(outgoing)
    do {
      try await socket.open()
      if let objection = ready.scope.guardian.answered(outgoing.url) { throw objection }
    } catch is CancellationError {
      socket.close()
      throw CancellationError()
    } catch {
      socket.close()
      throw places.unavailable("no socket")
    }
    return socket
  }

  /// No connection there is will be used again: the certificate changed.
  public func reconnect() {
    wire.reconnect()
    plain.reconnect()
  }

  /// Asks the server now, also for work that runs without a screen.
  public func check() async -> Bool { await reach?.check() ?? false }

  struct Ready {
    let active: SessionManager.Current
    let endpoint: ServerURL
    let scope: RequestScope
  }

  func prepare(_ session: Session, at address: String? = nil) async throws -> Ready {
    guard let active = current(), active.session == session, let endpoint = ServerURL(active.secret.endpoint) else {
      throw ServerUnavailable(error: .unauthorized, why: "the session is over")
    }
    guard address == nil || address == endpoint.clean.text else { throw places.unavailable("another address") }
    guard reach?.mayTry() == true else { throw places.unavailable("the server did not answer a moment ago") }
    let place = places.isSafe(endpoint) ? nil : places.place()
    try await requireIdentity(active, endpoint, place)
    guard sessions.active?.session == session else { throw ServerUnavailable(error: .unauthorized, why: "the session is over") }
    return Ready(active: active, endpoint: endpoint, scope: scope(active, endpoint, place, allowPrivate: isVerified(active, endpoint, place)))
  }

  private func send(
    _ session: Session, _ request: ApiRequest, headers: [(String, String)] = [], isMedia: Bool, at address: String? = nil,
    limit: Int = Outgoing.media, deadline: Double? = nil
  ) async throws -> Answer {
    let ready = try await prepare(session, at: address)
    var outgoing = Outgoing(
      url: ready.endpoint.appending(request.path, query: request.query).clean, method: request.method, body: body(request), scope: ready.scope
    )
    if request.body != nil { outgoing.headers.append(("Content-Type", request.contentType)) }
    if isMedia { (outgoing.headers, outgoing.limit, outgoing.deadline) = (headers, limit, deadline) }
    let answer = try await proceed(outgoing, ready.active)
    if isMedia, answer.isRedirect {
      reach?.answered()
      // Whatever is said there is not the server's word about itself or the session.
      let there = try await follow(answer, outgoing, ready.endpoint)
      if there.isForeign { throw places.unavailable("a page where data belongs") }
      return there
    }
    return try judge(answer, ready.active)
  }

  /// What an answer says about the server and the session.
  func judge(_ answer: Answer, _ active: SessionManager.Current) throws -> Answer {
    if (502...504).contains(answer.code) || answer.isForeign {
      reach?.failed()
      if answer.isForeign { throw places.unavailable("a page where data belongs") }
      return answer
    }
    reach?.answered()
    if answer.code == 401 { confirm(active) }
    return answer
  }

  private func body(_ request: ApiRequest) -> Data? { request.body ?? (["POST", "PUT", "PATCH"].contains(request.method) ? Data() : nil) }

  private func proceed(_ outgoing: Outgoing, _ active: SessionManager.Current) async throws -> Answer {
    let isUpload = (outgoing.body?.count ?? 0) > Self.smallBody
    if isUpload { known.withLock { $0.uploads += 1 } }
    defer { if isUpload { known.withLock { $0.uploads -= 1 } } }
    return try await proceeding(outgoing.url, active) { try await wire.send(outgoing, watch: isUpload ? nil : reach?.watch) }
  }

  func countUploads(_ more: Int) { known.withLock { $0.uploads += more } }

  /// What a request that gets no answer says about the server.
  func proceeding<T>(_ url: ServerURL, _ active: SessionManager.Current, _ send: () async throws -> T) async throws -> T {
    do {
      return try await send()
    } catch let error as ServerUnavailable {
      guard sessions.active?.session == active.session else { throw ServerUnavailable(error: .unauthorized, why: "the session is over") }
      // Without a cause it was not sent, or the network changed, which says nothing about the server.
      guard error.cause != nil else { throw error }
      reach?.failed()
      guard await isDenied(url, error) else { throw error }
      report(active, .localNetworkDenied, places.place())
      throw ServerUnavailable(error: .localNetworkNotAllowed, why: error.why, cause: error.cause)
    }
  }

  /// Without access to the local network the system says there is no network at all.
  func isDenied(_ url: ServerURL, _ error: ServerUnavailable) async -> Bool {
    guard error.cause == .notConnectedToInternet, network.isConnected else { return false }
    return await localNetworkDenied(url)
  }

  /// This device, or a machine on its network.
  private func isNear(_ url: ServerURL) async -> Bool {
    if url.isLoopback { return true }
    if url.isHTTPS { return isPrivateHost(url.host) }
    return (try? await places.isPrivate(url)) ?? true
  }

  /// Fetches from where the server keeps it, without anything of the session, and never less protected than the server. A
  /// server elsewhere names no machine beside this device.
  private func follow(_ first: Answer, _ asked: Outgoing, _ endpoint: ServerURL) async throws -> Answer {
    var answer = first
    var hops = 0, from = endpoint
    while answer.isRedirect {
      hops += 1
      guard hops <= Self.maxHops, let next = await hop(answer, asked, from: from, endpoint) else { return answer }
      from = next.url
      answer = try await wire.send(next)
    }
    return answer
  }

  static let maxHops = 5

  /// The request a redirected one becomes; nil where it must not go.
  func hop(_ answer: Answer, _ asked: Outgoing, from: ServerURL, _ endpoint: ServerURL) async -> Outgoing? {
    guard let to = answer.redirect?.clean, to.isHTTPS || !from.isHTTPS else { return nil }
    if !to.isHTTPS, await isNear(to), await !isNear(endpoint) { return nil }
    let kept = asked.headers.filter { ["accept", "range", "if-range"].contains($0.0.lowercased()) }
    return Outgoing(url: to, headers: kept, deadline: asked.deadline, limit: asked.limit)
  }

  // MARK: Whose server it is

  private func scope(_ active: SessionManager.Current, _ endpoint: ServerURL, _ place: String?, allowPrivate: Bool) -> RequestScope {
    RequestScope(
      server: endpoint, headers: headers(endpoint), token: active.secret.token, cookies: cookies?.epoch(),
      guardian: places.guardian(place, allowPrivate: allowPrivate) { [sessions] in sessions.active?.session == active.session }
    )
  }

  private func reachabilityKey(_ active: SessionManager.Current?) -> String? {
    active.map { "\($0.session.generation) \($0.secret.endpoint)" }
  }

  private func current() -> SessionManager.Current? {
    let active = sessions.active
    let key = reachabilityKey(active)
    let changed = known.withLock { known in
      guard known.key != key else { return false }
      known.key = key
      known.seen = []
      return true
    }
    if changed { reach?.forget() }
    return active
  }

  /// This address is known to be this account's server, here and now.
  private func isVerified(_ active: SessionManager.Current, _ endpoint: ServerURL, _ place: String?) -> Bool {
    guard let entry = places.entry(endpoint, place) else { return false }
    return active.secret.verified.contains(entry) || known.withLock { $0.seen.contains("\(active.session.generation) \(entry)") }
  }

  private func requireIdentity(_ active: SessionManager.Current, _ endpoint: ServerURL, _ place: String?) async throws {
    if isVerified(active, endpoint, place) { return }
    let isPrivate: Bool
    do {
      isPrivate = try await places.isPrivate(endpoint)
    } catch let error as ServerUnavailable {
      reach?.failed()
      throw error
    }
    if isPrivate {
      report(active, .unverifiedNetwork, place)
      throw ServerUnavailable(error: .unverifiedNetwork, why: "a new network")
    }
    try await identifying.withLock {
      if isVerified(active, endpoint, place) { return }
      // Who waited does not ask again what was not answered to the one before.
      guard reach?.mayTry() == true else { throw places.unavailable("the server did not answer a moment ago") }
      let answer = try await identify(active, endpoint, place, allowPrivate: false)
      verified(active, endpoint, answer, place)
      if answer == .same, isVerified(active, endpoint, place) { return }
      reach?.failed()
      throw places.unavailable(answer == .unknown ? "no answer" : "not this account's server")
    }
  }

  private func report(_ active: SessionManager.Current, _ kind: Trouble.Kind?, _ place: String?) {
    // A late answer says nothing about the session, or the address, that came after.
    guard sessions.active?.session == active.session else { return }
    let next = kind.map { Trouble(session: active.session, endpoint: active.secret.endpoint, kind: $0, place: place) }
    known.withLock { known in
      // What it was found to be is more than not knowing it.
      if next?.kind == .unverifiedNetwork, let now = known.trouble, now.kind == .notThisServer, now.session == next?.session,
         now.endpoint == next?.endpoint, now.place == next?.place { return }
      known.trouble = next
    }
    refreshLink()
  }

  private enum Identity { case same, other, unauthorized, unknown }

  private func verified(_ active: SessionManager.Current, _ endpoint: ServerURL, _ answer: Identity, _ place: String?) {
    if answer == .unknown { return }
    guard answer == .same else {
      log.warning("session", "the server's identity: \(answer)")
      return report(active, .notThisServer, place)
    }
    // Over plain http the answer proves something about the network it came from, if it came from one.
    guard places.isSafe(endpoint) || places.place() == place, let entry = places.entry(endpoint, place),
          sessions.active?.session == active.session else { return }
    known.withLock { _ = $0.seen.insert("\(active.session.generation) \(entry)") }
    report(active, nil, place)
    Task { [sessions, log] in
      do {
        try await sessions.update(active.session) { secret in
          if secret.endpoint == active.secret.endpoint { secret.verified = Self.remembered(secret.verified, entry) }
        }
      } catch {
        log.error("session", "a verified address could not be kept", error)
      }
    }
  }

  private static func remembered(_ verified: [String], _ entry: String) -> [String] { (verified.filter { $0 != entry } + [entry]).suffix(maxVerified) }

  /// Who the server says the token is. Never asked of an address that became a private one meanwhile.
  private func identify(_ active: SessionManager.Current, _ endpoint: ServerURL, _ place: String?, allowPrivate: Bool) async throws -> Identity {
    let scope = scope(active, endpoint, place, allowPrivate: allowPrivate)
    do {
      let answer = try await ask(endpoint, scope, ["users", "me"], pinned: allowPrivate ? nil : places.pin(endpoint))
      if answer.code == 200, let id = answer.text("id") { return RemoteId(id) == active.session.account.userId ? .same : .other }
      return answer.isServersRefusal ? .unauthorized : .unknown
    } catch is ServerUnavailable {
      return .unknown
    }
  }

  private func confirm(_ active: SessionManager.Current) {
    let mine = known.withLock { known in
      if known.confirming == active.session {
        known.confirmAgain = true
        return false
      }
      known.confirming = active.session
      known.confirmAgain = false
      return true
    }
    guard mine, let endpoint = ServerURL(active.secret.endpoint) else { return }
    Task { [self] in
      defer {
        let again = known.withLock { known in
          guard known.confirming == active.session else { return false }
          known.confirming = nil
          return known.confirmAgain
        }
        if again, sessions.active?.session == active.session { confirm(active) }
      }
      let place = places.place()
      // A gateway in front that refuses everything refuses a ping, which the server answers to anyone.
      guard isVerified(active, endpoint, place), (try? await identify(active, endpoint, place, allowPrivate: true)) == .unauthorized,
            (try? await pings(endpoint, place)) == true, places.isSafe(endpoint) || place == places.place(),
            sessions.active?.secret.endpoint == active.secret.endpoint else { return }
      log.warning("session", "the server ended the session")
      await sessions.onUnauthorized(active.session, fromVerifiedServer: true)
    }
  }

  private func pings(_ endpoint: ServerURL, _ place: String?) async throws -> Bool {
    let scope = RequestScope(
      server: endpoint, headers: headers(endpoint), cookies: cookies?.epoch(), guardian: places.guardian(place, allowPrivate: true)
    )
    let answer = try await ask(endpoint, scope, ["server", "ping"], pinned: nil)
    return answer.code == 200 && answer.text("res") == "pong"
  }

  /// `GET /server/ping`'s answer, or nil when there is nobody to ask.
  private func probe() async -> Bool? {
    guard let active = current(), let endpoint = ServerURL(active.secret.endpoint) else { return nil }
    do {
      return try await probe(active, endpoint)
    } catch let error as ServerUnavailable {
      if await isDenied(endpoint, error) { report(active, .localNetworkDenied, places.place()) }
      return false
    } catch {
      return false
    }
  }

  private func probe(_ active: SessionManager.Current, _ endpoint: ServerURL) async throws -> Bool? {
    let place = places.place()
    let isVerified = isVerified(active, endpoint, place)
    let isPrivate = isVerified ? false : try await places.isPrivate(endpoint)
    // Never the token. On an unverified private network nothing at all.
    let scope = isPrivate ? nil : RequestScope(
      server: endpoint, headers: headers(endpoint), cookies: cookies?.epoch(), guardian: places.guardian(place, allowPrivate: isVerified)
    )
    let answer = try await ask(endpoint, scope, ["server", "ping"], pinned: scope == nil || isVerified ? nil : places.pin(endpoint))
    if let to = answer.redirect, answer.url.isUpgraded(by: to) {
      log.info("session", "the server moves to https")
      return await use(active.session, endpoint.upgraded)
    }
    guard answer.code == 200, answer.text("res") == "pong" else { return false }
    if known.withLock({ $0.trouble?.kind == .localNetworkDenied }) { report(active, nil, place) }
    if isVerified { return true }
    if isPrivate {
      report(active, .unverifiedNetwork, place)
      return true
    }
    let who = try await identify(active, endpoint, place, allowPrivate: false)
    verified(active, endpoint, who, place)
    return who == .same
  }

  private func ask(_ endpoint: ServerURL, _ scope: RequestScope?, _ path: [String], pinned: IPAddress?) async throws -> Answer {
    try await plain.send(Outgoing(url: endpoint.appending(path).clean, scope: scope, pinned: pinned, deadline: Reachability.probeTimeout, limit: Outgoing.small))
  }

  // MARK: The user's word

  private func isStill(_ endpoint: ServerURL, _ place: String?) -> Bool { places.isSafe(endpoint) || places.place() == place }

  private func linked(_ account: AccountKey, _ endpoint: ServerURL, _ place: String?) async {
    if let key = try? await places.accountKey(endpoint, place) { onServer(account, key) }
  }

  /// What came of asking an address to be the account's.
  public enum Asked: Sendable { case yes, anotherServer, noAnswer }

  /// Whether an address can be moved to without the user.
  public enum Standing: Sendable {
    case usable
    /// A private plain http address that was never verified on this network.
    case newNetwork
    /// Not one of the account's.
    case unconfirmed
  }

  private static func asked(_ identity: Identity?) -> Asked {
    switch identity {
    case .same: .yes
    case .other, .unauthorized: .anotherServer
    case .unknown, nil: .noAnswer
    }
  }

  /// The user, here and now, made `endpoint` another address of this account's server. It becomes one, for `use` too, only if
  /// this account's server answers there.
  public func allow(_ session: Session, _ endpoint: ServerURL) async -> Bool { await allowing(session, endpoint) == .yes }

  /// `allow`, with what came of it.
  public func allowing(_ session: Session, _ endpoint: ServerURL) async -> Asked {
    guard let active = sessions.active, active.session == session else { return .noAnswer }
    let place = places.place()
    guard let entry = places.entry(endpoint, place) else { return .noAnswer }
    let answer = Self.asked(try? await identify(active, endpoint, place, allowPrivate: true))
    guard answer == .yes else { return answer }
    guard isStill(endpoint, place) else { return .noAnswer }
    await linked(active.session.account, endpoint, place)
    let kept = (try? await sessions.update(session) {
      $0.origins.insert(endpoint.origin)
      $0.verified = Self.remembered($0.verified, entry)
    }) ?? false
    return kept ? .yes : .noAnswer
  }

  /// Asks nobody but a name server.
  public func standing(_ session: Session, _ endpoint: ServerURL) async -> Standing {
    guard let active = sessions.active, active.session == session else { return .unconfirmed }
    let isSecured = ServerURL(active.secret.endpoint)?.isSecured(by: endpoint) ?? false
    guard isSecured || active.secret.origins.contains(endpoint.origin) else { return .unconfirmed }
    let isKnown = places.entry(endpoint, places.place()).map(active.secret.verified.contains) ?? false
    if isKnown { return .usable }
    do {
      return try await places.isPrivate(endpoint) ? .newNetwork : .usable
    } catch {
      // No such host from here. Asking proves who answers over https alone; a plain address may be a private one at the next
      // look, so it is not used without the user's yes.
      return endpoint.isHTTPS || endpoint.isLoopback ? .usable : .unconfirmed
    }
  }

  /// Moves `session` to `endpoint`, the address up to and including `/api`, if it is one of the account's and this account's
  /// server answers there. Until then, and otherwise, everything keeps using the old address. A private plain http address is
  /// not asked on a network where it was never verified.
  public func use(_ session: Session, _ endpoint: ServerURL) async -> Bool { await move(session, endpoint) == .yes }

  /// `use`, with what came of it.
  public func move(_ session: Session, _ endpoint: ServerURL) async -> Asked {
    guard let active = sessions.active, active.session == session else { return .noAnswer }
    let place = places.place()
    let isSecured = ServerURL(active.secret.endpoint)?.isSecured(by: endpoint) ?? false
    guard isSecured || active.secret.origins.contains(endpoint.origin), let entry = places.entry(endpoint, place) else { return .noAnswer }
    let isKnown = active.secret.verified.contains(entry)
    if !isKnown, (try? await places.isPrivate(endpoint)) != false { return .noAnswer }
    let answer = Self.asked(try? await identify(active, endpoint, place, allowPrivate: isKnown))
    guard answer == .yes else { return answer }
    guard isStill(endpoint, place) else { return .noAnswer }
    if isSecured { await linked(active.session.account, endpoint, place) }
    let done = (try? await sessions.update(session) {
      $0.endpoint = endpoint.text
      $0.origins.insert(endpoint.origin)
      $0.verified = Self.remembered($0.verified, entry)
    }) ?? false
    if done {
      _ = current()
      refreshLink()
    }
    return done ? .yes : .noAnswer
  }

  /// Finds the API of an address the user typed, on the network the search began on. Sends nothing of the session.
  public var discovery: Discovery {
    Discovery(plain, cookies: cookies, localNetwork: localNetwork, guardian: { [places] in places.staying(places.place()) }) {
      [headers] in headers($0)
    }
  }

  public func approveNetwork(_ session: Session, _ shown: UnverifiedNetwork) async -> Bool {
    guard let active = sessions.active, active.session == session, let endpoint = ServerURL(active.secret.endpoint) else { return false }
    guard let place = places.place(), place == shown.id else {
      // Another network, and another question.
      known.withLock { $0.trouble = nil }
      refreshLink()
      reach?.networkChanged()
      return false
    }
    guard let answer = try? await identify(active, endpoint, place, allowPrivate: true) else { return false }
    verified(active, endpoint, answer, place)
    _ = await check()
    return answer == .same
  }
}

/// Whether the app is active, which it mostly is not under something of the system's.
public struct Front: Equatable, Sendable {
  public internal(set) var isActive = false
  /// How often it became active. It can stop being so for too short a time for a reader of a `LiveValue` to see.
  public internal(set) var returns = 0
}

/// Whether a screen of the app is up.
public final class Foreground: Sendable {
  public let isUp = LiveValue(false)
  public let front = LiveValue(Front())
  public init() {}
  public func set(_ up: Bool, isActive active: Bool) {
    isUp.set(up)
    front.update {
      if active, !$0.isActive { $0.returns += 1 }
      $0.isActive = active
    }
  }
}

/// The body of a successful answer. Throws `AppError`, never an error of the transport.
func answering(isOffline: () -> Bool, _ send: () async throws -> Answer) async throws -> Data {
  let answer: Answer
  do {
    answer = try await send()
  } catch let error as ServerUnavailable {
    throw error.error
  } catch let error as CancellationError {
    throw error
  } catch {
    throw isOffline() ? AppError.offline : AppError.unreachable
  }
  if answer.isForeign || answer.isRedirect { throw AppError.unreachable }
  if (200..<300).contains(answer.code) { return answer.body }
  throw AppError(code: answer.code, body: answer.body)
}

extension AppError {
  init(code: Int, body: Data) {
    let sent = (parsedJSON(body) as? [String: Any])?["message"]
    let message = sent as? String ?? (sent as? [Any]).map { $0.compactMap { $0 as? String }.joined(separator: "\n") }
    switch code {
    case 401: self = .unauthorized
    case 403: self = .forbidden
    // A route this server does not have, as opposed to a thing that is not there.
    case 404 where (message ?? "").hasPrefix("Cannot "): self = .unsupported
    case 404, 410: self = .gone
    case 507: self = .quota
    case 400 where (message ?? "").hasPrefix("Quota "): self = .quota
    case 400...499: self = .validation(ServerText.lines(message))
    default: self = .unreachable
    }
  }
}
