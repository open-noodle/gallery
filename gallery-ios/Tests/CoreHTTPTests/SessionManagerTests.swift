@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing

/// Android's `SessionManagerTest`, by name.
struct SessionManagerTests {
  struct Broken: Error { let what: String }

  final class MemoryStore: SessionStore {
    private let kept = Mutex(StoredSession())
    let onSave = Shared<@Sendable () async throws -> Void>({})
    let onDestroy = Shared<@Sendable () throws -> Void>({})

    var value: StoredSession {
      get { kept.withLock { $0 } }
      set { kept.withLock { $0 = newValue } }
    }

    func load() async throws -> StoredSession { value }

    func save(_ stored: StoredSession) async throws {
      try await onSave.value()
      value = stored
    }

    func destroySecret(_ reason: SessionEnd) async throws {
      try onDestroy.value()
      kept.withLock { kept in
        guard case let .active(session) = kept.state else { return kept.secret = nil }
        kept.state = reason == .expired ? .expired(session.account) : .signedOut
        kept.unfinished = UnfinishedEnd(session.account, reason)
        kept.secret = nil
      }
    }
  }

  private let alice = AccountKey(userId: .number(1), local: "a")
  private let bob = AccountKey(userId: .number(2), local: "b")
  private let secret = SessionSecret(endpoint: "https://photos.test/api", token: "token", user: .init(name: "Alice", email: "alice@test.local"))
  private let events = Events()
  private let store = MemoryStore()
  private let hookError = Shared<(any Error)?>(nil)
  private let failures = Shared<[any Error]>([])

  private func manager() async throws -> SessionManager {
    try await SessionManager.restore(
      store,
      hooks: [
        SessionEndHook { [events, hookError] account, reason in
          events.add("wipe \(account.local) \(reason)")
          if let error = hookError.value { throw error }
        },
        SessionEndHook { [events] account, _ in events.add("second \(account.local)") },
      ]
    ) { [failures] error in failures.change { $0.append(error) } }
  }

  private func session(_ sessions: SessionManager) throws -> Session {
    guard case let .active(session) = sessions.state.value else { throw Broken(what: "nobody is signed in") }
    return session
  }

  @Test func signingInActivatesASessionAndEverySignInGetsAHigherGeneration() async throws {
    let sessions = try await manager()
    let first = try await sessions.signIn(alice, secret)
    #expect(sessions.state.value == .active(first))
    try await sessions.signOut()
    #expect(sessions.state.value == .signedOut)
    #expect(try await sessions.signIn(alice, secret).generation == first.generation + 1)
  }

  @Test func aGenerationIsNotReusedAfterTheProcessRestarts() async throws {
    let first = try await manager().signIn(alice, secret)
    let second = try await manager()
    #expect(second.state.value == .active(first))
    try await second.signOut()
    #expect(try await manager().signIn(alice, secret).generation > first.generation)
  }

  @Test func workOfTheCurrentSessionIsCommitted() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    let outcome = try await sessions.run(session, work: { 7 }, commit: { [events] in events.add("commit \($0)") })
    #expect(outcome == .committed && events.all == ["commit 7"])
  }

  @Test func workOfAnOlderGenerationNeverStarts() async throws {
    let sessions = try await manager()
    let old = try await sessions.signIn(alice, secret)
    _ = try await sessions.signIn(alice, secret)
    let outcome = try await sessions.run(old, work: { [events] in events.add("work") }, commit: { [events] in events.add("commit") })
    #expect(outcome == .dropped && events.all.isEmpty)
  }

  @Test func aResultThatArrivesAfterSignOutIsDroppedAndWipingWaitsForTheWorkToEnd() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    let answer = Latch(), started = Latch()
    let request = Task { [events] in
      // A call that cannot be cancelled.
      try await sessions.run(session, work: { started.open(); await answer.wait(); events.add("late answer") }, commit: { events.add("commit") })
    }
    await started.wait()
    let signOut = Task { try await sessions.signOut() }
    await eventually("signed out") { sessions.state.value == .signedOut }
    await aMoment()
    #expect(events.all.isEmpty, "not wiped while work runs")
    answer.open()
    try await signOut.value
    #expect(try await request.value == .dropped)
    #expect(events.all == ["late answer", "wipe a signedOut", "second a"])
  }

  @Test func aCommitThatHasStartedFinishesBeforeTheWipe() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    let disk = Latch(), started = Latch()
    let request = Task { [events] in
      try await sessions.run(session, work: { 1 }, commit: { _ in
        started.open()
        await disk.wait()
        events.add(Task.isCancelled ? "cancelled" : "committed")
      })
    }
    await started.wait()
    let signOut = Task { try await sessions.signOut() }
    await eventually("signed out") { sessions.state.value == .signedOut }
    await aMoment()
    disk.open()
    try await signOut.value
    _ = try await request.value
    #expect(events.all == ["committed", "wipe a signedOut", "second a"])
  }

  @Test(.timeLimit(.minutes(1))) func workCanSignOutItsOwnSession() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    let outcome = try await sessions.run(session, work: { try await sessions.signOut() }, commit: { [events] in events.add("commit") })
    #expect(outcome == .dropped)
    await eventually("wiped") { events.all.count == 2 }
    #expect(sessions.state.value == .signedOut && events.all == ["wipe a signedOut", "second a"])
  }

  @Test func aConfirmed401ExpiresTheSessionAndKeepsItsAccount() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    await sessions.onUnauthorized(session, fromVerifiedServer: true)
    #expect(sessions.state.value == .expired(alice))
    #expect(events.all == ["wipe a expired", "second a"])
    #expect(try await sessions.signIn(alice, secret).account == alice)
    #expect(events.all.count == 2, "signing in again wipes nothing")
  }

  @Test func a401FromAnUnverifiedHostChangesNothing() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    await sessions.onUnauthorized(session, fromVerifiedServer: false)
    #expect(sessions.state.value == .active(session))
  }

  @Test func aLate401ForAnOldTokenNeverEndsANewerSession() async throws {
    let sessions = try await manager()
    let old = try await sessions.signIn(alice, secret)
    let new = try await sessions.signIn(alice, secret)
    #expect(old != new)
    await sessions.onUnauthorized(old, fromVerifiedServer: true)
    #expect(sessions.state.value == .active(new))
  }

  @Test func anotherAccountReplacesAnActiveOrAnExpiredOneAfterClearingIt() async throws {
    let sessions = try await manager()
    let first = try await sessions.signIn(alice, secret)
    _ = try await sessions.signIn(bob, secret)
    #expect(events.all == ["wipe a replaced", "second a"])
    events.clear()
    await sessions.onUnauthorized(try session(sessions), fromVerifiedServer: true)
    #expect(try await sessions.signIn(alice, secret).generation > first.generation)
    #expect(events.all == ["wipe b expired", "second b", "wipe b replaced", "second b"])
  }

  @Test func runningWorkIsCancelled() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    let started = Latch()
    let request = Task { [events] in
      try await sessions.run(session, work: { started.open(); try await Task.sleep(for: .seconds(60)) }, commit: { events.add("commit") })
    }
    await started.wait()
    try await sessions.signOut()
    #expect(try await request.value == .dropped)
  }

  @Test func aFailingHookDoesNotStopTheOthersIsReportedAndBlocksTheNextSignInUntilItWorks() async throws {
    let sessions = try await manager()
    _ = try await sessions.signIn(alice, secret)
    hookError.value = Broken(what: "disk")
    try await sessions.signOut()
    #expect(events.all == ["wipe a signedOut", "second a"])
    #expect(failures.value.count == 1)
    await #expect(throws: SessionError.self, "signed in over uncleared data") { try await sessions.signIn(bob, secret) }
    hookError.value = nil
    _ = try await sessions.signIn(bob, secret)
    #expect(events.all.suffix(2).first == "wipe a signedOut")
  }

  @Test func aSignOutCutShortByProcessDeathIsFinishedAtTheNextStart() async throws {
    store.value = StoredSession(.signedOut, lastGeneration: 4, unfinished: UnfinishedEnd(alice, .signedOut))
    _ = try await manager()
    #expect(events.all == ["wipe a signedOut", "second a"])
    #expect(store.value.unfinished == nil)
  }

  @Test func aResultThatArrivesWhileTheEndIsStillBeingSavedIsDropped() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    let answer = Latch(), disk = Latch(), started = Latch()
    let request = Task { [events] in
      try await sessions.run(session, work: { started.open(); await answer.wait() }, commit: { events.add("commit") })
    }
    await started.wait()
    store.onSave.value = { await disk.wait() }
    let signOut = Task { try await sessions.signOut() }
    await eventually("signed out") { sessions.state.value == .signedOut }
    answer.open()
    #expect(try await request.value == .dropped)
    disk.open()
    try await signOut.value
    #expect(events.all == ["wipe a signedOut", "second a"])
  }

  @Test func workStopsEvenWhenTheEndCannotBeSavedAndTheNextSignInClearsFirst() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    let started = Latch()
    let request = Task { [events] in
      try await sessions.run(session, work: { started.open(); try await Task.sleep(for: .seconds(60)) }, commit: { events.add("commit") })
    }
    await started.wait()
    store.onSave.value = { throw Broken(what: "disk full") }
    try await sessions.signOut()
    #expect(try await request.value == .dropped)
    #expect(sessions.state.value == .signedOut)
    #expect(failures.value.contains { ($0 as? Broken)?.what == "disk full" }, "said")
    store.onSave.value = {}
    #expect(events.all == ["wipe a signedOut", "second a"])
    _ = try await sessions.signIn(bob, secret)
  }

  @Test func aSignOutThatCannotBeSavedIsNotUndoneByTheNextStart() async throws {
    let sessions = try await manager()
    _ = try await sessions.signIn(alice, secret)
    store.onSave.value = { throw Broken(what: "disk full") }
    try await sessions.signOut()
    store.onSave.value = {}
    events.clear()
    let again = try await manager()
    #expect(again.state.value == .signedOut && again.active == nil)
    #expect(events.all == ["wipe a signedOut", "second a"])
  }

  @Test func aSessionWithoutASecretThatNothingExplainsWasSignedOut() async throws {
    _ = try await manager().signIn(alice, secret)
    store.value.secret = nil
    #expect(try await manager().state.value == .signedOut)
    #expect(events.all == ["wipe a signedOut", "second a"])
  }

  @Test(arguments: [false, true])
  func aFailedSignInOfTheAccountThatWasThereLeavesItToBeClearedBeforeAnyoneElse(_ expired: Bool) async throws {
    let sessions = try await manager()
    let first = try await sessions.signIn(alice, secret)
    if expired { await sessions.onUnauthorized(first, fromVerifiedServer: true) }
    store.onSave.value = { [store] in
      store.onSave.value = {}
      throw Broken(what: "no key")
    }
    await #expect(throws: Broken.self) { try await sessions.signIn(alice, secret) }
    #expect(sessions.state.value == .expired(alice), "it waits")
    #expect(try await manager().state.value == .expired(alice))
    #expect(events.all.contains("wipe a expired"))
    _ = try await sessions.signIn(bob, secret)
    #expect(events.all.contains("wipe a replaced"))
    #expect(sessions.generation > first.generation + 1, "a generation is never reused")
  }

  @Test func aCancelledSignInOfTheAccountThatWasThereLeavesItWaiting() async throws {
    let sessions = try await manager()
    let first = try await sessions.signIn(alice, secret)
    await sessions.onUnauthorized(first, fromVerifiedServer: true)
    try await cancelDuringSave(sessions)
    #expect(sessions.state.value == .expired(alice))
    try await cancelAsTheLastStepRuns(sessions)
    #expect(sessions.state.value == .expired(alice))
  }

  private func cancelDuringSave(_ sessions: SessionManager) async throws {
    let disk = Latch(), saving = Latch()
    store.onSave.value = { saving.open(); await disk.wait() }
    let attempt = Task { [alice, secret] in try await sessions.signIn(alice, secret) }
    await saving.wait()
    attempt.cancel()
    await #expect(throws: CancellationError.self, "a cancelled caller was told of a session") { try await attempt.value }
    disk.open()
    store.onSave.value = {}
    await eventually("forgotten") { store.value.secret == nil }
    await aMoment()
  }

  private func cancelAsTheLastStepRuns(_ sessions: SessionManager) async throws {
    let late = Shared<Task<Session, any Error>?>(nil), known = Latch()
    store.onSave.value = { [store] in
      store.onSave.value = {}
      await known.wait()
      late.value?.cancel()
    }
    let attempt = Task { [alice, secret] in try await sessions.signIn(alice, secret) }
    late.value = attempt
    known.open()
    await #expect(throws: CancellationError.self, "a cancelled caller was told of a session") { try await attempt.value }
    await eventually("forgotten") { store.value.secret == nil }
    await aMoment()
  }

  @Test func aSignInThatCameTooLateDoesNotReplaceASession() async throws {
    let sessions = try await manager()
    let before = sessions.generation
    let session = try await sessions.signIn(bob, secret)
    await #expect(throws: SessionError.self) { try await sessions.signIn(alice, secret, after: before) }
    #expect(sessions.state.value == .active(session) && events.all.isEmpty)
    try await sessions.signOut()
    _ = try await sessions.signIn(alice, secret, after: sessions.generation)
  }

  /// The contract every `SessionEndHook` keeps.
  @Test func noEndClearsWhatTheUserChoseNorWhatBelongsToTheDevice() {
    let choices: Set<AccountData> = [.albumChoices, .deviceAlbumLinks, .journal]
    let device: Set<AccountData> = [.hashes, .serverAddress, .headers, .certificate]
    let always: Set<AccountData> = [.token, .cookies, .remoteTables, .pin, .widgetCredentials, .caches]
    let switches: Set<AccountData> = [.endpointSwitching, .backupSwitch]
    #expect(Set(AccountData.allCases) == choices.union(device).union(always).union(switches), "all of them")
    #expect(SessionEnd.signedOut.clears == always.union(switches))
    #expect(SessionEnd.replaced.clears == always.union(switches))
    #expect(SessionEnd.expired.clears == always, "backup waits for the same account")
  }

  @Test func aTokenThatCanNeitherBeRemovedNorDestroyedKeepsTheSessionAndSaysSo() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    store.onSave.value = { throw Broken(what: "disk full") }
    store.onDestroy.value = { throw Broken(what: "read-only") }
    await #expect(throws: SessionError.self) { try await sessions.signOut() }
    #expect(sessions.state.value == .active(session) && events.all.isEmpty)
    #expect(try await sessions.run(session, work: {}, commit: {}) == .committed, "it goes on")
    store.onSave.value = {}
    try await sessions.signOut()
    #expect(sessions.state.value == .signedOut)
  }

  @Test func aCancelledSignInNeverSignsInHoweverFarItGot() async throws {
    let sessions = try await manager()
    try await cancelDuringSave(sessions)
    #expect(sessions.state.value == .signedOut && store.value.secret == nil)
    try await cancelAsTheLastStepRuns(sessions)
    #expect(sessions.state.value == .signedOut && store.value.secret == nil)
  }

  @Test func aKeychainThatFailsWhileSomethingIsKeptEndsTheSessionAFullDiskDoesNot() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    for error: any Error in [Broken(what: "full"), VaultError.full, VaultError.locked] {
      store.onSave.value = { throw error }
      #expect(try await sessions.update(session) { $0.verified = ["x"] } == false)
      #expect(sessions.state.value == .active(session))
    }
    store.onSave.value = { [store] in
      store.onSave.value = {}
      throw VaultError.failed(-1)
    }
    #expect(try await sessions.update(session) { $0.verified = ["x"] } == false)
    #expect(sessions.state.value == .expired(alice))
    #expect(events.all == ["wipe a expired", "second a"])
  }

  @Test func aFailureOfTheWorkReachesTheCallerWhileTheSessionLives() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    await #expect(throws: Broken.self) { try await sessions.run(session, work: { throw Broken(what: "broken") }, commit: {}) }
    #expect(try await sessions.run(session, work: {}, commit: {}) == .committed, "the session survives it")
  }

  @Test func theSecretLivesExactlyAsLongAsTheSessionAcrossRestarts() async throws {
    let sessions = try await manager()
    let session = try await sessions.signIn(alice, secret)
    #expect(sessions.secret == secret)
    #expect(try await manager().secret == secret)
    await sessions.onUnauthorized(session, fromVerifiedServer: true)
    #expect(sessions.secret == nil && store.value.secret == nil)
  }

  @Test func theSecretOfAnOlderSessionCannotBeChanged() async throws {
    let sessions = try await manager()
    let old = try await sessions.signIn(alice, secret)
    let new = try await sessions.signIn(alice, secret)
    #expect(try await sessions.update(old) { $0.token = "old" } == false)
    #expect(try await sessions.update(new) { $0.endpoint = "https://new.test/api" } == true)
    var expected = secret
    expected.endpoint = "https://new.test/api"
    #expect(store.value.secret == expected && sessions.secret == expected)
  }

  @Test func aSignInWhoseTokenCannotBeKeptLeavesNobodySignedIn() async throws {
    let sessions = try await manager()
    store.onSave.value = { throw Broken(what: "no key") }
    await #expect(throws: Broken.self) { try await sessions.signIn(alice, secret) }
    #expect(sessions.state.value == .signedOut && sessions.active == nil)
    let outcome = try await sessions.run(Session(account: alice, generation: 1), work: { [events] in events.add("work") }, commit: {})
    #expect(outcome == .dropped && events.all.isEmpty)
  }

  @Test func aSecretNeverShowsInText() {
    var shown = secret
    shown.token = "t0ken"
    let stored = StoredSession(.active(Session(account: alice, generation: 1)), lastGeneration: 1, secret: shown)
    var dumped = ""
    dump(stored, to: &dumped)
    for text in ["\(stored)", String(reflecting: stored), dumped, "\(CustomHeader("X", "t0ken"))", "\([shown])"] {
      #expect(!text.contains("t0ken") && !text.contains("photos.test"), "\(text)")
    }
  }

  @Test func aStartOnALockedDeviceFailsAndEndsNothing() async throws {
    let vault = MemoryVault(), folder = Folder()
    let log = FileLog(folder: folder.url, redactor: Redactor())
    let store = DeviceSessionStore(file: folder.url.appendingPathComponent("session"), vault: vault, log: log)
    let session = try await SessionManager.restore(store, hooks: []) { _ in }.signIn(alice, secret)
    vault.fail(.locked)
    await #expect(throws: VaultError.locked) { try await SessionManager.restore(store, hooks: []) { _ in } }
    vault.fail(nil)
    #expect(try await SessionManager.restore(store, hooks: []) { _ in }.state.value == .active(session))
  }
}
