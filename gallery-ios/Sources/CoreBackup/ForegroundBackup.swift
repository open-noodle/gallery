import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// Runs the uploader while the app is in front: at once, whenever there is something new to do, and when a failure may be tried
/// again.
public final class ForegroundBackup: Sendable {
  private let engine: BackupEngine
  private let sessions: any SessionPort
  private let foreground: LiveValue<Bool>
  /// When the app is left: returns once somebody else holds the uploader, or nobody will. What is on its way then goes on.
  private let tookOver: @Sendable () async -> Void
  private let work = Mutex<Task<Void, Never>?>(nil)

  static let quiet = Duration.milliseconds(500)
  static let firstPause = Duration.seconds(15)
  static let longestPause = Duration.seconds(600)
  /// Only trying tells whether they are over.
  static let trouble: Set<BackupReason> = [.serverTrouble, .deviceFull]

  public init(
    _ engine: BackupEngine, _ sessions: any SessionPort, foreground: LiveValue<Bool>,
    tookOver: @escaping @Sendable () async -> Void = {}
  ) {
    self.tookOver = tookOver
    self.engine = engine
    self.sessions = sessions
    self.foreground = foreground
  }

  public func start() {
    work.withLock { work in
      guard work == nil else { return }
      work = Task { [self] in await follow() }
    }
  }

  func stop() async {
    let task = work.withLock { work in
      defer { work = nil }
      return work
    }
    task?.cancel()
    await task?.value
  }

  private func follow() async {
    let changed = LiveValue<Int64>(0)
    let bump: @Sendable () -> Void = { [weak changed] in changed?.update { $0 += 1 } }
    sessions.state.observe(bump)
    foreground.observe(bump)
    var seen: Session??
    var running: Task<Void, Never>?
    for await _ in changed.values() {
      var session: Session?
      if case let .active(active) = sessions.state.value, foreground.value { session = active }
      if seen == .some(session) { continue }
      seen = .some(session)
      if session == nil, running != nil, !foreground.value { await tookOver() }
      running?.cancel()
      await running?.value
      running = session.map { session in Task { [self] in await keepRunning(session) } }
    }
    running?.cancel()
    await running?.value
  }

  /// What is in the way of uploads, as far as the uploader does not find it out itself. A server in trouble is seldom one that
  /// always answers: that it does again is worth a try, but not at once.
  private struct View: Hashable {
    var chosen: [String] = []
    var all: [String] = []
  }

  private func keepRunning(_ session: Session) async {
    // What is in the way goes, or the user asks for something: worth a try whatever went wrong before.
    let news = LiveValue<Int64>(0), wake = LiveValue<Int64>(0)
    // As it is before the first run: what comes while that runs is news.
    let view = try? await Self.view(engine, session), outlook = try? await engine.outlook(session)
    let watching = [
      Task { [engine] in
        var before = view
        for await _ in engine.gates.moves.values() {
          guard let now = try? await Self.view(engine, session), now != before else { continue }
          if before != nil { (before?.chosen == now.chosen ? wake : news).update { $0 += 1 } }
          before = now
        }
      },
      Task { [engine] in
        var before = outlook
        for await _ in engine.gates.moves.values() {
          guard (try? await engine.parts.clock.sleep(for: Self.quiet)) != nil else { return }
          guard let now = try? await engine.outlook(session), now != before else { continue }
          if before != nil { wake.update { $0 += 1 } }
          before = now
        }
      },
    ]
    defer { for task in watching { task.cancel() } }
    var pause = Self.firstPause
    while !Task.isCancelled {
      let (heard, woken) = (news.value, wake.value)
      guard let result = try? await engine.run(.front, RunBudget()) else { return }
      let isTrouble = switch result.stop {
      case .sessionOver: true
      case let .blocked(reason): Self.trouble.contains(reason)
      case .done, .budget: false
      }
      if !isTrouble { pause = Self.firstPause }
      let atMost = isTrouble ? pause : result.retryAt.map { Duration.milliseconds($0 - engine.parts.now()) } ?? Self.longestPause
      await idle(news, heard, isTrouble ? nil : (wake, woken), min(max(atMost, .seconds(1)), Self.longestPause))
      if isTrouble { pause = min(pause * 2, Self.longestPause) }
    }
  }

  private static func view(_ engine: BackupEngine, _ session: Session) async throws -> View {
    var gate = try await engine.gates.now()
    gate.hasServerTrouble = false
    gate.isQuotaFull = false
    gate.isJournalWritable = true
    func reasons(_ gate: GateFacts) -> [String] {
      UploadKind.allCases.flatMap { kind in [DeviceAssetType.image, .video].map { gate.reason(kind, $0)?.rawValue ?? "-" } }
    }
    var view = View()
    view.all = reasons(gate)
    gate.link = nil
    let asked = try await engine.parts.journal.manual(session.account).filter { !$0.isFailed }.map { "\($0.id)" }
    view.chosen = reasons(gate) + asked
    return view
  }

  /// What happened while it ran counts.
  private func idle(_ news: LiveValue<Int64>, _ heard: Int64, _ wake: (LiveValue<Int64>, Int64)?, _ atMost: Duration) async {
    let clock = engine.parts.clock
    await withTaskGroup(of: Void.self) { group in
      group.addTask { _ = await news.first { $0 != heard } }
      if let wake { group.addTask { _ = await wake.0.first { $0 != wake.1 } } }
      group.addTask { try? await clock.sleep(for: atMost) }
      await group.next()
      group.cancelAll()
    }
  }
}
