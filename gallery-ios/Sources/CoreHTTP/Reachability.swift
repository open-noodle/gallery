import CoreAPI
import Foundation
import Synchronization

/// When things happen. The real one is `SystemTimers`.
protocol Timers: Sendable {
  var now: Double { get }
  /// In seconds. Returns what stops it.
  func after(_ seconds: Double, _ action: @escaping @Sendable () -> Void) -> @Sendable () -> Void
}

struct SystemTimers: Timers {
  private let queue = DispatchQueue(label: "timers", qos: .userInitiated)
  var now: Double { ProcessInfo.processInfo.systemUptime }

  func after(_ seconds: Double, _ action: @escaping @Sendable () -> Void) -> @Sendable () -> Void {
    let item = DispatchWorkItem(block: action)
    queue.asyncAfter(deadline: .now() + seconds, execute: item)
    nonisolated(unsafe) let stop = item  // `cancel` is thread safe.
    return { stop.cancel() }
  }
}

/// Whether the server answers, learned from every request and from probes. After one failure requests fail at once; a probe
/// tries again while a screen is up, and at once when the network changes or a screen comes up. A VPN that passes traffic again
/// after a while is no network change, so the pauses stay short for the first minutes and grow only then.
///
/// `probe` answers true when the server itself answered, nil when there is none to ask. It may be told to stop.
final class Reachability: Sendable {
  typealias Probe = @Sendable (_ done: @escaping @Sendable (Bool?) -> Void) -> @Sendable () -> Void

  private struct State {
    var server = ServerState.unknown
    var foreground: Bool
    var failedAt = 0.0
    /// Who waits for each probe that has not ended, by its round.
    var waiting: [Int: [@Sendable (Bool) -> Void]] = [:]
    /// The newest probe, and what it asks about: a check about another joins none.
    var asking: (round: Int, about: String?)?
    var round = 0
    /// The next probe while the server does not answer.
    var pause = 0.0
    var tryingSince = 0.0
    var stop: (@Sendable () -> Void)?
  }

  private let state: Mutex<State>
  private let timers: any Timers
  private let probe: Probe
  /// An upload fills the line, so a slow probe says nothing.
  private let busy: @Sendable () -> Bool
  private let onChange: @Sendable () -> Void
  /// What a probe asks, such as the address: an answer about another than the one asked now says nothing of it.
  private let target: @Sendable () -> String?

  /// Together at most 5 s, as on Android.
  static let patience = 1.5
  static let probeTimeout = 3.0
  static let doubtAgain = 5.0
  static let firstPause = 1.0
  static let shortPause = 5.0
  static let shortPausesFor = 120.0
  static let longestPause = 60.0
  static let retryInBackground = 30.0

  init(
    foreground: Bool, timers: any Timers, busy: @escaping @Sendable () -> Bool = { false },
    onChange: @escaping @Sendable () -> Void = {}, target: @escaping @Sendable () -> String? = { nil }, probe: @escaping Probe
  ) {
    state = Mutex(State(foreground: foreground))
    self.timers = timers
    self.busy = busy
    self.onChange = onChange
    self.target = target
    self.probe = probe
  }

  var server: ServerState { state.withLock { $0.server } }

  func start() { if state.withLock({ $0.foreground }) { check { _ in } } }

  func foreground(_ up: Bool) {
    let was = state.withLock { state in
      defer { state.foreground = up }
      return state.foreground
    }
    guard was != up else { return }
    if up { check { _ in } }
    plan(fromStart: true)
  }

  /// In the background nothing probes, so a job may try again once the failure is a while ago.
  func mayTry() -> Bool {
    state.withLock { $0.server != .unreachable || (!$0.foreground && timers.now - $0.failedAt >= Self.retryInBackground) }
  }

  func answered() { become(.reachable) }

  func failed() {
    state.withLock { $0.failedAt = timers.now }
    become(.unreachable)
  }

  /// Nothing is known about the new network. A screen finds out at once, and the pauses start over.
  func networkChanged() {
    if state.withLock({ $0.foreground }) {
      plan(fromStart: true)
      check { _ in }
    } else {
      become(.unknown)
    }
  }

  /// Another server, or none.
  func forget() { become(.unknown) }

  private func become(_ new: ServerState) {
    let before = state.withLock { state in
      defer { state.server = new }
      return state.server
    }
    guard before != new else { return }
    plan(fromStart: true)
    onChange()
  }

  /// A screen that is up asks again and again, while the server does not answer.
  private func plan(fromStart: Bool) {
    let old = state.withLock { state -> (@Sendable () -> Void)? in
      let old = state.stop
      state.stop = nil
      guard state.foreground, state.server == .unreachable else { return old }
      if fromStart || state.pause == 0 {
        state.pause = Self.firstPause
        state.tryingSince = timers.now
      } else {
        let isShort = timers.now - state.tryingSince < Self.shortPausesFor
        state.pause = min(state.pause * 2, isShort ? Self.shortPause : Self.longestPause)
      }
      state.stop = timers.after(state.pause) { [weak self] in
        self?.check { [weak self] answers in if !answers { self?.plan(fromStart: false) } }
      }
      return old
    }
    old?()
  }

  func check() async -> Bool {
    await withCheckedContinuation { done in check { done.resume(returning: $0) } }
  }

  /// Asks now. Callers at the same time share one probe, which none of them can end, unless it asks about another target.
  func check(_ done: @escaping @Sendable (Bool) -> Void) {
    let about = target()
    let round = state.withLock { state -> Int? in
      if let asking = state.asking, asking.about == about {
        state.waiting[asking.round, default: []].append(done)
        return nil
      }
      state.round += 1
      state.asking = (state.round, about)
      state.waiting[state.round] = [done]
      return state.round
    }
    guard let round else { return }
    let stop = Mutex<(@Sendable () -> Void)?>(nil)
    let timeout = timers.after(Self.probeTimeout) { [weak self] in
      stop.withLock { $0 }?()
      self?.finish(round, about, false, silent: true)
    }
    let ends = probe { [weak self] answer in
      timeout()
      self?.finish(round, about, answer, silent: false)
    }
    stop.withLock { $0 = ends }
  }

  private func finish(_ round: Int, _ about: String?, _ answer: Bool?, silent: Bool) {
    let waiting = state.withLock { state -> [@Sendable (Bool) -> Void]? in
      guard let waiting = state.waiting.removeValue(forKey: round) else { return nil }
      if state.asking?.round == round { state.asking = nil }
      return waiting
    }
    guard let waiting else { return }
    let inconclusive = silent && busy() && server != .unreachable
    // Moved meanwhile: what the probe found is about where the app no longer is.
    if target() == about {
      if answer == true {
        answered()
      } else if answer == false, !inconclusive {
        failed()
      }
    }
    waiting.forEach { $0(answer == true || inconclusive) }
  }

  /// A request without an answer is doubted after a while: either the server still answers a probe, or `giveUp` runs. Returns
  /// what ends the watch.
  func watch(_ giveUp: @escaping @Sendable () -> Void) -> @Sendable () -> Void {
    let watch = Watch()
    doubt(after: Self.patience, watch, giveUp)
    return { watch.end() }
  }

  private func doubt(after seconds: Double, _ watch: Watch, _ giveUp: @escaping @Sendable () -> Void) {
    watch.next(timers.after(seconds) { [weak self] in
      self?.check { [weak self] answers in
        if watch.isOver { return }
        if answers { self?.doubt(after: Self.doubtAgain, watch, giveUp) } else { giveUp() }
      }
    })
  }

  private final class Watch: Sendable {
    private struct State {
      var over = false
      var stop: (@Sendable () -> Void)?
    }

    private let state = Mutex(State())
    var isOver: Bool { state.withLock { $0.over } }

    func next(_ stop: @escaping @Sendable () -> Void) {
      if state.withLock({ state in
        state.stop = stop
        return state.over
      }) { stop() }
    }

    func end() {
      state.withLock { state in
        state.over = true
        return state.stop
      }?()
    }
  }
}
