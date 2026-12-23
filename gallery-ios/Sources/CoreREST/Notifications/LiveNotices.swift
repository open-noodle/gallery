import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// Gallery's notifications on this phone: each background run and each start in front checks in, reads the account's settings and
/// unread rows, posts what is new and withdraws what was read elsewhere. Nothing is asked of a server without
/// `galleryNotifications` (an older Gallery, stock Immich). One run at a time.
public final class LiveNotices: NoticeSettingsPort, Sendable {
  public struct Parts: Sendable {
    public var sessions: any SessionPort
    public var facts: LiveValue<ServerFacts>
    public var cache: any ServerCache
    public var transport: @Sendable (Session) -> any HTTPTransport
    public var system: any NoticeSystem
    /// The delivery hours and the memory hour of this device.
    public var times: @Sendable () -> NoticeTimes
    public var now: @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    public var zone: @Sendable () -> TimeZone = { .autoupdatingCurrent }
    public var log: @Sendable (String, any Error) -> Void = { _, _ in }

    public init(
      sessions: any SessionPort, facts: LiveValue<ServerFacts>, cache: any ServerCache, transport: @escaping @Sendable (Session) -> any HTTPTransport,
      system: any NoticeSystem, times: @escaping @Sendable () -> NoticeTimes
    ) {
      self.sessions = sessions
      self.facts = facts
      self.cache = cache
      self.transport = transport
      self.system = system
      self.times = times
    }
  }

  private let parts: Parts
  private let turn = Turn()
  private let focus = Mutex<RemoteId?>(nil)
  static let key = "notices"
  static let week: Int64 = 7 * 86_400_000

  public init(_ parts: Parts) { self.parts = parts }

  private var session: Session? { if case let .active(session) = parts.sessions.state.value { session } else { nil } }
  private var now: Int64 { parts.now() }
  private func calls(_ session: Session) -> NotificationCalls { NotificationCalls(transport: parts.transport(session)) }

  public var isAvailable: Bool { session != nil && parts.facts.value.capabilities.contains(.galleryNotifications) }

  /// The space whose page is on screen.
  public var lookingAt: RemoteId? { focus.withLock { $0 } }

  // MARK: Runs

  /// One run: check in, the settings, the rows, what to post and what to withdraw, and the rows read here told to the server.
  public func run() async {
    guard let session, isAvailable else { return }
    await turn.run { [self] in await step(session) }
  }

  private func step(_ session: Session) async {
    let calls = calls(session)
    var permission = await parts.system.permission()
    if permission == .notAsked {
      await parts.system.askQuietly()
      permission = await parts.system.permission()
    }
    var ledger = await ledger(session)
    do {
      if let registeredAt = try await calls.checkIn(permission) { ledger.registeredAt = registeredAt }
    } catch {
      return parts.log("notifications: check-in", error)
    }
    ledger = await flush(ledger, calls)
    guard permission.delivers else { return await save(ledger, session) }
    do {
      let preferences = try await calls.preferences()
      let off = Set(preferences.filter { !$0.isOn }.compactMap { NoticeKind(rawValue: $0.kind) })
      let rows = try await calls.unread()
      var plan = NoticePlanner.plan(rows, off: off, ledger: ledger, now: now, times: parts.times(), zone: parts.zone())
      // The page on screen says it all already.
      if let looking = lookingAt { plan = Self.without(looking, plan) }
      guard self.session == session else { return }
      await parts.system.withdraw(plan.withdraw)
      await parts.system.post(plan.post)
      await save(plan.ledger, session)
    } catch {
      parts.log("notifications: rows", error)
      await save(ledger, session)
    }
  }

  /// Its space's notification is not posted: its rows count as read.
  static func without(_ space: RemoteId, _ plan: NoticePlan) -> NoticePlan {
    var plan = plan
    for notice in plan.post where notice.kind == .spaceNewAssets && notice.target == .space(space) {
      plan.ledger.read(notice.id, rows: notice.rows)
    }
    plan.post.removeAll { $0.kind == .spaceNewAssets && $0.target == .space(space) }
    return plan
  }

  /// Rows read here, told to the server. A refused batch goes row by row, and a refused row counts as told: it is not the
  /// account's, or no longer there. Without an answer they wait for the next run.
  private func flush(_ ledger: NoticeLedger, _ calls: NotificationCalls) async -> NoticeLedger {
    var ledger = ledger
    guard !ledger.outbox.isEmpty else { return ledger }
    let rows = ledger.outbox, at = now
    do {
      try await calls.markRead(rows, at: at)
      ledger.outbox.removeAll { rows.contains($0) }
      return ledger
    } catch where Self.isRefused(error) {
      for row in rows {
        do {
          try await calls.markRead([row], at: at)
          ledger.outbox.removeAll { $0 == row }
        } catch where Self.isRefused(error) {
          ledger.outbox.removeAll { $0 == row }
        } catch {
          parts.log("notifications: marking read", error)
        }
      }
    } catch {
      parts.log("notifications: marking read", error)
    }
    return ledger
  }

  /// A 4xx: the same request would be refused again.
  static func isRefused(_ error: any Error) -> Bool {
    switch error as? AppError {
    case .validation, .forbidden, .gone, .unsupported: true
    default: false
    }
  }

  // MARK: What the user does with one

  /// Opening, dismissing or an action reads every row behind it. Waits for the server only as long as the system gives.
  public func respond(_ response: NoticeResponse) async -> NoticeOpening {
    guard let session else { return .none }
    return await turn.run { [self] in await answer(response, session) }
  }

  private func answer(_ response: NoticeResponse, _ session: Session) async -> NoticeOpening {
    let calls = calls(session)
    var ledger = await ledger(session)
    ledger.read(response.id, rows: response.rows)
    await save(ledger, session)
    var opening = NoticeOpening.none
    do {
      switch (response.action, response.target) {
      case (.turnOff, let .space(space)) where response.kind == .spaceNewAssets:
        try await calls.setSpace(space, isOn: false, mutedUntil: nil)
      case (.turnOff, _):
        if let kind = response.kind { _ = try await calls.set([kind.rawValue: "off"]) }
      case (.muteWeek, let .space(space)):
        try await calls.setSpace(space, isOn: nil, mutedUntil: .some(now + Self.week))
      case (.open, let .space(space)):
        _ = try await calls.space(space, viewer: session.account.userId)
        opening = .route(.space(space))
      case (.open, let .memory(memory)):
        try await calls.memoryExists(memory)
        opening = .route(.memory(memory))
      case (.open, .cleanup): opening = .route(.cleanup)
      case (.open, .summary): opening = .app
      default: break
      }
    } catch {
      if response.action == .open {
        // Only a server that answered can say it is gone; without one, the page says what it can.
        opening = Self.isRefused(error) ? .unavailable : Self.route(response.target)
      }
      parts.log("notifications: \(response.action.rawValue)", error)
    }
    await save(await flush(ledger, calls), session)
    return opening
  }

  private static func route(_ target: NoticeTarget) -> NoticeOpening {
    switch target {
    case let .space(space): .route(.space(space))
    case let .memory(memory): .route(.memory(memory))
    case .cleanup: .route(.cleanup)
    case .summary: .app
    }
  }

  /// At sign-out: every notification this planner made goes. The ledger goes with the account's caches.
  public func endHook() -> SessionEndHook {
    SessionEndHook { [system = parts.system] _, _ in await system.withdrawAll() }
  }

  // MARK: Settings

  private func available() throws -> (Session, NotificationCalls) {
    guard let session, isAvailable else { throw AppError.unsupported }
    return (session, calls(session))
  }

  public func preferences() async throws -> [NoticePreference] { try await available().1.preferences() }

  public func set(_ kind: String, _ value: String) async throws -> [NoticePreference] {
    try await available().1.set([kind: value])
  }

  public func spaces() async throws -> [SpaceNotice] {
    let (session, calls) = try available()
    return try await calls.spaces(viewer: session.account.userId)
  }

  public func space(_ id: RemoteId) async throws -> SpaceNotice? {
    let (session, calls) = try available()
    return try await calls.space(id, viewer: session.account.userId)
  }

  public func setSpace(_ id: RemoteId, isOn: Bool, mutedUntil: Int64?) async throws {
    try await available().1.setSpace(id, isOn: isOn, mutedUntil: .some(mutedUntil))
  }

  public func looking(at space: RemoteId?) {
    focus.withLock { $0 = space }
    guard let space, let session else { return }
    Task { await turn.run { [self] in await seen(space, session) } }
  }

  /// A space's page is open: its notification goes, and its rows are read.
  private func seen(_ space: RemoteId, _ session: Session) async {
    var ledger = await ledger(session)
    let id = "gallery.notice.space.\(space)"
    guard let rows = ledger.posted[id] else { return }
    ledger.read(id, rows: rows)
    await parts.system.withdraw([id])
    await save(await flush(ledger, calls(session)), session)
  }

  // MARK: The ledger

  private func ledger(_ session: Session) async -> NoticeLedger {
    guard let text = try? await parts.cache.read(session.account, Self.key),
          let ledger = try? JSONDecoder().decode(NoticeLedger.self, from: Data(text.utf8)) else { return NoticeLedger() }
    return ledger
  }

  private func save(_ ledger: NoticeLedger, _ session: Session) async {
    // What another account would find is not written.
    guard self.session == session, let data = try? JSONEncoder().encode(ledger) else { return }
    do {
      try await parts.cache.write(session.account, Self.key, String(decoding: data, as: UTF8.self))
    } catch {
      parts.log("notifications: ledger", error)
    }
  }
}

/// One at a time, in the order asked.
private actor Turn {
  private var last: Task<Void, Never>?

  func run<T: Sendable>(_ work: @escaping @Sendable () async -> T) async -> T {
    let before = last
    let task = Task<T, Never> {
      await before?.value
      return await work()
    }
    last = Task { _ = await task.value }
    return await task.value
  }
}
