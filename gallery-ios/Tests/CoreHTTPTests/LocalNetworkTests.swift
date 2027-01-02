@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing

/// The system's side of the permission: what a connection to the server says, whether the app is active, and time, all when the
/// test says so.
final class FakeLocalNetwork: Sendable {
  private struct State {
    var sign: LocalNetworkSign?
    var tell: [Int: @Sendable (LocalNetworkSign) -> Void] = [:]
    var watched = 0
  }

  let foreground = Foreground()
  /// What is remembered of it: whether the question was answered.
  let answered: Shared<Bool>
  let timers = FakeTimers()
  private let state: Mutex<State>

  init(_ sign: LocalNetworkSign? = nil, answered: Bool = false) {
    state = Mutex(State(sign: sign))
    self.answered = Shared(answered)
    foreground.set(true, isActive: true)
  }

  func setActive(_ active: Bool) { foreground.set(true, isActive: active) }

  /// How many connections were begun, and how many are still held.
  var watched: Int { state.withLock { $0.watched } }
  var held: Int { state.withLock { $0.tell.count } }

  var it: LocalNetwork {
    LocalNetwork(front: foreground.front, answered: { [answered] in answered.value }, remember: { [answered] in answered.value = true }, timers: timers) { [self] _, tell in
      let (number, sign) = state.withLock { state in
        state.watched += 1
        state.tell[state.watched] = tell
        return (state.watched, state.sign)
      }
      if let sign { tell(sign) }
      return { [self] in state.withLock { _ = $0.tell.removeValue(forKey: number) } }
    }
  }

  func say(_ sign: LocalNetworkSign) {
    state.withLock { state in
      state.sign = sign
      return Array(state.tell.values)
    }.forEach { $0(sign) }
  }

  /// Lets what was said arrive. Long enough for a busy Mac; nothing is decided by it.
  func settle() async { for _ in 1...20 { try? await Task.sleep(for: .milliseconds(2)) } }
}

@Suite(.timeLimit(.minutes(1)))
struct LocalNetworkTests {
  private let server = ServerURL("http://192.168.1.5:2283")!

  /// An answer under way, and what it was once it came.
  private final class Asking: Sendable {
    let came = Shared<LocalNetwork.Answer?>(nil)
    init(_ network: LocalNetwork, _ server: ServerURL) {
      Task { [came] in came.value = await network.answer(server) }
    }
  }

  private func ask(_ fake: FakeLocalNetwork) async -> Asking {
    let asking = Asking(fake.it, server)
    await fake.settle()
    return asking
  }

  /// Given iOS asks the user, when they take their time, then nothing is said of it, however long it takes; when they allow it,
  /// the search goes on.
  @Test func nothingIsDecidedWhileTheUserIsAskedAndAllowGoesOn() async {
    let fake = FakeLocalNetwork(.closed)
    let asking = await ask(fake)
    fake.timers.advance(0.5)
    fake.setActive(false)
    await fake.settle()
    fake.timers.advance(600)
    await fake.settle()
    #expect(asking.came.value == nil, "the question is still on screen")
    fake.setActive(true)
    await fake.settle()
    #expect(asking.came.value == nil, "the connection may need a moment")
    fake.say(.open)
    await fake.settle()
    #expect(asking.came.value == .allowed)
    #expect(fake.held == 0 && fake.timers.running == 0, "nothing is left behind")
  }

  @Test func allowMayReachTheConnectionBeforeTheApp() async {
    let fake = FakeLocalNetwork(.closed)
    let asking = await ask(fake)
    fake.setActive(false)
    await fake.settle()
    fake.say(.open)
    await fake.settle()
    #expect(asking.came.value == nil, "nothing is sent before the app is in front")
    fake.setActive(true)
    await fake.settle()
    #expect(asking.came.value == .allowed)
  }

  @Test func dontAllowIsSaidSoonAfterIt() async {
    let fake = FakeLocalNetwork(.closed)
    let asking = await ask(fake)
    fake.setActive(false)
    await fake.settle()
    fake.timers.advance(30)
    fake.setActive(true)
    await fake.settle()
    fake.timers.advance(LocalNetwork.patience - 0.1)
    await fake.settle()
    #expect(asking.came.value == nil)
    fake.timers.advance(0.1)
    await fake.settle()
    #expect(asking.came.value == .denied)
  }

  /// As on an iPad with iOS 26: the app stays active while the question is on screen, and is not for a hundredth of a second once
  /// it is answered.
  @Test func aQuestionThatLeavesTheAppActiveIsWaitedForToo() async {
    for allows in [false, true] {
      let fake = FakeLocalNetwork(.closed)
      let asking = await ask(fake)
      for _ in 1...4 {
        fake.timers.advance(5)
        await fake.settle()
      }
      #expect(asking.came.value == nil, "the question is still on screen")
      fake.setActive(false)
      fake.setActive(true)
      if allows { fake.say(.open) }
      await fake.settle()
      fake.timers.advance(LocalNetwork.patience)
      await fake.settle()
      #expect(asking.came.value == (allows ? .allowed : .denied))
      #expect(fake.answered.value, "iOS asks once")
    }
  }

  /// Nothing is known of an answer given to an earlier version of the app, and no question comes.
  @Test func anAnswerNothingIsKnownOfIsNotWaitedForForever() async {
    let fake = FakeLocalNetwork(.closed)
    let asking = await ask(fake)
    fake.timers.advance(LocalNetwork.patience)
    await fake.settle()
    #expect(asking.came.value == nil)
    fake.timers.advance(LocalNetwork.longest)
    await fake.settle()
    #expect(asking.came.value == .denied)
    let again = await ask(fake)
    fake.timers.advance(LocalNetwork.patience)
    await fake.settle()
    #expect(again.came.value == .denied)
  }

  /// No question comes for what was answered before.
  @Test func whatWasDeniedBeforeIsSaidWithinTwoSeconds() async {
    let fake = FakeLocalNetwork(.closed, answered: true)
    let asking = await ask(fake)
    #expect(LocalNetwork.patience <= 2)
    fake.timers.advance(LocalNetwork.patience)
    await fake.settle()
    #expect(asking.came.value == .denied)
    #expect(fake.held == 0)
  }

  @Test func aWrongAddressOrAServerThatIsOffIsNoMatterOfPermission() async {
    let refused = await ask(FakeLocalNetwork(.open))
    #expect(refused.came.value == .unrelated, "at once")
    let silent = FakeLocalNetwork()
    let asking = await ask(silent)
    silent.timers.advance(LocalNetwork.patience)
    await silent.settle()
    #expect(asking.came.value == .unrelated)
  }

  @Test func onlyWhatThePermissionCanCauseIsLookedInto() {
    let fake = FakeLocalNetwork(), nas = ServerURL("http://nas.local:2283")!
    #expect(fake.it.mayExplain(.notConnectedToInternet, server))
    #expect(fake.it.mayExplain(.cannotFindHost, nas) && !fake.it.mayExplain(.cannotFindHost, server))
    for error in [URLError.Code.cannotConnectToHost, .networkConnectionLost, .timedOut, nil] { #expect(!fake.it.mayExplain(error, nas)) }
    fake.setActive(false)
    #expect(fake.it.mayExplain(.timedOut, server), "it may have waited under the question")
  }

  @Test func aPersonWhoGoesAwayLeavesNothingBehind() async {
    let fake = FakeLocalNetwork(.closed)
    let task = Task { await fake.it.answer(server) }
    let opening = Task { await fake.it.opened(server) }
    await fake.settle()
    #expect(fake.held == 2)
    task.cancel()
    opening.cancel()
    #expect(await task.value == .unrelated)
    #expect(await opening.value == false)
    #expect(fake.held == 0 && fake.timers.running == 0)
  }

  /// After "Don't Allow", perhaps an hour later in the Settings app.
  @Test func itIsToldWhenTheUserAllowsItLater() async {
    let fake = FakeLocalNetwork(.closed), opened = Shared(false)
    Task { opened.value = await fake.it.opened(server) }
    await fake.settle()
    fake.timers.advance(3600)
    fake.setActive(false)
    await fake.settle()
    fake.say(.open)
    await fake.settle()
    #expect(!opened.value, "not before the app is in front again")
    fake.setActive(true)
    await fake.settle()
    #expect(opened.value)
  }

  @Test func whatWasNeverClosedIsNotToldAsOpened() async {
    let fake = FakeLocalNetwork(.open), opened = Shared(false)
    let task = Task { opened.value = await fake.it.opened(server) }
    await fake.settle()
    #expect(!opened.value, "else a search that fails for another reason would begin again and again")
    task.cancel()
  }

  // MARK: The search of an address

  /// What URLSession says while the system holds a request back, until `allowed`.
  private final class HeldBack: URLProtocol, @unchecked Sendable {
    static let allowed = Shared(false)
    static let asked = Shared(0)
    override class func canInit(with request: URLRequest) -> Bool { !allowed.value && request.url?.host == "127.0.0.1" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
      Self.asked.change { $0 += 1 }
      client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
    }
    override func stopLoading() {}
  }

  @Test func theServerIsFoundAfterAllowWithoutAnotherTap() async throws {
    let server = try await LocalServer(), fake = FakeLocalNetwork(.closed), folder = Folder()
    (HeldBack.allowed.value, HeldBack.asked.value) = (false, 0)
    let wire = Wire(ClientIdentity(version: "1", deviceModel: "m"), FileLog(folder: folder.url, redactor: Redactor()), nil, FakeNetwork(), anchors: .init()) {
      $0.protocolClasses = [HeldBack.self]
    }
    let found = Shared<Discovered?>(nil)
    let search = Task {
      found.value = try await Discovery(wire, localNetwork: fake.it, headers: { _ in [] }).resolve(ServerAddress(url: ServerURL(server.url("/"))!))
    }
    while fake.held == 0 { try await Task.sleep(for: .milliseconds(2)) }
    fake.setActive(false)
    await fake.settle()
    fake.timers.advance(60)
    await fake.settle()
    #expect(found.value == nil, "no error while the user is asked")
    HeldBack.allowed.value = true
    fake.say(.open)
    fake.setActive(true)
    try await search.value
    guard case let .found(endpoint) = found.value else { Issue.record("\(String(describing: found.value))"); return }
    #expect(endpoint.text == server.url("/api"))

    // And where the answer is no.
    HeldBack.allowed.value = false
    let no = FakeLocalNetwork(.closed, answered: true)
    let again = Task { try await Discovery(wire, localNetwork: no.it, headers: { _ in [] }).resolve(ServerAddress(url: ServerURL(server.url("/"))!)) }
    while no.timers.running == 0 { try await Task.sleep(for: .milliseconds(2)) }
    await no.settle()
    no.timers.advance(LocalNetwork.patience)
    guard case .localNetworkDenied = try await again.value else { Issue.record("it was not said"); return }
  }
}
