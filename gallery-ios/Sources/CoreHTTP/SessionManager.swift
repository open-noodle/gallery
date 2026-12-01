import CoreAPI
import CoreModel
import Foundation
import Synchronization

public enum SessionError: Error, Sendable {
  /// Someone signed in meanwhile.
  case superseded
  /// The previous account is not cleared yet.
  case notCleared
  /// The token can neither be removed nor destroyed.
  case notRemoved
}

/// Signed out, active, expired. A session ends in a fixed order: the state changes, so no late result is committed; its work
/// is cancelled and joined; then the hooks wipe. Transitions do not run in the caller, because the caller is often work of the
/// session that is ending.
public final class SessionManager: SessionPort {
  /// The session work runs in.
  private final class Live: Sendable {
    let session: Session
    private struct Work {
      var ended = false
      var next = 0
      var tasks: [Int: Task<Outcome, any Error>] = [:]
    }

    private let work = Mutex(Work())

    init(_ session: Session) { self.session = session }

    /// Nil once the work was stopped.
    func start(_ body: @escaping @Sendable () async throws -> Outcome) -> Task<Outcome, any Error>? {
      work.withLock { work in
        guard !work.ended else { return nil }
        work.next += 1
        let id = work.next
        let task = Task.detached { [weak self] in
          defer { _ = self?.work.withLock { $0.tasks.removeValue(forKey: id) } }
          return try await body()
        }
        work.tasks[id] = task
        return task
      }
    }

    func stop() async {
      let tasks = work.withLock { work in
        work.ended = true
        return Array(work.tasks.values)
      }
      tasks.forEach { $0.cancel() }
      for task in tasks { _ = await task.result }
    }
  }

  /// The current session with its secret, replaced as one.
  struct Current: Sendable {
    let session: Session
    let secret: SessionSecret
  }

  private struct State: Sendable {
    var stored: StoredSession
    var live: Live?
  }

  private let store: any SessionStore
  private let hooks: [SessionEndHook]
  private let onFailure: @Sendable (any Error) -> Void
  private let transitions = AsyncMutex()
  private let current: Mutex<State>
  public let state: LiveValue<SessionState>

  /// Reads the stored session and finishes an end that a process death interrupted.
  public static func restore(
    _ store: any SessionStore, hooks: [SessionEndHook], onFailure: @escaping @Sendable (any Error) -> Void
  ) async throws -> SessionManager {
    let manager = SessionManager(store, hooks, onFailure, whole(try await store.load()))
    _ = try await manager.transition { await manager.finishEnd() }
    return manager
  }

  private init(_ store: any SessionStore, _ hooks: [SessionEndHook], _ onFailure: @escaping @Sendable (any Error) -> Void, _ stored: StoredSession) {
    self.store = store
    self.hooks = hooks
    self.onFailure = onFailure
    var live: Live?
    if case let .active(session) = stored.state { live = Live(session) }
    current = Mutex(State(stored: stored, live: live))
    state = LiveValue(stored.state)
  }

  /// A session without a secret that nobody explains was signed out, or the process died on the way.
  private static func whole(_ stored: StoredSession) -> StoredSession {
    guard case let .active(session) = stored.state, stored.secret == nil else { return stored }
    return StoredSession(.signedOut, lastGeneration: stored.lastGeneration, unfinished: UnfinishedEnd(session.account, .signedOut))
  }

  var active: Current? {
    let stored = stored
    guard case let .active(session) = stored.state, let secret = stored.secret else { return nil }
    return Current(session: session, secret: secret)
  }

  /// The current session's; nil while nobody is signed in. Not in the port: no screen sees a token.
  public var secret: SessionSecret? { active?.secret }

  /// Grows with every sign-in.
  public var generation: Int64 { stored.lastGeneration }

  private var stored: StoredSession { current.withLock { $0.stored } }

  public func signIn(_ account: AccountKey, _ secret: SessionSecret) async throws -> Session { try await signIn(account, secret, after: nil) }

  /// With `after`, only if nobody signed in since that generation.
  public func signIn(_ account: AccountKey, _ secret: SessionSecret, after: Int64?) async throws -> Session {
    let attempt = Attempt()
    do {
      let session = try await transition { [self] in
        if let after, after != stored.lastGeneration { throw SessionError.superseded }
        attempt.waited(account == Self.account(of: stored.state))
        let session = try await activate(account, secret, attempt)
        attempt.done(session)
        return session
      }
      try Task.checkCancellation()
      return session
    } catch let error where error is CancellationError || Task.isCancelled {
      // A caller that was cancelled never learns of the session, so there is none.
      if !attempt.cancel() {
        // An account that was there before waits for its next sign-in, as it did.
        // In a task of its own, because this one is cancelled.
        await Task.detached { [self] in
          do {
            try await transition { [self] in
              guard let session = attempt.session, isCurrent(session) else { return }
              if attempt.waited {
                try await end(account, .expired, .expired(account))
              } else {
                try await end(account, .signedOut, .signedOut)
              }
            }
          } catch {
            onFailure(error)
          }
        }.value
      }
      throw CancellationError()
    }
  }

  /// How far a sign-in got.
  private final class Attempt: Sendable {
    private enum Step { case pending, cancelled, active }
    private struct State {
      var step = Step.pending
      var waited = false
      var session: Session?
    }

    private let state = Mutex(State())

    func waited(_ was: Bool) { state.withLock { $0.waited = was } }
    var waited: Bool { state.withLock { $0.waited } }
    func done(_ session: Session) { state.withLock { $0.session = session } }
    var session: Session? { state.withLock { $0.session } }
    var isCancelled: Bool { state.withLock { $0.step == .cancelled } }

    private func move(to step: Step) -> Bool {
      state.withLock { state in
        guard state.step == .pending else { return false }
        state.step = step
        return true
      }
    }

    /// False when it is active already.
    func cancel() -> Bool { move(to: .cancelled) }
    func activate() -> Bool { move(to: .active) }
  }

  private static func account(of state: SessionState) -> AccountKey? {
    switch state {
    case let .active(session): session.account
    case let .expired(account): account
    case .signedOut: nil
    }
  }

  private func activate(_ account: AccountKey, _ secret: SessionSecret, _ attempt: Attempt) async throws -> Session {
    if attempt.isCancelled { throw CancellationError() }
    guard await finishEnd() else { throw SessionError.notCleared }
    switch stored.state {
    case let .active(now):
      if now.account == account { await stopWork() } else { try await end(now.account, .replaced, .signedOut) }
    case let .expired(now):
      if now != account { try await end(now, .replaced, .signedOut) }
    case .signedOut: break
    }
    guard stored.unfinished == nil else { throw SessionError.notCleared }
    let before = stored
    let session = Session(account: account, generation: before.lastGeneration + 1)
    let next = StoredSession(.active(session), lastGeneration: session.generation, secret: secret)
    do {
      // On the device first: a session that is gone after the next start must not look like one now.
      try await store.save(next)
      guard attempt.activate() else { throw CancellationError() }
    } catch {
      await forget(before, session)
      throw error
    }
    set(next, live: Live(session))
    return session
  }

  /// The account that was there is left for its next sign-in, and for whoever signs in instead to clear.
  private func forget(_ before: StoredSession, _ session: Session) async {
    let account = Self.account(of: before.state)
    var none = StoredSession(lastGeneration: session.generation)
    if case .expired = before.state {
      none = before
      none.lastGeneration = session.generation
    } else if let account {
      none.state = .expired(account)
      none.unfinished = UnfinishedEnd(account, .expired)
    }
    set(none)
    await stopWork()
    do {
      try await store.save(none)
    } catch {
      onFailure(error)
      do {
        try await store.destroySecret(none.unfinished?.reason ?? (account == nil ? .signedOut : .expired))
      } catch {
        onFailure(error)
      }
    }
    _ = await finishEnd()
  }

  /// Does nothing, and is false, once `session` is not the current one or when the disk is full. A keychain that fails ends
  /// the session, as it would at the next start.
  @discardableResult
  public func update(_ session: Session, _ change: @escaping @Sendable (inout SessionSecret) -> Void) async throws -> Bool {
    try await transition { [self] in
      var next = stored
      guard isCurrent(session), var secret = next.secret else { return false }
      change(&secret)
      next.secret = secret
      do {
        try await store.save(next)
        set(next)
        return true
      } catch VaultError.failed(let status) {
        onFailure(VaultError.failed(status))
        try await end(session.account, .expired, .expired(session.account))
        return false
      } catch {
        onFailure(error)
        return false
      }
    }
  }

  public func signOut() async throws {
    try await transition { [self] in
      switch stored.state {
      case let .active(session): try await end(session.account, .signedOut, .signedOut)
      case let .expired(account): try await end(account, .signedOut, .signedOut)
      case .signedOut: break
      }
    }
  }

  public func onUnauthorized(_ session: Session, fromVerifiedServer: Bool) async {
    guard fromVerifiedServer else { return }
    do {
      try await transition { [self] in
        if isCurrent(session) { try await end(session.account, .expired, .expired(session.account)) }
      }
    } catch is CancellationError {
      return
    } catch {
      onFailure(error)
    }
  }

  public func run<T: Sendable>(
    _ session: Session, work: @escaping @Sendable () async throws -> T, commit: @escaping @Sendable (T) async throws -> Void
  ) async throws -> Outcome {
    guard let live = current.withLock({ $0.live }), live.session == session, isCurrent(session) else { return .dropped }
    let task = live.start { [self] in
      let result = try await work()
      try Task.checkCancellation()
      // In a task of its own, because this one is cancelled when the session ends.
      return try await Task.detached { [self] in
        guard isCurrent(session) else { return Outcome.dropped }
        try await commit(result)
        return .committed
      }.value
    }
    guard let task else { return .dropped }
    do {
      return try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
    } catch {
      if Task.isCancelled { throw CancellationError() }
      if isCurrent(session) { throw error }
      return .dropped
    }
  }

  func isCurrent(_ session: Session) -> Bool { stored.state == .active(session) }

  private func transition<T: Sendable>(_ body: @escaping @Sendable () async throws -> T) async throws -> T {
    try await handOff { [transitions] in try await transitions.withLock(body) }
  }

  private func stopWork() async { await current.withLock { $0.live }?.stop() }

  private func end(_ account: AccountKey, _ reason: SessionEnd, _ next: SessionState) async throws {
    let before = stored
    let ended = StoredSession(next, lastGeneration: before.lastGeneration, unfinished: UnfinishedEnd(account, reason))
    // From here on nothing is committed.
    set(ended)
    do {
      // Saved before anything is wiped: if the process dies now, the next start finishes it.
      try await store.save(ended)
    } catch {
      onFailure(error)
      do {
        try await store.destroySecret(reason)
      } catch {
        onFailure(error)
        set(before)
        throw SessionError.notRemoved
      }
    }
    await stopWork()
    _ = await finishEnd()
  }

  /// False when a hook failed. It is retried at the next sign-in or start, and no one signs in before it worked.
  private func finishEnd() async -> Bool {
    guard let end = stored.unfinished else { return true }
    var failed = false
    for hook in hooks {
      do {
        try await hook.onEnd(end.account, end.reason)
      } catch {
        failed = true
        onFailure(error)
      }
    }
    if failed { return false }
    var done = stored
    done.unfinished = nil
    set(done)
    do {
      try await store.save(done)
    } catch {
      // The hooks run once more at the next start.
      onFailure(error)
    }
    return true
  }

  private func set(_ next: StoredSession, live: Live? = nil) {
    current.withLock { state in
      state.stored = next
      if let live { state.live = live }
    }
    state.set(next.state)
  }
}
