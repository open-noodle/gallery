@testable import CoreAPI
@testable import CoreBackup
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// Uploads that were stopped when the server already had the photo and nobody had heard of it.
@Suite(.timeLimit(.minutes(2)))
struct InterruptedTests {
  /// The answer to the photo with these bytes in its form is held back until `goOn`, and `there` opens when it is stored.
  private func hold(_ cloud: Cloud, _ name: String, _ there: Latch, _ goOn: Latch) {
    cloud.after.value = { request, reply in
      guard request.path == "/api/assets", request.text.contains("filename=\"\(name)\"") else { return reply }
      there.open()
      await goOn.wait(20)
      return reply
    }
  }

  /// As the system does it when the time in the background is over, or the user leaves.
  @Test func whatIsToBeDoneAfterAnUploadIsDoneWhenItWasStoppedOnTheWayAndTheProcessEnds() async throws {
    let cloud = try await Cloud(), install = Install()
    try await stoppedEdit(install, cloud)
    let app = try await App(install, cloud)
    #expect(try await app.attempts().map(\.phase) == [.checking])
    try await app.run()
    #expect(cloud.uploads.count == 2 && isStacked(cloud))
    #expect(try await app.attempts().isEmpty)
    await app.close()
    cloud.stop()
  }

  /// The photo is edited after it was uploaded, and the edit is on its way when the run is stopped.
  private func stoppedEdit(_ install: Install, _ cloud: Cloud) async throws {
    let app = try await App(install, cloud)
    try await app.signIn()
    app.phone.add("photo.HEIC", content: "original")
    try await app.scan()
    try await app.choose()
    try await app.run()
    app.phone.edit(app.phone.visible()[0].id, "edited")
    try await app.scan()
    let there = Latch(), goOn = Latch()
    hold(cloud, "photo.HEIC", there, goOn)
    let running = Task { [engine = app.engine] in _ = try await engine.run(.background, RunBudget()) }
    await there.wait()
    running.cancel()
    _ = await running.result
    await app.close()
    cloud.after.value = { $1 }
    goOn.open()
  }

  private func isStacked(_ cloud: Cloud) -> Bool {
    func asset(_ text: String) -> Cloud.Asset? { cloud.of("anna").first { $0.sha1 == sha1(Data(text.utf8)) } }
    return asset("edited")?.stack != nil && asset("edited")?.stack == asset("original")?.stack
  }

  /// The sync ends after it was looked for what arrived, and before what nobody needs any more is forgotten.
  @Test func whatASyncBringsWhileTheJournalIsTidiedIsNotForgotten() async throws {
    let cloud = try await Cloud(), install = Install()
    try await stoppedEdit(install, cloud)
    let asked = Shared(0)
    let app = try await App(install, cloud, facts: { facts in
      LateFacts(facts) { sha1s, found in
        guard sha1s == [sha1(Data("edited".utf8))] else { return found }
        asked.change { $0 += 1 }
        return asked.value == 1 ? [SyncedCopy(copy: .none, id: nil, video: nil)] : found
      }
    })
    try await app.run()
    #expect(asked.value > 1)
    try await app.run()
    #expect(isStacked(cloud))
    #expect(try await app.attempts().isEmpty)
    await app.close()
    cloud.stop()
  }

  /// Everything looks missing while a sync begins anew.
  @Test(arguments: [true, false])
  func aStackIsNotGivenUpForWhatWasReadWhileASyncBeganAnew(_ isEnded: Bool) async throws {
    let cloud = try await Cloud(), install = Install()
    try await stoppedEdit(install, cloud)
    let sync = Shared<FakeSync?>(nil), asked = Shared(0)
    let app = try await App(install, cloud, facts: { facts in
      LateFacts(facts) { sha1s, found in
        guard sha1s.count == 2, asked.value == 0 else { return found }
        asked.value = 1
        sync.value?.status.update { $0.completedAt = isEnded ? ($0.completedAt ?? 0) + 1 : nil }
        return sha1s.map { _ in SyncedCopy(copy: .none, id: nil, video: nil) }
      }
    })
    sync.value = app.sync
    try await app.run()
    #expect(asked.value == 1)
    try await app.run()
    #expect(isStacked(cloud))
    #expect(try await app.journal.followups(app.account).isEmpty)
    await app.close()
    cloud.stop()
  }

  /// The row is there by its id, and was not yet by its bytes.
  @Test func aSyncThatEndsWhileItIsSettledMakesNoDuplicateOfThePhoto() async throws {
    let cloud = try await Cloud(), asked = Shared(0), sync = Shared<FakeSync?>(nil)
    let app = try await App(Install(), cloud, facts: { facts in
      LateFacts(facts) { sha1s, found in
        guard found.contains(where: { $0.id != nil }), asked.value == 0 else { return found }
        asked.value = 1
        sync.value?.status.update { $0.completedAt = ($0.completedAt ?? 0) + 1 }
        return sha1s.map { _ in SyncedCopy(copy: .none, id: nil, video: nil) }
      }
    })
    sync.value = app.sync
    try await app.signIn()
    app.phone.add("a.HEIC")
    try await app.scan()
    try await app.choose()
    let seen = Shared<[Relation]>([])
    app.onStep.value = { step in
      guard step == "journal resolve: after" else { return }
      let found = (try? await app.journal.accepted(app.account)) ?? []
      seen.change { $0 += found.map(\.relation) }
    }
    try await app.run()
    #expect(asked.value == 1 && !seen.value.contains(.other))
    try await app.run()
    #expect(try await app.totals().backedUp == 1)
    await app.close()
    cloud.stop()
  }

  /// The check of a photo that was just fetched from iCloud fails while another one is on its way.
  @Test func aCheckThatFailsDoesNotStopWhatIsOnItsWay() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    try await app(limits: limits) { app, cloud async throws in
      app.phone.add("a.HEIC", content: "here")
      app.phone.offload(app.phone.add("b.HEIC", content: "in iCloud"))
      try await app.scan()
      let there = Latch(), goOn = Latch(), far = app.sha1("in iCloud"), failed = Shared(0)
      hold(cloud, "a.HEIC", there, goOn)
      cloud.before.value = { request in
        guard request.path == "/api/assets/bulk-upload-check", request.text.contains(far), failed.value == 0 else { return nil }
        failed.value = 1
        await there.wait()
        Task {
          try? await Task.sleep(for: .milliseconds(200))
          goOn.open()
        }
        return Reply(hangsUp: true)
      }
      let result = try await app.run()
      #expect(failed.value == 1)
      #expect(result.stop == .done && result.uploaded == 2, "\(result)")
      #expect(cloud.uploads == ["a.HEIC", "b.HEIC"])
    }
  }

  /// Found in the Android app (a transfer under load ended with its photo still waiting): the network went while the plan was
  /// read, and the run said that nothing was left instead of what was in the way.
  @Test func whatComesInTheWayWhileThePlanIsReadStopsTheRunAndIsNotTakenForNothingToDo() async throws {
    let cloud = try await Cloud(), install = Install()
    let going = Shared(false)
    let app = try await App(install, cloud, facts: { [network = install.network] facts in
      // After the run has looked whether anything is in the way, before it looks at each photo.
      LateFacts(facts, read: { if going.value { network.set(DeviceNetwork(isConnected: false)) } }, answer: { $1 })
    })
    try await app.signIn()
    app.phone.add("a.HEIC")
    try await app.scan()
    try await app.choose()
    _ = await app.sync.sync()
    going.value = true
    let result = try await app.run()
    #expect(result.stop == .blocked(.offline) && result.uploaded == 0, "\(result)")
    going.value = false
    install.network.set(DeviceNetwork())
    #expect(try await app.run().uploaded == 1)
    #expect(cloud.uploads == ["a.HEIC"])
    await app.close()
    cloud.stop()
  }

  /// Found in the Android app (its FaultTest, seed 1451): a send that a death cut short left its try behind, and the server
  /// answered for its bytes through another file by keeping another photo instead. The plan passed over the file from then on,
  /// as it does over all whose bytes are answered for, and no sync brings those bytes, so its try stayed for good.
  @Test func aSendThatADeathCutShortIsOverOnceAnotherFileWithItsBytesIsAnsweredForByAPhotoTheServerKeepsInstead() async throws {
    let cloud = try await Cloud(), install = Install()
    var app = try await App(install, cloud)
    try await app.signIn()
    app.phone.add("first.HEIC", content: "same")
    try await app.scan()
    try await app.choose()
    let died = Latch()
    app.onStep.value = { step in
      guard step == "upload photo: before" else { return }
      died.open()
      await forever()
    }
    let engine = app.engine
    Task.detached { _ = try? await engine.run(.front, RunBudget()) }
    await died.wait(20)
    app.wire.endAll()
    await app.journal.close()
    await app.db.close()
    #expect(cloud.uploads.isEmpty)
    // Another app sent the same bytes meanwhile, and the server keeps another photo in their place.
    let kept = cloud.store("anna", "kept")
    cloud.resolve(kept: kept.id, gone: cloud.store("anna", "same"))
    app = try await App(install, cloud)
    #expect(try await app.attempts().count == 1, "the death left its try")
    app.phone.add("newer.HEIC", content: "same")
    try await app.scan()
    _ = await app.sync.sync()
    let result = try await app.run()
    #expect(result.stop == .done && result.uploaded == 0, "\(result)")
    #expect(cloud.uploads.isEmpty)
    #expect(try await app.attempts().isEmpty)
    #expect(try await app.journal.accepted(app.account).map(\.relation) == [.other])
    #expect(try await app.standings() == ["first.HEIC": .keptAsDuplicate, "newer.HEIC": .keptAsDuplicate])
    await app.close()
    cloud.stop()
  }
}

/// What the core answers about copies, through somebody else.
final class LateFacts: BackupFacts {
  private let facts: any BackupFacts
  private let answer: @Sendable ([Data], [SyncedCopy]) async -> [SyncedCopy]
  /// After each page of the plan is read.
  private let read: @Sendable () async -> Void

  init(
    _ facts: any BackupFacts, read: @escaping @Sendable () async -> Void = {},
    answer: @escaping @Sendable ([Data], [SyncedCopy]) async -> [SyncedCopy]
  ) {
    self.facts = facts
    self.read = read
    self.answer = answer
  }

  func changes() -> AsyncThrowingStream<Void, any Error> { facts.changes() }
  func work(_ session: Session, _ part: BackupPart, after: BackupCursor?, limit: Int) async throws -> BackupWork {
    let work = try await facts.work(session, part, after: after, limit: limit)
    await read()
    return work
  }
  func left(_ session: Session, after: BackupCursor?, limit: Int) async throws -> BackupWork {
    try await facts.left(session, after: after, limit: limit)
  }
  func counts(_ session: Session, sha1s: [Data], keys: [DeviceKey]) async throws -> (
    counts: BackupCounts, bySha1: [WaitingCounts], byKey: [Bool]
  )? { try await facts.counts(session, sha1s: sha1s, keys: keys) }
  func isWork(_ session: Session, _ key: DeviceKey) async throws -> Bool { try await facts.isWork(session, key) }
  func find(_ key: DeviceKey) async throws -> BackupItem? { try await facts.find(key) }
  func copies(_ session: Session, _ sha1s: [Data]) async throws -> [SyncedCopy] {
    await answer(sha1s, try await facts.copies(session, sha1s))
  }
  func assets(_ session: Session, _ ids: [RemoteId]) async throws -> [SyncedAsset?] { try await facts.assets(session, ids) }
  func selected(_ session: Session, after: BackupCursor?, limit: Int) async throws -> [SelectedPhoto] {
    try await facts.selected(session, after: after, limit: limit)
  }
  func selected(_ session: Session, keys: [DeviceKey]) async throws -> [SelectedPhoto?] {
    try await facts.selected(session, keys: keys)
  }
  func hasSelection(_ account: AccountKey) async throws -> Bool { try await facts.hasSelection(account) }
  func albums(_ account: AccountKey, of keys: [DeviceKey]) async throws -> [[String]] { try await facts.albums(account, of: keys) }
  func burst(_ session: Session, of key: DeviceKey) async throws -> [BurstFrame]? { try await facts.burst(session, of: key) }
  func linkedAlbums(_ session: Session, of keys: [DeviceKey]) async throws -> [[RemoteId]]? {
    try await facts.linkedAlbums(session, of: keys)
  }
  func unlinkAlbum(_ session: Session, _ album: RemoteId) async throws { try await facts.unlinkAlbum(session, album) }
  func acceptTypes(_ account: AccountKey, _ extensions: Set<String>?) async throws {
    try await facts.acceptTypes(account, extensions)
  }
  func deletedOnServer(_ session: Session) async throws -> [DeletedOnServer]? { try await facts.deletedOnServer(session) }
}
