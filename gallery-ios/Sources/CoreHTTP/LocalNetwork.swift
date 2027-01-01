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

/// Tells the question for the local network from the answer "Don't Allow". iOS asks once, and never says that it is asking: some
/// devices keep the app active under the question. What can be seen is the answer, as the app becomes active again then. So a
/// closed connection is waited for until that, unless the question was answered before. Closed still, the answer was no.
public struct LocalNetwork: Sendable {
  enum Answer: Equatable {
    /// It was closed, and is not any more: what failed may work now.
    case allowed
    case denied
    /// Something else is why the server does not answer.
    case unrelated
  }

  /// In seconds: after the question is answered, until the system lets a connection through.
  static let patience = 2.0
  /// How long an answer is waited for, in seconds: it may have been given to a version of the app that did not remember it.
  static let longest = 30.0

  private let front: LiveValue<Front>
  private let answered: @Sendable () -> Bool
  private let remember: @Sendable () -> Void
  private let timers: any Timers
  private let watch: WatchLocalNetwork

  /// `answered`: whether `remember` was called since the app was installed.
  public init(front: LiveValue<Front>, answered: @escaping @Sendable () -> Bool, remember: @escaping @Sendable () -> Void) {
    self.init(front: front, answered: answered, remember: remember, timers: SystemTimers(), watch: watchLocalNetwork)
  }

  /// Where nobody is asked.
  public init() { self.init(front: .fixed(Front(isActive: true)), answered: { true }, remember: {}) }

  init(
    front: LiveValue<Front>, answered: @escaping @Sendable () -> Bool, remember: @escaping @Sendable () -> Void, timers: any Timers,
    watch: @escaping WatchLocalNetwork
  ) {
    self.front = front
    self.answered = answered
    self.remember = remember
    self.timers = timers
    self.watch = watch
  }

  /// Whether `error` can come of it. URLSession says there is no network at all; a name of the local network is not found, since
  /// looking it up needs the same permission; and a request may wait under the question until its time is up.
  func mayExplain(_ error: URLError.Code?, _ server: ServerURL) -> Bool {
    switch error {
    case .notConnectedToInternet: true
    case .cannotFindHost, .dnsLookupFailed: server.host.lowercased().hasSuffix(".local")
    case .timedOut: !front.value.isActive
    default: false
    }
  }

  private enum Event { case sign(LocalNetworkSign), front(Front), late(Int) }

  /// Why `server` did not answer. Waits as long as the user is being asked.
  func answer(_ server: ServerURL) async -> Answer {
    await following(server) { events, tell in
      var sign: LocalNetworkSign?, last = front.value
      var asked = !last.isActive, wasClosed = false, isAnswered = answered(), turn = 0, stopTimer: (@Sendable () -> Void)?
      defer { stopTimer?() }
      func wait(_ seconds: Double) {
        stopTimer?()
        turn += 1
        let now = turn
        stopTimer = timers.after(seconds) { tell(.late(now)) }
      }
      if last.isActive { wait(Self.patience) }
      for await event in events {
        switch event {
        case let .sign(new):
          if new == .closed { (asked, wasClosed) = (true, true) }
          sign = new
        case let .front(now):
          if now.returns != last.returns { isAnswered = true }
          if !now.isActive {
            asked = true
            turn += 1
          } else if now != last {
            wait(Self.patience)
          }
          last = now
        case let .late(of):
          guard of == turn else { continue }
          guard sign == .closed else { return .unrelated }
          if isAnswered {
            remember()
            return .denied
          }
          isAnswered = true
          wait(Self.longest)
        }
        if last.isActive, sign == .open {
          if wasClosed { remember() }
          return asked ? .allowed : .unrelated
        }
      }
      return .unrelated
    }
  }

  /// Waits until a connection to `server` that is closed opens, as when the user allows it in the Settings app. False when the
  /// caller is cancelled.
  func opened(_ server: ServerURL) async -> Bool {
    await following(server) { events, _ in
      var wasClosed = false, sign: LocalNetworkSign?, isActive = front.value.isActive
      for await event in events {
        switch event {
        case let .sign(new):
          if new == .closed { wasClosed = true }
          sign = new
        case let .front(now): isActive = now.isActive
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
    let looking = Task { [front] in for await now in front.values() { tell(.front(now)) } }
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
