@testable import FeatureConnect
@testable import UIDesign
import CoreAPI
import CoreModel
import CoreREST
import Foundation
import SwiftUI
import Synchronization
import Testing

/// The second round: warnings, what is said aloud, what the app switcher shows, and the start.
@MainActor @Suite(.timeLimit(.minutes(1)))
final class Attack2ConnectTests {
  private final class Fake: SignIn {
    let here = Mutex("home")
    let calls = Mutex<[String]>([])
    let server: FoundServer
    init(_ server: FoundServer) { self.server = server }

    struct NoSession: SessionPort {
      let state = LiveValue(SessionState.signedOut)
      func signIn(_: AccountKey, _: SessionSecret) async throws -> Session { throw CancellationError() }
      func signOut() async throws {}
      func onUnauthorized(_: Session, fromVerifiedServer _: Bool) async {}
      func run<T: Sendable>(_: Session, work _: @escaping @Sendable () async throws -> T, commit _: @escaping @Sendable (T) async throws -> Void) async throws -> Outcome { .dropped }
    }

    var session: any SessionPort { NoSession() }
    var lastServer: String? { nil }
    var place: String { here.withLock { $0 } }
    func isAddress(_: String) -> Bool { true }
    func exposesSecrets(_: String) -> Bool { false }
    func find(_: String) async throws -> FindResult { .found(server) }
    func refresh(_ server: FoundServer) async throws -> FoundServer { server }
    func findDemo() async throws -> FindResult { .found(server) }

    func withPassword(_: FoundServer, _: String, _ password: String) async throws -> SignInResult {
      calls.withLock { $0.append(password) }
      return .failed(.unauthorized)
    }

    func withDemo(_: FoundServer) async throws -> SignInResult { .cancelled }
    func startOAuth(_: FoundServer) async throws -> OAuthStart { .disabled }
    func finishOAuth(_: String) async throws -> SignInResult { .notOurs }
    func cancelOAuth() {}
    func answerSameServer(_: PendingAccount, _: Bool) async throws -> SignInResult { .cancelled }
    func forget(_: PendingAccount) async {}
    func changePassword(_: PendingPassword, current _: String, new _: String) async throws -> AppError? { nil }
    func forget(_: PendingPassword) async {}
    func signOut() async -> Bool { true }
  }

  private let fake = Fake(FoundServer(endpoint: "http://nas.lan/api", address: "http://nas.lan", isPlainHTTP: true, facts: ServerFacts()))
  private var saved = ConnectModel.Saved()

  private func model() -> ConnectModel { ConnectModel(fake, speaks: SpokenVersions(gallery: ServerVersion(5, 11, 1), immich: ServerVersion(3, 4, 2)), saved: saved) { [unowned self] in saved = $0 } }

  private func settle(_ model: ConnectModel) async {
    for _ in 1...500 where model.busy != nil { try? await Task.sleep(for: .milliseconds(2)) }
    for _ in 1...50 { await Task.yield() }
  }

  private func atLogin() async -> ConnectModel {
    let model = model()
    model.address = "http://nas.lan"
    model.find()
    await settle(model)
    model.password("pw")
    #expect(model.question == .plainHTTP(server: "http://nas.lan"))
    model.answer(true)
    await settle(model)
    #expect(fake.calls.withLock { $0 } == ["pw"])
    return model
  }

  // MARK: The warning

  /// On another network another machine may have the address.
  @Test func theWarningAboutPlainHTTPCountsForOneNetwork() async {
    let model = await atLogin()
    model.password("again")
    #expect(model.question == nil)
    await settle(model)
    fake.here.withLock { $0 = "cafe" }
    model.password("in the cafe")
    #expect(model.question == .plainHTTP(server: "http://nas.lan"))
    model.dismiss()
    await settle(model)
    #expect(fake.calls.withLock { $0 } == ["pw", "again"])
  }

  /// Nobody knows where the device is when the form comes back.
  @Test func theWarningIsGivenAgainAfterARestart() async {
    _ = await atLogin()
    let again = model()
    #expect(again.step != .address)
    again.password("after a restart")
    #expect(again.question == .plainHTTP(server: "http://nas.lan"))
    await settle(again)
    #expect(fake.calls.withLock { $0 } == ["pw"])
  }

  // MARK: Aloud

  @Test func whatAServerSaysIsSaidAfterWhoSaysIt() {
    #expect(Said.by("https://photos.test", "Back, button") == "https://photos.test: Back, button")
    for problem in [Problem.refused("x"), .oauth("x"), .passwordNotChanged("x")] { #expect(problem.isServersWord) }
    for problem in [Problem.refused(nil), .oauth(nil), .wrongPassword, .unreachable] { #expect(!problem.isServersWord) }
  }

  // MARK: The app switcher

  @Test func noSecretIsOnTheScreenWhenTheAppLeavesIt() {
    for phase in [ScenePhase.inactive, .background] {
      for content in [PlainField.Content.password, .newPassword] { #expect(PlainField.hides(content, "x", in: phase)) }
      #expect(PlainField.hides(.address, "https://me:hunter2@nas.lan", in: phase) && !PlainField.hides(.address, "https://nas.lan", in: phase))
    }
    #expect(!PlainField.hides(.password, "x", in: .active) && !PlainField.hides(.address, "https://me:hunter2@nas.lan", in: .active))
  }

  // MARK: The start

  private struct Locked: Error {}
  private struct Broken: Error {}

  private func startup(_ unlocked: Shared<Bool>, _ tries: Shared<Int>, clear: @escaping @MainActor () throws -> Void = {}, _ make: @escaping @Sendable (Int) async throws -> Int) -> Startup<Int> {
    Startup(saysLocked: { $0 is Locked }, isUnlocked: { unlocked.value }, onFailure: { _ in }, clear: clear) {
      tries.change { $0 += 1 }
      return try await make(tries.value)
    }
  }

  private func text(_ startup: Startup<Int>) -> String {
    switch startup.state {
    case .starting: "starting"
    case let .failed(error): "failed \(type(of: error))"
    case let .ready(core): "ready \(core)"
    }
  }

  private func until(_ startup: Startup<Int>, _ expected: String) async {
    for _ in 1...1_000 where text(startup) != expected { try? await Task.sleep(for: .milliseconds(2)) }
    #expect(text(startup) == expected)
  }

  /// The device is unlocked while the start that finds it locked is still running.
  @Test func aStartThatFoundTheDeviceLockedGoesOnOnceItIsNot() async {
    let unlocked = Shared(false), tries = Shared(0)
    let startup = startup(unlocked, tries) { if $0 == 1 { throw Locked() } else { $0 } }
    startup.start()
    for _ in 1...100 { await Task.yield() }
    try? await Task.sleep(for: .milliseconds(50))
    #expect(text(startup) == "starting" && tries.value == 1)
    unlocked.value = true
    startup.unlocked()
    await until(startup, "ready 2")
  }

  @Test func anUnlockThatComesDuringTheStartIsNotLost() async {
    let unlocked = Shared(false), tries = Shared(0), go = Shared(false)
    let startup = startup(unlocked, tries) { attempt in
      while attempt == 1, !go.value { try await Task.sleep(for: .milliseconds(2)) }
      if attempt == 1 { throw Locked() }
      return attempt
    }
    startup.start()
    for _ in 1...500 where tries.value == 0 { try? await Task.sleep(for: .milliseconds(2)) }
    unlocked.value = true
    startup.unlocked()
    go.value = true
    await until(startup, "ready 2")
  }

  /// A keychain that says so for ever leaves no empty screen: there is a way out.
  @Test func aKeychainThatSaysItIsLockedOnAnUnlockedDeviceIsAFailureOneCanLeave() async {
    let unlocked = Shared(true), tries = Shared(0), broken = Shared(true)
    let startup = startup(unlocked, tries, clear: { broken.value = false }) { if broken.value { throw Locked() } else { $0 } }
    startup.start()
    await until(startup, "failed Locked")
    #expect(tries.value == 2)
    startup.clear()
    await until(startup, "ready 3")
  }

  @Test func afterAFailureAndAClearThatFailsOneCanTryAgain() async {
    let unlocked = Shared(true), tries = Shared(0)
    let startup = startup(unlocked, tries, clear: { throw Locked() }) { if $0 == 1 { throw Broken() } else { $0 } }
    startup.start()
    await until(startup, "failed Broken")
    startup.clear()
    #expect(text(startup) == "failed Locked")
    startup.start()
    startup.start()
    await until(startup, "ready 2")
    startup.start()
    #expect(tries.value == 2, "once at a time, and no more than once")
  }

  private final class Shared<T: Sendable>: Sendable {
    private let box: Mutex<T>
    init(_ value: T) { box = Mutex(value) }
    var value: T {
      get { box.withLock { $0 } }
      set { box.withLock { $0 = newValue } }
    }

    func change(_ change: (inout T) -> Void) { box.withLock { change(&$0) } }
  }
}
