import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// What the signed-in server says about itself, read whenever it starts to answer. Until then it is what it said last, from the
/// cache. Nothing of one account's outlives it.
public final class LiveServerFacts: Sendable {
  private struct Following {
    var session: Session?
    var reachable = false
    /// Whose `state` is, and whether the cache was asked for it.
    var account: AccountKey?
    var remembered = false
    var task: Task<Void, Never>?
  }

  public let state = LiveValue(ServerFacts())
  private let sessions: any SessionPort
  private let link: LiveValue<ServerLink?>
  private let transport: @Sendable (Session) -> any HTTPTransport
  private let cache: (any ServerCache)?
  private let following = Mutex(Following())
  private static let key = "facts"

  public init(
    _ sessions: any SessionPort, link: LiveValue<ServerLink?>, cache: (any ServerCache)? = nil,
    transport: @escaping @Sendable (Session) -> any HTTPTransport
  ) {
    self.sessions = sessions
    self.link = link
    self.transport = transport
    self.cache = cache
    sessions.state.observe { [weak self] in self?.follow() }
    link.observe { [weak self] in self?.follow() }
    follow()
  }

  private var active: Session? { if case let .active(session) = sessions.state.value { session } else { nil } }

  private func follow() {
    let session = active, now = link.value
    let reachable = now?.state == .reachable && now?.isAvailable == true
    following.withLock { following in
      guard following.session != session || following.reachable != reachable else { return }
      following.session = session
      following.reachable = reachable
      if following.account != session?.account {
        following.account = session?.account
        following.remembered = false
        state.set(ServerFacts())
      }
      following.task?.cancel()
      following.task = session.map { session in
        Task { [weak self] in
          await self?.remember(session)
          if reachable { await self?.read(session) }
        }
      }
    }
  }

  private func remember(_ session: Session) async {
    let first = following.withLock { following in
      defer { following.remembered = true }
      return !following.remembered
    }
    guard first, let text = try? await cache?.read(session.account, Self.key),
          let known = try? JSONDecoder().decode(ServerFacts.self, from: Data(text.utf8)) else { return }
    following.withLock { following in
      // What the server has said meanwhile counts more.
      if following.account == session.account { state.set(known.updated(by: state.value)) }
    }
  }

  /// After a config event, or because the user asked.
  public func refresh() async { if let session = active { await read(session) } }

  private func read(_ session: Session) async {
    _ = try? await sessions.run(session, work: { [transport] in await ServerFacts.load(transport(session)) }) { [weak self] newer in
      guard let self else { return }
      let known = following.withLock { following -> ServerFacts? in
        guard following.account == session.account else { return nil }
        state.set(state.value.updated(by: newer))
        return state.value
      }
      guard let known, let text = try? JSONEncoder().encode(known) else { return }
      try await cache?.write(session.account, Self.key, String(decoding: text, as: UTF8.self))
    }
  }
}
