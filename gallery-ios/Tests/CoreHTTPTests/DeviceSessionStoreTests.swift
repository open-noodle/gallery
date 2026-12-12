@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Testing

/// Session and secrets on the device (Android's `FileSessionStoreTest`; spec 4.1, 4.6).
struct DeviceSessionStoreTests {
  private let folder = Folder()
  private let vault = MemoryVault()
  private let alice = RemoteId.number(1), bob = RemoteId.number(2)
  private let here = "https://photos.test:443"
  private let secret = SessionSecret(
    endpoint: "https://photos.test/api", token: "t0ken", user: .init(name: "Alice", email: "alice@test.local"),
    origins: ["https://photos.test:443"], verified: ["https://photos.test:443"]
  )
  private var file: URL { folder.url.appendingPathComponent("state/session.json") }
  private var account: AccountKey { AccountKey(userId: alice, local: "local-a") }

  private func store(now: Double = 0) -> DeviceSessionStore {
    DeviceSessionStore(
      file: file, vault: vault, log: FileLog(folder: folder.url.appendingPathComponent("log"), redactor: Redactor()),
      now: { Date(timeIntervalSince1970: now) }
    )
  }

  @discardableResult
  private func active(_ generation: Int64 = 3) async throws -> StoredSession {
    let stored = StoredSession(.active(Session(account: account, generation: generation)), lastGeneration: generation, secret: secret)
    try await store().save(stored)
    return stored
  }

  private func restarted() async throws -> (SessionState, SessionEnd?) {
    let stored = try await store().load()
    #expect(stored.secret == nil)
    return (stored.state, stored.unfinished?.reason)
  }

  @Test func nothingStoredIsSignedOut() async throws { #expect(try await store().load() == StoredSession()) }

  @Test func aSessionComesBackAfterARestartAndItsSecretIsInNoFile() async throws {
    let stored = try await active()
    #expect(try await store().load() == stored)
    let files = FileManager.default.enumerator(at: folder.url, includingPropertiesForKeys: nil)?.compactMap { $0 as? URL } ?? []
    let text = files.compactMap { try? String(contentsOf: $0, encoding: .utf8) }.joined()
    #expect(text.contains("local-a"))
    for word in ["t0ken", "photos.test", "alice@test"] { #expect(!text.contains(word), "\(word)") }
  }

  @Test func anEndThatIsNotFinishedComesBackWithoutTheSecret() async throws {
    let ended = StoredSession(.signedOut, lastGeneration: 3, unfinished: UnfinishedEnd(account, .signedOut))
    try await active()
    try await store().save(ended)
    #expect(try await store().load() == ended)
    #expect(vault.names.isEmpty)
  }

  @Test func aTokenThatCannotBeReadEndsTheSessionAsA401DoesWithItsHooks() async throws {
    try await active()
    vault.fail(.failed(-25293))
    #expect(try await store().load() == StoredSession(.expired(account), lastGeneration: 3, unfinished: UnfinishedEnd(account, .expired)))
    let ended = Events()
    let sessions = try await SessionManager.restore(store(), hooks: [SessionEndHook { ended.add("\($0.local) \($1)") }]) { _ in }
    #expect(sessions.state.value == .expired(account) && ended.all == ["local-a expired"])
    vault.fail(nil)
    #expect(try await store().load().state == .expired(account), "and it stays ended")
    #expect(try await store().load().secret == nil)
  }

  @Test func aTokenThatWasTamperedWithIsNotRead() async throws {
    try await active()
    vault["session"] = Data((vault["session"] ?? Data()).dropLast())
    #expect(try await restarted() == (.expired(account), .expired))
  }

  @Test func aKeychainThatCannotBeWrittenFailsTheSaveAndKeepsWhatWasThere() async throws {
    var later = try await active()
    later.lastGeneration = 9
    let store = store(), next = later
    vault.fail(write: .failed(-1))
    await #expect(throws: VaultError.self) { try await store.save(next) }
    vault.fail(nil)
    #expect(try await store.load().lastGeneration == 3)
  }

  @Test func anUnreadableFileIsSignedOutWithAGenerationAboveEveryEarlierOne() async throws {
    try await active(40)
    try Data("{".utf8).write(to: file)
    #expect(try await store(now: 1_700_000_000).load() == StoredSession(lastGeneration: 1_700_000_000_000))
    #expect(vault.names.isEmpty, "and its token is gone")
  }

  private func found(_ user: RemoteId, _ server: String, _ before: String...) throws -> AccountKey? {
    try store().lookUp(user, server: server, before: before).account
  }

  @Test func theSameUserGetsTheSameAccountAgainAfterSigningOutAnotherUserAnother() async throws {
    let first = store().newAccount(alice)
    #expect(try found(alice, here) == nil, "not before it is linked")
    try store().link(first, here)
    try await active()
    try await store().save(StoredSession(lastGeneration: 3))
    #expect(try found(alice, here) == first)
    #expect(try found(bob, here) == nil)
    #expect(try store().lookUp(bob, server: here, before: []).last == nil, "nor does bob have had one")
    #expect(store().newAccount(bob).local != first.local)
  }

  @Test func theSameUserAtAnUnknownAddressIsNobodyYetAndTheAccountTheyLastHadIsKnown() throws {
    let first = store().newAccount(alice), second = store().newAccount(alice)
    try store().link(first, here)
    try store().link(second, "https://elsewhere.test:443")
    #expect(try found(alice, "https://photos.test:8443") == nil, "another port is another server")
    #expect(try store().lookUp(alice, server: "https://new.test:443", before: []).last == second)
    try store().link(first, here)
    #expect(try store().lookUp(alice, server: "https://new.test:443", before: []).last == first)
    #expect(try store().lookUp(alice, server: nil, before: []).account == nil)
    #expect(try !String(contentsOf: file, encoding: .utf8).contains("photos.test"), "in clear")
  }

  @Test func anExactAddressDecidesBeforeWhatItWasWithoutHTTPSAndBelongsToOneAccount() throws {
    let x = store().newAccount(alice), y = store().newAccount(alice)
    try store().link(x, "http://x.test:80")
    try store().link(y, "https://y.test:443")
    #expect(try found(alice, "https://x.test:443", "http://x.test:80") == x, "by its past")
    try store().link(y, "https://x.test:443")
    for _ in 1...3 { #expect(try found(alice, "https://x.test:443", "http://x.test:80") == y, "stable") }
    try store().link(x, "https://x.test:443")
    #expect(try found(alice, "https://x.test:443") == x, "moved, not shared")
    #expect(try found(alice, "https://y.test:443") == y)
    try store().link(store().newAccount(bob), "https://x.test:443")
    #expect(try found(alice, "https://x.test:443") == x, "a new link of one user takes nothing of another's")
  }

  @Test func aSecretIsNeverTakenForAnotherSessions() async throws {
    try await active(3)
    let kept = vault["session"]
    var newer = secret
    newer.token = "newer"
    try await store().save(StoredSession(.active(Session(account: account, generation: 4)), lastGeneration: 4, secret: newer))
    vault["session"] = kept
    #expect(try await store().load().secret == nil)
    #expect(vault.names.isEmpty, "nor kept")
  }

  @Test(arguments: SessionEnd.allCases)
  func aProcessThatDiesAtAnyStepOfAnEndStillRestartsWithThatEnd(_ reason: SessionEnd) async throws {
    let expected: SessionState = reason == .expired ? .expired(account) : .signedOut
    let stored = try await active()
    try await store().save(StoredSession(expected, lastGeneration: 3, unfinished: UnfinishedEnd(account, reason)))
    #expect(try await restarted() == (expected, reason))
    #expect(vault.names.isEmpty, "no note is left")
    // Died before the state was written.
    try await store().save(stored)
    let state = try Data(contentsOf: file)
    try await store().destroySecret(reason)
    #expect(try Data(contentsOf: file) == state)
    #expect(!String(decoding: vault["session"] ?? Data(), as: UTF8.self).contains("t0ken"))
    #expect(try await restarted() == (expected, reason))
    // Died after it was written and before the note was removed.
    try await store().save(stored)
    try await store().destroySecret(reason)
    let note = vault["session"]
    try await store().save(StoredSession(expected, lastGeneration: 3, unfinished: UnfinishedEnd(account, reason)))
    vault["session"] = note
    #expect(try await restarted().0 == expected)
  }

  @Test func aMissingSecretIsSignedOutOneThatCannotBeReadIsLikeA401() async throws {
    try await active()
    vault["session"] = nil
    #expect(try await restarted() == (.signedOut, .signedOut))
    try await active()
    vault.fail(read: .failed(-1))
    #expect(try await restarted() == (.expired(account), .expired))
  }

  @Test func aDeviceThatWasNotUnlockedSaysNothingAboutTheSession() async throws {
    let stored = try await active()
    vault.fail(.locked)
    await #expect(throws: VaultError.locked) { try await store().load() }
    vault.fail(nil)
    #expect(try await store().load() == stored)
  }

  @Test func theNoteOfAnOldSessionEndsNoNewerOneAndGoesWithTheNextSave() async throws {
    try await active(3)
    try await store().destroySecret(.signedOut)
    let note = vault["session"]
    let newer = try await active(4)
    #expect(try await store().load() == newer)
    vault["session"] = note
    #expect(try await restarted() == (.expired(account), .expired), "an old note is no reason of the new session's")
  }

  @Test func aSessionThatExpiredCanBeSignedOutWhereNothingCanBeWritten() async throws {
    try await store().save(StoredSession(.expired(account), lastGeneration: 3))
    try await store().destroySecret(.signedOut)
    #expect(try await restarted() == (.signedOut, .signedOut))
  }

  @Test(arguments: [SessionEnd.signedOut, .expired])
  func theSecretCanBeDestroyedWhereNoFileCanBeWritten(_ reason: SessionEnd) async throws {
    try await active()
    let state: SessionState = reason == .expired ? .expired(account) : .signedOut
    let locked = file.deletingLastPathComponent()
    try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: locked.path)
    defer { try? FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: locked.path) }
    let store = store(), ended = StoredSession(state, lastGeneration: 3, unfinished: UnfinishedEnd(account, reason))
    await #expect(throws: (any Error).self) { try await store.save(ended) }
    #expect(!String(decoding: vault["session"] ?? Data(), as: UTF8.self).contains("t0ken"), "gone even so")
    #expect(try await restarted() == (state, reason))
  }

  @Test func aKeychainThatTakesNoNoteLosesTheSecretAllTheSame() async throws {
    try await active()
    vault.fail(write: .full)
    try await store().destroySecret(.signedOut)
    #expect(vault.names.isEmpty)
    #expect(try await restarted() == (.signedOut, .signedOut))
    vault.fail(nil)
    try await active()
    vault.fail(write: .full, delete: .failed(-1))
    await #expect(throws: VaultError.self) { try await store().destroySecret(.signedOut) }
  }

  @Test func aValueThatCannotBeReadCountsAsNotThere() throws {
    let problems = Shared<[String]>([])
    let value = SealedValue<[String]>(vault, "x") { error in problems.change { $0.append("\(error)") } }
    #expect(value.read() == nil)
    try value.write(["value"])
    #expect(value.read() == ["value"])
    vault.fail(.failed(-1))
    #expect(value.read() == nil)
    vault.fail(nil)
    vault["x"] = Data(#"{"secret":1}"#.utf8)
    #expect(value.read() == nil)
    #expect(problems.value.count == 2 && problems.value[1] == "unreadable x")
  }

  // The keychain outlives the app.

  @Test func aTokenOfAnInstallationThatIsGoneIsWipedAndOnlyThen() async throws {
    let marker = folder.url.appendingPathComponent("new/installed")
    vault["session"] = Data("old".utf8)
    vault["network"] = Data("old".utf8)
    try InstallMarker.check(marker, vault)
    #expect(vault.names.isEmpty)
    vault["session"] = Data("new".utf8)
    try InstallMarker.check(marker, vault)
    #expect(vault.names == ["session"])
  }

  @Test func whereTheOldTokenCannotBeWipedTheAppDoesNotStart() throws {
    final class Stuck: SecretVault {
      func read(_: String) throws -> Data? { nil }
      func write(_: String, _: Data) throws {}
      func delete(_: String) throws {}
      func wipe() throws { throw VaultError.locked }
    }
    let marker = folder.url.appendingPathComponent("installed")
    #expect(throws: VaultError.locked) { try InstallMarker.check(marker, Stuck()) }
    #expect(!FileManager.default.fileExists(atPath: marker.path), "and is asked again at the next start")
  }
}
