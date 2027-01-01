import CoreAPI
import CoreModel
import Foundation

public enum Discovered: Sendable {
  /// The endpoint ends in `/api` and answered a ping.
  case found(ServerURL)
  /// The address sends elsewhere, where nothing but a bare ping went. The user decides.
  case elsewhere(ServerURL)
  case unreachable
  /// The server is on the local network and the user has not let this app use it.
  case localNetworkDenied
  /// TLS failed: an unknown authority, a wrong name, or a certificate the server wants and did not get.
  case handshake
  /// Something answers, but not a Gallery or Immich server.
  case notAServer
}

/// Finds the API of a typed address: `/.well-known/immich` if it is there, else `/api`. Follows no redirect, except from http to
/// https at the same address. Another server, named by a redirect or a well-known file, is reported for the user to confirm,
/// never one without https in place of one with it. Touches nothing the signed-in session uses.
public struct Discovery: Sendable {
  private let wire: Wire
  private let cookies: ProxyCookies?
  private let headers: @Sendable (ServerURL) -> [CustomHeader]
  private let localNetwork: LocalNetwork
  /// Made when a search begins: it is about one network.
  private let makeGuardian: @Sendable () -> Guardian
  private var guardian = Guardian.none
  /// For each request, in seconds.
  private let deadline: Double

  package init(
    _ wire: Wire, cookies: ProxyCookies? = nil, localNetwork: LocalNetwork = LocalNetwork(),
    guardian: @escaping @Sendable () -> Guardian = { .none }, deadline: Double = 5,
    headers: @escaping @Sendable (ServerURL) -> [CustomHeader]
  ) {
    self.wire = wire
    self.deadline = deadline
    makeGuardian = guardian
    self.cookies = cookies
    self.headers = headers
    self.localNetwork = localNetwork
  }

  public func resolve(_ address: ServerAddress) async throws -> Discovered {
    var here = self
    here.guardian = makeGuardian()
    return try await here.search(address)
  }

  /// Typed without a scheme, an address that https cannot reach, or whose handshake fails, is tried over plain http: what
  /// answers there is found as plain http, and the sign-in form warns before anything secret goes to it.
  private func search(_ address: ServerAddress) async throws -> Discovered {
    let found = try await search(address.url)
    guard let plain = address.withoutTLS else { return found }
    switch found {
    case .handshake, .unreachable:
      let there = try await search(plain)
      switch there {
      case .found, .elsewhere: return there
      default: return found
      }
    default: return found
    }
  }

  /// Asks again once the user has let the app use the local network, which the first request made the system ask for.
  private func search(_ url: ServerURL) async throws -> Discovered {
    for _ in 0..<Self.tries {
      do {
        if let found = try await find(url) { return found }
        return try await find(url.upgraded) ?? .notAServer
      } catch let error as ServerUnavailable {
        if error.isHandshake { return .handshake }
        guard localNetwork.mayExplain(error.cause, url) else { return .unreachable }
        let answer = await localNetwork.answer(url)
        try Task.checkCancellation()
        switch answer {
        case .allowed: continue
        case .denied: return .localNetworkDenied
        case .unrelated: return .unreachable
        }
      }
    }
    return .unreachable
  }

  /// A connection may open and close more than once before it stays open.
  private static let tries = 4

  /// Waits until the user lets the app reach `address` on the local network, in the Settings app perhaps. False when the caller
  /// is cancelled.
  public func opened(_ address: ServerAddress) async -> Bool { await localNetwork.opened(address.url) }

  /// Nil when it moved to https.
  private func find(_ base: ServerURL) async throws -> Discovered? {
    let known = base.appending([".well-known", "immich"])
    let answer = try await get(known, base)
    if let to = answer.redirect { return known.isUpgraded(by: to) ? nil : elsewhere(base, to) }
    if answer.isRedirect { return .notAServer }
    let said = endpoint(in: answer, base).flatMap { $0.path.utf8.count <= ServerURL.longestPath ? $0 : nil }
    let endpoint = said ?? Self.api(of: base)
    if endpoint.sameOrigin(base) { return try await ping(endpoint, base) }
    if base.isSecured(by: endpoint) { return try await ping(endpoint, endpoint) }
    return try await named(endpoint, base)
  }

  private func elsewhere(_ base: ServerURL, _ to: ServerURL) -> Discovered { base.isHTTPS && !to.isHTTPS ? .notAServer : .elsewhere(to) }

  /// The well-known file names another server: it has to be one, and is told nothing.
  private func named(_ endpoint: ServerURL, _ base: ServerURL) async throws -> Discovered {
    if base.isHTTPS, !endpoint.isHTTPS { return try await ping(Self.api(of: base), base) }
    return pings(try await call(Self.ping(of: endpoint), nil)) ? .elsewhere(endpoint) : .notAServer
  }

  private func ping(_ endpoint: ServerURL, _ base: ServerURL) async throws -> Discovered {
    let answer = try await get(Self.ping(of: endpoint), base)
    if let to = answer.redirect { return elsewhere(base, to) }
    if (502...504).contains(answer.code) { return .unreachable }
    return pings(answer) ? .found(endpoint) : .notAServer
  }

  private func pings(_ answer: Answer) -> Bool { answer.code == 200 && answer.text("res") == "pong" }
  private static func ping(of endpoint: ServerURL) -> ServerURL { endpoint.appending(["server", "ping"]) }

  private func endpoint(in answer: Answer, _ base: ServerURL) -> ServerURL? {
    let named = (answer.json?["api"] as? [String: Any])?["endpoint"] as? String
    guard answer.code == 200, let text = named?.trimmingCharacters(in: .whitespaces), !text.isEmpty else { return nil }
    if text.hasPrefix("/") {
      let path = (base.path.hasSuffix("/") ? String(base.path.dropLast()) : base.path) + text
      guard var here = ServerURL(String(base.clean.with(path: "/").text.dropLast()) + path) else { return nil }
      (here.user, here.password) = (base.user, base.password)
      here.query = nil
      return Self.api(of: here)
    }
    guard var url = ServerURL(text.contains("://") ? text : "https://" + text)?.clean else { return nil }
    url.query = nil
    // A proxy's password belongs to the server it was typed for.
    if url.sameOrigin(base) { (url.user, url.password) = (base.user, base.password) }
    return Self.api(of: url)
  }

  private static func api(of url: ServerURL) -> ServerURL {
    var path = url.path
    while path.hasSuffix("/") { path.removeLast() }
    return url.with(path: path.hasSuffix("/api") ? path : path + "/api")
  }

  /// The user's headers, user name and password go to `base`, the address they typed, and nowhere else.
  func get(_ url: ServerURL, _ base: ServerURL) async throws -> Answer {
    guard url.sameOrigin(base) else { return try await call(url, nil) }
    return try await call(url, RequestScope(server: base, headers: headers(base), cookies: cookies?.epoch(), guardian: guardian))
  }

  private func call(_ url: ServerURL, _ scope: RequestScope?) async throws -> Answer {
    try await wire.send(Outgoing(url: url.clean, scope: scope, deadline: deadline, limit: Outgoing.small))
  }
}
