import Foundation
import Synchronization

/// Cookies of proxies in front of the server, kept across restarts until sign-out, and sent back to the origin that set them.
/// The server's own are left out: which token is sent is the session's decision.
public final class ProxyCookies: Sendable {
  struct Stored: Codable, Hashable, Sendable, CustomStringConvertible, CustomReflectable {
    let origin: String
    let name: String
    let value: String
    let path: String
    /// Nil until sign-out.
    let expiresAt: Date?
    let secure: Bool

    var description: String { "Stored(\(name))" }
    var customMirror: Mirror { Mirror(self, children: ["name": name]) }
  }

  /// The cookies as they are until the next `clear`; what arrives after it is dropped.
  struct Epoch: Sendable {
    let cookies: ProxyCookies
    let number: Int

    func load(_ url: ServerURL) -> [Stored] { cookies.load(number, url) }
    func save(_ url: ServerURL, _ response: HTTPURLResponse) { cookies.save(number, url, response) }
  }

  private struct State {
    var number = 0
    var cookies: [Stored]?
  }

  private let item: SealedValue<[Stored]>
  private let now: @Sendable () -> Date
  private let state = Mutex(State())
  static let name = "cookies"
  private static let limit = 100

  public convenience init(_ vault: any SecretVault, onProblem: @escaping @Sendable (any Error) -> Void = { _ in }) {
    self.init(SealedValue(vault, Self.name, onProblem: onProblem))
  }

  init(_ item: SealedValue<[Stored]>, now: @escaping @Sendable () -> Date = { Date() }) {
    self.item = item
    self.now = now
  }

  func epoch() -> Epoch { Epoch(cookies: self, number: state.withLock { $0.number }) }

  private func all(_ state: inout State) -> [Stored] {
    let found = state.cookies ?? item.read() ?? []
    state.cookies = found
    return found
  }

  private func load(_ number: Int, _ url: ServerURL) -> [Stored] {
    state.withLock { state in
      guard number == state.number else { return [] }
      return all(&state).filter { cookie in
        cookie.origin == url.origin && cookie.expiresAt.map { $0 > now() } ?? true && (url.isHTTPS || !cookie.secure)
          && Self.matches(url.path, cookie.path)
      }
    }
  }

  private static func matches(_ path: String, _ of: String) -> Bool {
    path == of || (path.hasPrefix(of) && (of.hasSuffix("/") || path.dropFirst(of.count).first == "/"))
  }

  private func save(_ number: Int, _ url: ServerURL, _ response: HTTPURLResponse) {
    guard let at = url.url, let set = response.value(forHTTPHeaderField: "Set-Cookie") else { return }
    let received = HTTPCookie.cookies(withResponseHeaderFields: ["Set-Cookie": set], for: at)
      .filter { !$0.name.lowercased().hasPrefix("immich_") }
    guard !received.isEmpty else { return }
    state.withLock { state in
      guard number == state.number else { return }
      var cookies = all(&state).filter { old in
        !received.contains { old.origin == url.origin && old.name == $0.name && old.path == $0.path }
      }
      cookies += received.filter { $0.expiresDate.map { $0 > now() } ?? true }.map {
        Stored(origin: url.origin, name: $0.name, value: $0.value, path: $0.path, expiresAt: $0.expiresDate, secure: $0.isSecure)
      }
      cookies = cookies.suffix(Self.limit)
      guard cookies != state.cookies else { return }
      state.cookies = cookies
      // They are asked for again after the next start.
      try? item.write(cookies)
    }
  }

  /// Fails when they are still on the device.
  public func clear() throws {
    try state.withLock { state in
      state.number += 1
      state.cookies = []
      try item.delete()
    }
  }
}
