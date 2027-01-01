import CoreAPI
import CoreModel
import Foundation
import Network
import Synchronization

/// What the system makes of one connection to a server.
enum LocalNetworkSign: Sendable {
  /// It is held back: the user has not let this app use the local network, or is being asked right now. iOS says the same of
  /// both, and has no way to ask which it is (TN3179).
  case closed
  /// It connects, or fails for a reason of its own.
  case open
}

/// Connects to a server and tells every change of the sign, until what it returns is called.
typealias WatchLocalNetwork = @Sendable (_ server: ServerURL, _ tell: @escaping @Sendable (LocalNetworkSign) -> Void) -> @Sendable () -> Void

/// Tells the question for the local network from the answer "Don't Allow". The one sign of the question is that the app is not
/// active while it is on screen: as long as it is not, nothing is decided. In front again the connection is open if the user
/// allowed it, and if it stays closed they did not. Where no question comes, as when it was answered before, that is `patience`.
public struct LocalNetwork: Sendable {
  enum Answer: Equatable {
    /// It was closed, and is not any more: what failed may work now.
    case allowed
    case denied
    /// Something else is why the server does not answer.
    case unrelated
  }

  /// In seconds: until the question is on screen, and after it until the system lets a connection through.
  static let patience = 2.0

  private let active: LiveValue<Bool>
  private let timers: any Timers
  private let watch: WatchLocalNetwork

  /// `active`: whether the app is active, which it is not under a question of the system's.
  public init(active: LiveValue<Bool> = .fixed(true)) { self.init(active: active, timers: SystemTimers(), watch: watchLocalNetwork) }

  init(active: LiveValue<Bool>, timers: any Timers, watch: @escaping WatchLocalNetwork) {
    self.active = active
    self.timers = timers
    self.watch = watch
  }

  /// Whether `error` can come of it. URLSession says there is no network at all; a name of the local network is not found, since
  /// looking it up needs the same permission; and a request may wait under the question until its time is up.
  func mayExplain(_ error: URLError.Code?, _ server: ServerURL) -> Bool {
    switch error {
    case .notConnectedToInternet: true
    case .cannotFindHost, .dnsLookupFailed: server.host.lowercased().hasSuffix(".local")
    case .timedOut: !active.value
    default: false
    }
  }

  private enum Event { case sign(LocalNetworkSign), active(Bool), late(Int) }

  /// Why `server` did not answer. Waits as long as the user is being asked.
  func answer(_ server: ServerURL) async -> Answer {
    await following(server) { events, tell in
      var sign: LocalNetworkSign?, isActive = active.value
      var asked = !isActive, turn = 0, stopTimer: (@Sendable () -> Void)?
      defer { stopTimer?() }
      func wait() {
        stopTimer?()
        turn += 1
        let now = turn
        stopTimer = timers.after(Self.patience) { tell(.late(now)) }
      }
      if isActive { wait() }
      for await event in events {
        switch event {
        case let .sign(new):
          if new == .closed { asked = true }
          sign = new
        case let .active(now):
          if now, !isActive { wait() }
          if !now {
            asked = true
            turn += 1
          }
          isActive = now
        case let .late(of): if of == turn { return sign == .closed ? .denied : .unrelated }
        }
        if isActive, sign == .open { return asked ? .allowed : .unrelated }
      }
      return .unrelated
    }
  }

  /// Waits until a connection to `server` that is closed opens, as when the user allows it in the Settings app. False when the
  /// caller is cancelled.
  func opened(_ server: ServerURL) async -> Bool {
    await following(server) { events, _ in
      var wasClosed = false, sign: LocalNetworkSign?, isActive = active.value
      for await event in events {
        switch event {
        case let .sign(new):
          if new == .closed { wasClosed = true }
          sign = new
        case let .active(now): isActive = now
        case .late: break
        }
        if isActive, wasClosed, sign == .open { return true }
      }
      return false
    }
  }

  private func following<T>(_ server: ServerURL, _ body: (AsyncStream<Event>, _ tell: @escaping @Sendable (Event) -> Void) async -> T) async -> T {
    let (events, out) = AsyncStream<Event>.makeStream()
    let tell = { @Sendable (event: Event) in _ = out.yield(event) }
    let stop = watch(server) { tell(.sign($0)) }
    let looking = Task { [active] in for await now in active.values() { tell(.active(now)) } }
    defer {
      stop()
      looking.cancel()
    }
    return await body(events, tell)
  }
}

/// The system goes on with the connection by itself once the user allows it, which is what tells.
private let watchLocalNetwork: WatchLocalNetwork = { server, tell in
  guard let port = NWEndpoint.Port(rawValue: UInt16(clamping: server.port)) else {
    tell(.open)
    return {}
  }
  let connection = NWConnection(host: .init(server.host), port: port, using: .tcp)
  let wasClosed = Mutex(false)
  @Sendable func say(_ sign: LocalNetworkSign) {
    wasClosed.withLock { $0 = sign == .closed }
    tell(sign)
  }
  connection.stateUpdateHandler = { [weak connection] state in
    let isHeldBack = connection?.currentPath?.unsatisfiedReason == .localNetworkDenied
    switch state {
    // Looking up a name of the local network is refused like this.
    case .waiting(.dns(DNSServiceErrorType(kDNSServiceErr_PolicyDenied))): say(.closed)
    case .waiting, .failed: say(isHeldBack ? .closed : .open)
    case .ready: say(.open)
    // It tries again: what held it back is gone, even where nobody answers.
    case .preparing: if !isHeldBack, wasClosed.withLock({ $0 }) { say(.open) }
    default: break
    }
  }
  connection.start(queue: .global(qos: .userInitiated))
  return { connection.cancel() }
}

/// Whether the user has not let this app use the local network, which is why `server` did not answer. At once, so also while
/// they are being asked: for a session, which tries again by itself.
public typealias LocalNetworkDenied = @Sendable (_ server: ServerURL) async -> Bool

public let systemLocalNetworkDenied: LocalNetworkDenied = { server in
  let (signs, out) = AsyncStream<LocalNetworkSign>.makeStream()
  let stop = watchLocalNetwork(server) { out.yield($0) }
  let stopTimer = SystemTimers().after(1) { out.finish() }
  defer {
    stop()
    stopTimer()
  }
  for await sign in signs { return sign == .closed }
  return false
}
