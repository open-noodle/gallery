import CoreModel
import Foundation

/// The request was not sent, or its answer was not the server's.
public struct ServerUnavailable: Error, CustomStringConvertible {
  public let error: AppError
  let why: String
  /// What URLSession said, if it said something.
  var cause: URLError.Code?
  /// TLS failed: an unknown authority, a wrong name, or a certificate the server wants and did not get.
  var isHandshake = false

  public var description: String { cause.map { "\(why) (\($0.rawValue))" } ?? why }
}

/// What may be sent where. https proves who answers; a loopback address is this device. Plain http does not: on another
/// network another machine may have the same private address, so what is secret goes there only on a network where the
/// address was verified before, and not if the network has changed since.
package struct Places: Sendable {
  let network: any NetworkState
  let resolve: Resolve

  package init(network: any NetworkState, resolve: @escaping Resolve = systemResolve) {
    self.network = network
    self.resolve = resolve
  }

  package func place() -> String? { network.fingerprint().flatMap { $0.isEmpty ? nil : $0 } }

  package func isSafe(_ url: ServerURL) -> Bool { url.isHTTPS || url.isLoopback }

  /// By its name or by what it resolves to. Asks a name server. A Tailscale address reached through Tailscale is not: its
  /// tunnel proves who answers, as https does, so it is used on any network without a question (owner, 2026-12-04).
  package func isPrivate(_ url: ServerURL) async throws -> Bool {
    if isSafe(url) { return false }
    if try await tunneled(url) != nil { return false }
    return try await isPrivateAddress(url)
  }

  /// As the address alone says, whatever carries it.
  private func isPrivateAddress(_ url: ServerURL) async throws -> Bool {
    if isSafe(url) { return false }
    if isPrivateHost(url.host) { return true }
    return try await addresses(url).contains(where: \.isPrivate)
  }

  /// Where a plain http request goes through Tailscale's tunnel: the address, when the device is on a tailnet and every
  /// address of the server is a Tailscale one. A name that means something on one network only is never one.
  private func tunneled(_ url: ServerURL) async throws -> IPAddress? {
    guard network.isOnTailnet else { return nil }
    let found: [IPAddress]
    if let literal = IPAddress(url.host) {
      found = [literal]
    } else if isPrivateHost(url.host) {
      return nil
    } else {
      found = try await addresses(url)
    }
    guard let first = found.first, found.allSatisfy(\.isTailscale) else { return nil }
    return first
  }

  /// Through Tailscale's tunnel, now.
  func isTunneled(_ address: IPAddress) -> Bool { address.isTailscale && network.isOnTailnet }

  private func addresses(_ url: ServerURL) async throws -> [IPAddress] {
    do {
      return try await resolve(url.host)
    } catch is CancellationError {
      throw CancellationError()
    } catch {
      throw unavailable("no such host")
    }
  }

  /// Which machine a request to a public plain http address is for. A name may mean another one at the next look, so the
  /// request goes to this one. Nil where that proves nothing more: over https, or on this device.
  func pin(_ url: ServerURL) async throws -> IPAddress? {
    if isSafe(url) { return nil }
    if let through = try await tunneled(url) { return through }
    let found = isPrivateHost(url.host) ? [] : try await addresses(url)
    guard let first = found.first, !found.contains(where: \.isPrivate) else {
      throw ServerUnavailable(error: .unverifiedNetwork, why: "a new network")
    }
    return first
  }

  /// How a verified address is remembered; nil where it cannot be verified.
  package func entry(_ url: ServerURL, _ place: String?) -> String? { isSafe(url) ? url.origin : place.map { "\(url.origin) \($0)" } }

  /// By what a server is known for the accounts on it: a private address only together with its network. Nil where that is not
  /// known, and the address says nothing.
  /// The address alone, through a tunnel or not: the keys accounts were saved under stay theirs.
  package func accountKey(_ url: ServerURL, _ place: String?) async throws -> String? {
    try await isPrivateAddress(url) ? place.map { "\(url.origin) \($0)" } : url.origin
  }

  /// The keys of the same address before it had https.
  package func accountKeysBefore(_ url: ServerURL, _ place: String?) -> [String] {
    guard url.isHTTPS else { return [] }
    var plain = url
    plain.isHTTPS = false
    var all = [plain]
    if url.port == 443 {
      plain.port = 80
      all.append(plain)
    }
    return all.flatMap { before in [before.origin] + (place.map { ["\(before.origin) \($0)"] } ?? []) }
  }

  func unavailable(_ why: String, _ cause: URLError.Code? = nil, isHandshake: Bool = false) -> ServerUnavailable {
    ServerUnavailable(error: network.isConnected ? .unreachable : .offline, why: why, cause: cause, isHandshake: isHandshake)
  }

  /// Holds what is asked over plain http to the network the user was on.
  package func staying(_ place: String?) -> Guardian {
    let objection = { @Sendable (url: ServerURL) in isSafe(url) || self.place() == place ? nil : unavailable("the network changed") }
    return Guardian({ url, _ in objection(url) }, answered: objection)
  }

  /// Asked in the moment a request is handed over. `stillValid` is asked too.
  package func guardian(_ place: String?, allowPrivate: Bool, stillValid: @escaping @Sendable () -> Bool = { true }) -> Guardian {
    Guardian { url, pinned in
      if !stillValid() { return ServerUnavailable(error: .unauthorized, why: "the session is over") }
      if isSafe(url) { return nil }
      // Through the tunnel the network below says nothing about who answers.
      if let pinned, isTunneled(pinned) { return nil }
      if place == nil || self.place() != place { return unavailable("the network changed") }
      if allowPrivate { return nil }
      if let pinned, !pinned.isPrivate, !isPrivateHost(url.host) { return nil }
      return ServerUnavailable(error: .unverifiedNetwork, why: "a new network")
    } answered: { url in
      isSafe(url) || self.place() == place ? nil : unavailable("the network changed")
    }
  }
}

/// Whether a request may still go out, here and now, and whether its answer still counts.
package struct Guardian: Sendable {
  /// What speaks against it; nil when nothing does.
  let objection: @Sendable (_ url: ServerURL, _ pinned: IPAddress?) -> ServerUnavailable?
  let answered: @Sendable (_ url: ServerURL) -> ServerUnavailable?

  init(
    _ objection: @escaping @Sendable (ServerURL, IPAddress?) -> ServerUnavailable?,
    answered: @escaping @Sendable (ServerURL) -> ServerUnavailable? = { _ in nil }
  ) {
    self.objection = objection
    self.answered = answered
  }

  static let none = Guardian { _, _ in nil }
}
