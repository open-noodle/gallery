import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// What iOS offers for running without a screen. Any call may be refused: that is an answer, not an error.
public protocol BackgroundSystem: Sendable {
  /// `.refresh` or `.processing`, not before `at` (epoch milliseconds). Replaces the one there is.
  func submit(_ kind: RunKind, at: Int64) -> Bool

  func cancelAll()

  /// "Back up now", while the app is in front. The system begins it, at once or not at all.
  func beginContinued() -> Bool

  /// A notice for when backup has not finished for so long, which needs no running app. Nil: none.
  func remind(at: Int64?)

  /// The server ended the session: nothing is backed up until the user signs in again, which is said at once (true). False takes
  /// it away.
  func sessionEnded(_ isShown: Bool)

  /// Network, power and what the user allows, in plain words for the log.
  func conditions() -> String

  /// A run while no screen of the app was up sent `uploaded` photos: said if the user asked for it (Backup completed).
  func completed(_ uploaded: Int)
}

/// What the system gave a run. `finish` tells it that it is over.
public protocol Execution: Sendable {
  func finish(_ isDone: Bool)
  /// Of a run the user can see.
  func progress(_ done: Int64, of all: Int64)
}

/// Backup while no screen of the app is up: what is asked of the system, and what each run does. There is one uploader, which all
/// of them hold as long as they run, so it goes on without a gap from one to the next.
public final class BackgroundBackup: BackgroundBackups {
  private struct Running {
    let id: Int
    let task: Task<Void, Never>
    var isExpired = false
  }

  private struct State {
    var next = 0
    var running: [RunKind: Running] = [:]
    var watching: [Task<Void, Never>] = []
    var goodAt: (AccountKey, Int64)?
    /// The account last seen signed in by this process.
    var signedIn: AccountKey?
  }

  private let engine: BackupEngine
  private let sessions: any SessionPort
  private let device: any DeviceCatalog
  private let sync: any SyncStatusPort
  private let system: any BackgroundSystem
  private let foreground: LiveValue<Bool>
  private let state = Mutex(State())
  private let ready = Promise<Void>()
  private let turn = AsyncLock()
  private let alongside = Mutex<(@Sendable (RunKind) async -> Void)?>(nil)

  public let report = LiveValue(BackgroundReport())

  /// Without a complete backup for so long, the user is told once.
  static let stale: Int64 = 72 * 3_600_000
  static let refreshAfter: [Int64] = [15, 30, 60, 240].map { $0 * 60_000 }
  static let processingAfter: Int64 = 3_600_000
  /// What a sync says counts as new for so long.
  static let fresh: Int64 = 15 * 60_000
  /// Seconds are all there is, from when the system gave them (about 30); the system says sooner when there are fewer. Nothing new
  /// begins after `short`, and a run still going at `deadline` is ended as the system would end it.
  static let short = Duration.seconds(20)
  static let deadline = Duration.seconds(27)
  /// How long checksums are waited for.
  static let hashing = Duration.seconds(8)
  static let patience: [Duration] = [.seconds(5), .seconds(15), .seconds(30), .seconds(60), .seconds(120)]
  static let transient: Set<BackupReason> = [.serverUnreachable, .serverTrouble, .checking]

  public init(
    _ engine: BackupEngine, _ sessions: any SessionPort, _ device: any DeviceCatalog, _ sync: any SyncStatusPort,
    _ system: any BackgroundSystem, foreground: LiveValue<Bool>
  ) {
    self.engine = engine
    self.sessions = sessions
    self.device = device
    self.sync = sync
    self.system = system
    self.foreground = foreground
  }

  private var journal: Journal { engine.parts.journal }
  private var now: Int64 { engine.parts.now() }
  private var active: Session? { if case let .active(session) = sessions.state.value { session } else { nil } }

  /// At every start of the process, before any run. What another one left is over.
  public func start() {
    let isFirst = state.withLock { $0.watching.isEmpty }
    guard isFirst else { return }
    engine.onHeard.value = { [weak self] in await self?.heard() }
    let sessions = sessions
    let watching = [
      Task { [weak self] in
        try? await self?.journal.runsDied(before: .max)
        self?.ready.finish(.success(()))
        for await _ in sessions.state.values() { await self?.reconcile() }
      },
      Task { [weak self, engine] in
        for await status in engine.status.values() { await self?.looked(status) }
      },
      Task { [weak self, engine] in
        // What is chosen is in the journal, and so is what runs.
        for await _ in engine.parts.journal.version.values() {
          await self?.chose()
          if (try? await engine.parts.clock.sleep(for: .seconds(1))) == nil { return }
        }
      },
    ]
    state.withLock { $0.watching = watching }
  }

  func stop() async {
    let (watching, running) = state.withLock { state in
      defer { state.watching = [] }
      return (state.watching, state.running.values.map(\.task))
    }
    for task in watching + running { task.cancel() }
    for task in running { await task.value }
  }

  // What the system calls

  /// It begins a run. Returns at once; `expired` ends it.
  public func began(_ kind: RunKind, _ execution: any Execution) {
    let before = state.withLock { state in
      state.next += 1
      let id = state.next, before = state.running[kind], given = engine.parts.clock.now
      // Whatever it does with the state waits for this.
      let task = Task { [self] in
        // The system waits only so long for a short run, and for the one after a wake-up it says nothing before it stops waiting.
        let watch = Task { [self] in
          guard Self.isShort(kind), (try? await engine.parts.clock.sleep(for: Self.deadline)) != nil else { return }
          expire(kind, id)
        }
        defer { watch.cancel() }
        _ = try? await ready.value()
        async let alongside: Void = runAlongside(kind)
        let isDone = await run(kind, execution, id, given: given)
        await alongside
        self.state.withLock { if $0.running[kind]?.id == id { $0.running[kind] = nil } }
        await reconcile()
        execution.finish(isDone)
      }
      state.running[kind] = Running(id: id, task: task)
      return before
    }
    // It was asked for again, so nobody waits for the other.
    before?.task.cancel()
  }

  /// The app's other work in its refresh and processing runs, such as the widgets' photos. The run ends after it too, and
  /// an expiry cancels it.
  public func alsoRun(_ work: @escaping @Sendable (RunKind) async -> Void) { alongside.withLock { $0 = work } }

  private func runAlongside(_ kind: RunKind) async {
    guard kind == .refresh || kind == .processing, let work = alongside.withLock({ $0 }) else { return }
    await work(kind)
  }

  /// The system ends it, or the user did. What is on its way stops, and the journal knows.
  public func expired(_ kind: RunKind) {
    state.withLock { state in
      state.running[kind]?.isExpired = true
      state.running[kind]?.task.cancel()
    }
  }

  private func expire(_ kind: RunKind, _ id: Int) {
    state.withLock { state in
      guard state.running[kind]?.id == id else { return }
      state.running[kind]?.isExpired = true
      state.running[kind]?.task.cancel()
    }
  }

  /// Seconds, not minutes: the app was left, the system's uploads woke it, or a refresh.
  static func isShort(_ kind: RunKind) -> Bool { kind == .left || kind == .refresh || kind == .woken }

  /// The app is left, with some seconds to go. Before the screen is told: what it was sending goes on in the meantime.
  public func left(_ execution: any Execution) { began(.left, execution) }

  /// Returns once somebody else holds the uploader, or nobody will.
  public func tookOver() async {
    let clock = engine.parts.clock
    guard state.withLock({ $0.running[.left] != nil || $0.running[.continued] != nil }) else { return }
    await withTaskGroup(of: Void.self) { group in
      group.addTask { [engine] in _ = await engine.heldFor.first { !$0.isDisjoint(with: [.handOver, .continued]) } }
      group.addTask { try? await clock.sleep(for: .seconds(2)) }
      await group.next()
      group.cancelAll()
    }
  }

  /// The system has told everything it had.
  private func heard() async {
    guard foreground.value == false, active != nil else { return }
    await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
      began(.woken, Heard(done))
    }
  }

  private final class Heard: Execution {
    private let done: Mutex<CheckedContinuation<Void, Never>?>
    init(_ done: CheckedContinuation<Void, Never>) { self.done = Mutex(done) }
    func finish(_: Bool) {
      let waiting = done.withLock { done in
        defer { done = nil }
        return done
      }
      waiting?.resume()
    }
    func progress(_: Int64, of _: Int64) {}
  }

  // What the user asks for

  public func backUpNow() async -> BackUpNowBegun {
    guard active != nil else { return .nothing }
    do {
      try await engine.retryFailed()
    } catch {
      engine.parts.log("trying again", error)
    }
    if state.withLock({ $0.running[.continued] != nil }) { return .continued }
    guard foreground.value else { return .nothing }
    return system.beginContinued() ? .continued : .inFront
  }

  // Runs

  /// False: the system ended it, or it failed.
  private func run(_ kind: RunKind, _ execution: any Execution, _ id: Int, given: any InstantProtocol<Duration>) async -> Bool {
    guard let session = active else { return true }
    // The app is left all the time, mostly with nothing to do.
    if kind == .left, await !hasWork(session) { return true }
    var run: Int64?
    var result = RunResult(stop: .done)
    var end = RunEnd(.failed)
    do {
      run = try await journal.runBegan(session.account, kind, conditions: system.conditions(), now: now)
      let progress = Task { [self] in if kind == .continued { await show(execution) } }
      defer { progress.cancel() }
      try await work(kind, session, given: given) { more in
        result = RunResult(
          stop: more.stop, uploaded: result.uploaded + more.uploaded, failed: result.failed + more.failed, retryAt: more.retryAt,
          handed: result.handed + more.handed)
      }
      end = active == session ? RunEnd(of: result.stop) : RunEnd(.signedOut)
    } catch is CancellationError {
      end = wasExpired(kind, id) ? RunEnd(.expired) : active == session ? RunEnd(.cancelled) : RunEnd(.signedOut)
    } catch {
      engine.parts.log("a run", error)
      end = RunEnd(.failed, "\(type(of: error))")
    }
    if wasExpired(kind, id) { end = RunEnd(.expired) }
    if result.uploaded > 0, foreground.value == false { system.completed(result.uploaded) }
    if let run {
      do {
        try await journal.runEnded(run, end, result, now: now)
      } catch {
        engine.parts.log("a run's end", error)
      }
    }
    await tell()
    return end.why != .expired && end.why != .failed
  }

  private func hasWork(_ session: Session) async -> Bool {
    if engine.heldFor.value.contains(.front), !engine.running.value.isEmpty { return true }
    guard let settings = try? await journal.settings(session.account) else { return false }
    if let asked = try? await journal.manual(session.account), asked.contains(where: { !$0.isFailed }) { return true }
    return settings.isOn && (engine.status.value?.totals?.waiting ?? 1) > 0
  }

  private func wasExpired(_ kind: RunKind, _ id: Int) -> Bool {
    state.withLock { $0.running[kind].map { $0.id == id && $0.isExpired } ?? false }
  }

  /// A short run's seconds count from when the system gave them, scan and sync included.
  private func work(
    _ kind: RunKind, _ session: Session, given: any InstantProtocol<Duration>, _ took: (RunResult) -> Void
  ) async throws {
    let isShort = Self.isShort(kind)
    if kind != .left { await device.refresh() }
    try Task.checkCancellation()
    let settings = try await journal.settings(session.account)
    let isAsked = try await journal.manual(session.account).contains { !$0.isFailed }
    if !settings.isOn, !isAsked {
      // The checksums and what is synced are kept up to date all the same.
      if kind == .refresh || kind == .processing { try await upToDate() }
      if kind == .processing { try await waitForHashes(.seconds(360)) }
      return
    }
    if kind == .refresh || kind == .processing { try await upToDate() }
    let reason: RunReason = isShort ? .handOver : kind == .continued ? .continued : .background
    let began = isShort ? given : engine.parts.clock.now, budget: Duration? = isShort ? Self.short : nil
    var patience = isShort ? [] : Self.patience
    while active == session {
      try Task.checkCancellation()
      // Before the plan is read: what is hashed while it is read is in none of them.
      let hashed = device.hashing.value.counts.hashed
      let left = budget.map { $0 - spent(began) }
      if let left, left <= .zero { return }
      let result = try await engine.run(reason, RunBudget(time: left))
      took(result)
      if result.uploaded > 0 { patience = isShort ? [] : Self.patience }
      switch result.stop {
      case .done:
        if try await moreHashed(hashed, atMost: left.map { min($0, Self.hashing) } ?? .seconds(600)) { continue }
        return
      case let .blocked(reason) where Self.transient.contains(reason) && !patience.isEmpty:
        try await engine.parts.clock.sleep(for: patience.removeFirst())
      case .blocked, .budget, .sessionOver: return
      }
    }
  }

  private func spent(_ began: any InstantProtocol<Duration>) -> Duration {
    func from<I: InstantProtocol<Duration>>(_ began: I) -> Duration {
      (engine.parts.clock.now as? I).map { began.duration(to: $0) } ?? .zero
    }
    return from(began)
  }

  private func upToDate() async throws {
    let syncedAt = sync.status.value.completedAt
    if syncedAt == nil || now - (syncedAt ?? 0) >= Self.fresh || now < (syncedAt ?? 0) { _ = await sync.sync() }
    try Task.checkCancellation()
  }

  private func waitForHashes(_ atMost: Duration) async throws {
    await race(atMost) { [device] in _ = await device.hashing.first { $0.phase != .running || $0.counts.waiting == 0 } }
    try Task.checkCancellation()
  }

  /// Waits while checksums are made. True: there are more of them than before.
  private func moreHashed(_ before: Int, atMost: Duration) async throws -> Bool {
    if device.hashing.value.counts.hashed != before { return true }
    if device.hashing.value.phase != .running || device.hashing.value.counts.waiting == 0 { return false }
    await race(atMost) { [device] in _ = await device.hashing.first { $0.counts.hashed != before || $0.phase != .running } }
    try Task.checkCancellation()
    return device.hashing.value.counts.hashed != before
  }

  private func race(_ atMost: Duration, _ body: @escaping @Sendable () async -> Void) async {
    let clock = engine.parts.clock
    await withTaskGroup(of: Void.self) { group in
      group.addTask(operation: body)
      group.addTask { try? await clock.sleep(for: atMost) }
      await group.next()
      group.cancelAll()
    }
  }

  /// As much as is known, and never more than there was to do. The system ends a run that does not move.
  private func show(_ execution: any Execution) async {
    var counter = ProgressCounter()
    for await status in engine.status.values() {
      guard let status, let totals = status.totals else { continue }
      let sending = status.running.reduce(0.0) { $0 + min(1, Double($1.sent) / Double(max($1.total ?? .max, 1))) }
      let (done, all) = counter.of(left: totals.waiting, sending: sending)
      execution.progress(done, of: all)
    }
  }

  // What is kept

  /// All that is selected is backed up, as far as a complete sync can tell. A photo that cannot be read is not: it is tried again
  /// later and later, up to once a day, and until then the user is told as of any other that has not gone.
  /// Nor is a Live Photo whose video cannot be read, until the user chose what becomes of it.
  private func looked(_ status: BackupStatus?) async {
    guard let session = active, let status, let totals = status.totals, status.checkedAt != nil, status.reason != .off,
          totals.waiting + totals.confirming + totals.unreadable + totals.noMotion == 0 else { return }
    let now = now
    let isNew = state.withLock { state in
      // Not at every change: it is written to disk.
      if let (account, at) = state.goodAt, account == session.account, now - at < 60_000, now >= at { return false }
      state.goodAt = (session.account, now)
      return true
    }
    guard isNew else { return }
    do {
      guard try await engine.parts.facts.hasSelection(session.account), try await journal.settings(session.account).isOn else {
        return
      }
      try await journal.good(session.account, at: now)
      await reconcile()
    } catch {
      engine.parts.log("that all is backed up", error)
    }
  }

  /// What the system was last told about: whatever changed since, it is told again.
  private let told = Mutex<(AccountKey, Bool)?>(nil)

  private func chose() async {
    guard let account = active?.account, let settings = try? await journal.settings(account) else { return }
    let isNew = told.withLock { told in told.map { $0.0 != account || $0.1 != settings.isOn } ?? true }
    if isNew { await reconcile() } else { await tell() }
  }

  private func tell() async {
    guard let account = active?.account, let runs = try? await journal.runs(account, limit: 50),
          let health = try? await journal.health(account) else { return report.set(BackgroundReport()) }
    report.set(BackgroundReport(runs: runs, goodAt: health.goodAt, onSince: health.onSince))
  }

  /// Tells the system what there should be, as everything is now. A request that is there already is replaced, which is why this
  /// is done when something began or ended, and not while nothing happens.
  func reconcile() async {
    _ = try? await ready.value()
    await turn.withLock {
      guard let session = active else {
        system.cancelAll()
        system.remind(at: nil)
        await sessionOver()
        return
      }
      // At the start of the process, and at each sign-in: what was said of the last session is over.
      if state.withLock({ state in defer { state.signedIn = session.account }; return state.signedIn != session.account }) {
        system.sessionEnded(false)
      }
      do {
        let runs = try await journal.runs(session.account, limit: 10)
        let fruitless = runs.filter { $0.end != nil && $0.kind != .left }.prefix { $0.wasFruitless }.count
        let now = now
        let after = Self.refreshAfter[min(fruitless, Self.refreshAfter.count - 1)]
        for (kind, at) in [(RunKind.refresh, now + after), (.processing, now + Self.processingAfter)] where !system.submit(kind, at: at) {
          engine.parts.log("the system refused a run: \(kind.rawValue)", nil)
        }
        let settings = try await journal.settings(session.account), health = try await journal.health(session.account)
        told.withLock { $0 = (session.account, settings.isOn) }
        if !settings.isOn {
          system.remind(at: nil)
        } else {
          let due = (max(health.goodAt ?? 0, health.onSince ?? 0)).advanced(by: Int(Self.stale))
          // What is past has been told.
          if due > now { system.remind(at: due) }
        }
      } catch {
        engine.parts.log("the runs to come", error)
      }
    }
    await tell()
  }

  /// Every run goes with the session, and no run is left to tell of it: the server ending it is said at once, by the process that
  /// saw it end, while backup was on (otherwise it was silent, and the notice of a backup that has not finished went too).
  /// A sign-out is the user's own doing.
  private func sessionOver() async {
    let was = state.withLock { state in
      defer { state.signedIn = nil }
      return state.signedIn
    }
    guard case let .expired(account) = sessions.state.value else { return system.sessionEnded(false) }
    guard account == was, (try? await journal.settings(account).isOn) == true else { return }
    system.sessionEnded(true)
  }
}

/// What progress says: as much as is known, and never more than there was to do. In thousandths of a photo.
struct ProgressCounter {
  private var most = 0

  mutating func of(left: Int, sending: Double) -> (done: Int64, all: Int64) {
    most = max(most, left)
    let done = Double(most - left) + min(sending, Double(left))
    return (Int64(done * 1000), Int64(max(most, 1)) * 1000)
  }
}
