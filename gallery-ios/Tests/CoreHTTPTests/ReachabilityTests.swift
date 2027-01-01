@testable import CoreHTTP
import CoreAPI
import Foundation
import Synchronization
import Testing

/// Time that moves when the test says so.
final class FakeTimers: Timers {
  private struct Due {
    let at: Double
    let id: Int
    let action: @Sendable () -> Void
  }

  private let state = Mutex<(now: Double, next: Int, due: [Due])>((0, 0, []))
  var now: Double { state.withLock { $0.now } }
  /// How many were started and have neither run nor been stopped.
  var running: Int { state.withLock { $0.due.count } }

  func after(_ seconds: Double, _ action: @escaping @Sendable () -> Void) -> @Sendable () -> Void {
    let id = state.withLock { state in
      state.next += 1
      state.due.append(Due(at: state.now + seconds, id: state.next, action: action))
      return state.next
    }
    return { [weak self] in self?.state.withLock { $0.due.removeAll { $0.id == id } } }
  }

  func advance(_ seconds: Double) {
    let end = now + seconds
    while let next = state.withLock({ state -> Due? in
      guard let first = state.due.min(by: { ($0.at, $0.id) < ($1.at, $1.id) }), first.at <= end else { return nil }
      state.due.removeAll { $0.id == first.id }
      state.now = max(state.now, first.at)
      return first
    }) { next.action() }
    state.withLock { $0.now = end }
  }
}

/// Android's offline rules, "Start and session".
final class ReachabilityTests {
  private enum Says { case yes, no, nobody, nothing, later(Double) }

  private let timers = FakeTimers()
  private let says = Shared(Says.yes)
  private let busy = Shared(false)
  private let probes = Shared<[Double]>([])

  private func reachability(foreground: Bool = true) -> Reachability {
    let made = Reachability(foreground: foreground, timers: timers, busy: { [busy] in busy.value }) { [timers, says, probes] done in
      probes.change { $0.append(timers.now) }
      switch says.value {
      case .yes: done(true)
      case .no: done(false)
      case .nobody: done(nil)
      case .nothing: break
      case let .later(seconds): return timers.after(seconds) { done(true) }
      }
      return {}
    }
    made.start()
    return made
  }

  @Test func aScreenKnowsAtItsStartWhetherTheServerAnswers() {
    says.value = .later(0.1)
    let server = reachability()
    #expect(server.server == .unknown && server.mayTry())
    timers.advance(0.1)
    #expect(server.server == .reachable && server.mayTry())
  }

  @Test func aCheckAfterAMoveDoesNotTakeTheAnswerOfTheProbeStillAskingWhereTheAppWas() {
    let at = Shared<String?>("old"), asked = Shared<[String?]>([]), old = Shared<(@Sendable (Bool?) -> Void)?>(nil)
    let server = Reachability(foreground: true, timers: timers, target: { [at] in at.value }) { [at, asked, old] done in
      asked.change { $0.append(at.value) }
      if at.value == "old" { old.value = done } else { done(true) }
      return {}
    }
    server.start()
    #expect(asked.value == ["old"])
    at.value = "new"
    server.forget()
    let answered = Shared<Bool?>(nil)
    server.check { [answered] in answered.value = $0 }
    #expect(asked.value == ["old", "new"], "its own probe")
    #expect(answered.value == true && server.server == .reachable)
    // What the old one finds later says nothing of the new address.
    old.value?(false)
    #expect(server.server == .reachable)
  }

  @Test func withoutAScreenNothingProbes() {
    let server = reachability(foreground: false)
    server.failed()
    timers.advance(600)
    #expect(probes.value.isEmpty)
    server.foreground(true)
    #expect(probes.value.count == 1 && server.server == .reachable)
  }

  /// Every 5 s at most for two minutes (#1571), then with growing pauses.
  @Test func afterOneFailureRequestsFailAtOnceAndProbesComeOftenForTwoMinutesThenWithPausesUpToAMinute() {
    let server = reachability()
    probes.value = []
    says.value = .no
    server.failed()
    #expect(!server.mayTry())
    timers.advance(320)
    #expect(probes.value == [1, 3] + stride(from: 7, through: 122, by: 5) + [132, 152, 192, 252, 312])
    says.value = .yes
    timers.advance(60)
    #expect(server.server == .reachable)
    probes.value = []
    timers.advance(600)
    #expect(probes.value.isEmpty, "no probe while it answers")
    says.value = .no
    server.failed()
    server.foreground(false)
    timers.advance(600)
    #expect(probes.value.isEmpty, "nor without a screen")
  }

  /// Behind a VPN that needs a while after the phone woke up: no network change says that it is back.
  @Test(arguments: [20.0, 50, 79, 110]) func aServerThatComesBackIsNoticedWithinOneShortPauseAndOneTry(after away: Double) {
    let server = reachability()
    says.value = .nothing
    server.failed()
    timers.advance(away)
    #expect(server.server == .unreachable)
    says.value = .yes
    timers.advance(8)
    #expect(server.server == .reachable)
  }

  @Test func comingBackToTheAppStartsTheShortPausesOver() {
    says.value = .no
    let server = reachability()
    timers.advance(400)
    server.foreground(false)
    timers.advance(400)
    probes.value = []
    let back = timers.now
    server.foreground(true)
    timers.advance(17)
    #expect(probes.value.map { $0 - back } == [0, 1, 3, 7, 12, 17])
  }

  @Test func aServerThatNeverAnswersIsKnownToBeGoneWithinThreeSeconds() {
    says.value = .nothing
    let server = reachability()
    timers.advance(2.9)
    #expect(server.server == .unknown)
    timers.advance(0.1)
    #expect(server.server == .unreachable)
  }

  @Test func anotherNetworkIsTriedAtOnceAndThePausesStartOver() {
    says.value = .no
    let server = reachability()
    timers.advance(100)
    probes.value = []
    let changed = timers.now
    server.networkChanged()
    timers.advance(2)
    #expect(probes.value == [changed, changed + 1])
    says.value = .yes
    server.networkChanged()
    #expect(server.server == .reachable)
  }

  @Test func aNetworkChangeIsNoticedWhileTheServerStillSeemsToAnswer() {
    let server = reachability()
    says.value = .no
    server.networkChanged()
    #expect(server.server == .unreachable)
  }

  @Test func inTheBackgroundAJobMayTryAgainAfterAWhileOrOnAnotherNetwork() {
    let server = reachability(foreground: false)
    server.failed()
    #expect(!server.mayTry())
    timers.advance(29.9)
    #expect(!server.mayTry())
    timers.advance(0.1)
    #expect(server.mayTry())
    server.failed()
    server.networkChanged()
    #expect(server.mayTry())
  }

  @Test func aRequestWithoutAnAnswerIsGivenUpWithinFiveSecondsWhenTheServerIsGone() {
    let server = reachability()
    says.value = .nothing
    let gaveUp = Shared<Double?>(nil), start = timers.now
    _ = server.watch { [timers] in gaveUp.value = timers.now - start }
    timers.advance(5)
    #expect(gaveUp.value == 4.5 && server.server == .unreachable)
  }

  @Test func aSlowAnswerOfAServerThatIsThereIsWaitedFor() {
    let server = reachability()
    let gaveUp = Shared(false)
    let unwatch = server.watch { gaveUp.value = true }
    timers.advance(20)
    #expect(!gaveUp.value && probes.value == [0, 1.5, 6.5, 11.5, 16.5])
    unwatch()
    probes.value = []
    timers.advance(20)
    #expect(probes.value.isEmpty, "nothing is watched any more")
  }

  @Test func aWatchThatEndsWhileItsProbeRunsGivesNothingUp() {
    let server = reachability()
    says.value = .nothing
    let gaveUp = Shared(false)
    let unwatch = server.watch { gaveUp.value = true }
    timers.advance(2)
    unwatch()
    timers.advance(20)
    #expect(!gaveUp.value)
  }

  @Test func callersAtTheSameTimeShareOneProbe() async {
    let server = reachability(foreground: false)
    says.value = .later(0.1)
    let answers = Shared<[Bool]>([])
    for _ in 1...3 { server.check { answer in answers.change { $0.append(answer) } } }
    timers.advance(0.1)
    #expect(answers.value == [true, true, true] && probes.value.count == 1)
    says.value = .yes
    #expect(await server.check())
    #expect(probes.value.count == 2, "and a later one asks again")
  }

  @Test func aProbeThatIsSlowBecauseAnUploadFillsTheLineSaysNothing() {
    let server = reachability()
    busy.value = true
    says.value = .nothing
    let answer = Shared<Bool?>(nil)
    server.check { answer.value = $0 }
    timers.advance(3)
    #expect(answer.value == true && server.server == .reachable)
    says.value = .no
    server.check { answer.value = $0 }
    #expect(answer.value == false && server.server == .unreachable, "a refusal does")
  }

  @Test func withNoServerToAskNothingIsKnown() {
    says.value = .nobody
    #expect(reachability().server == .unknown)
  }
}
