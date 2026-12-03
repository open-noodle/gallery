@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
import CoreModel
import Foundation
import Synchronization
import Testing

/// Photos deleted on the server that are still on this device (owner, 2026-12-03): which are offered, and that only those the
/// user chose go, after the system asked, and still as the server had them.
@Suite(.timeLimit(.minutes(2)))
struct DeletedOnServerTests {
  /// The system's question: answered yes (the photos go to Recently Deleted) or no.
  final class System: DeletedOnServerRemover {
    let phone: Phone
    let state = Mutex<(asked: [[DeviceKey]], declines: Bool)>(([], false))
    init(_ phone: Phone) { self.phone = phone }
    var asked: [[DeviceKey]] { state.withLock { $0.asked } }

    func remove(_ allowance: DeletedOnServerAllowance) async throws -> Set<DeviceKey> {
      let declines = state.withLock { state in
        state.asked.append(allowance.photos.sorted { $0.localIdentifier < $1.localIdentifier })
        return state.declines
      }
      if declines { throw CocoaError(.userCancelled) }
      for key in allowance.photos { phone.delete(key.localIdentifier) }
      return Set(allowance.photos)
    }
  }

  private func key(_ app: App, _ name: String) throws -> DeviceKey {
    try #require(app.phone.state.withLock { $0.photos.values.first { $0.name == name } }.map { DeviceKey($0.id) })
  }

  private func offered(_ app: App) async throws -> [String: Bool] {
    Dictionary(try await app.engine.deletedOnServer().map { ($0.name, $0.isInTrash) }) { a, _ in a }
  }

  /// As a sync's `AssetDeleteV1` does, after the server deleted it for good.
  private func deletedForGood(_ app: App, _ cloud: Cloud, _ asset: Cloud.Asset) async throws {
    cloud.delete(asset.id)
    try await app.db.write { try $0.deleteAssets([asset.id], gone: true) }
  }

  @Test func onlyWhatTheServerHadAndKeepsNoMoreIsOffered() async throws {
    let names = ["trashed.HEIC", "gone.HEIC", "never.HEIC", "kept.HEIC", "archived.HEIC", "locked.HEIC", "removed.HEIC", "other.HEIC"]
    try await app(names, isOn: false) { app, cloud async throws in
      cloud.store("anna", bytes("trashed.HEIC")) { $0.isTrashed = true }
      let gone = cloud.store("anna", bytes("gone.HEIC"))
      cloud.store("anna", bytes("kept.HEIC"))
      cloud.store("anna", bytes("archived.HEIC")) { $0.visibility = "archive" }
      cloud.store("anna", bytes("locked.HEIC")) { $0.visibility = "locked" }
      let removed = cloud.store("anna", bytes("removed.HEIC"))
      // Someone else's photo with these bytes, in their trash: never the user's to delete.
      cloud.store("ben", bytes("other.HEIC")) { $0.isTrashed = true }
      #expect(await app.sync.sync())
      #expect(try await offered(app) == ["trashed.HEIC": true])
      try await deletedForGood(app, cloud, gone)
      // Taken out without being deleted: a partner's or a library's photo that went, which says nothing of the user's.
      cloud.delete(removed.id)
      try await app.db.write { try $0.deleteAssets([removed.id]) }
      #expect(await app.sync.sync())
      #expect(try await offered(app) == ["trashed.HEIC": true, "gone.HEIC": false])
      #expect(try await app.totals().deletedOnServer == 2)
      // Nothing deleted, nothing uploaded, nothing asked: the offer is all.
      #expect(cloud.uploads.isEmpty && app.phone.visible().count == names.count)
    }
  }

  @Test func whatTheServerHasAgainOrWhatIsOnItsWayThereIsNotOffered() async throws {
    try await app(["trashed.HEIC", "gone.HEIC"]) { app, cloud async throws in
      let trashed = cloud.store("anna", bytes("trashed.HEIC")) { $0.isTrashed = true }
      let gone = cloud.store("anna", bytes("gone.HEIC"))
      #expect(await app.sync.sync())
      try await deletedForGood(app, cloud, gone)
      #expect(try await offered(app) == ["trashed.HEIC": true, "gone.HEIC": false])
      // Restored on the web.
      cloud.edit(trashed.id) { $0.isTrashed = false }
      #expect(await app.sync.sync())
      #expect(try await offered(app) == ["gone.HEIC": false])
      // The user asks for it to be uploaded: on its way, and once the server took it, before any sync says so, the journal
      // knows.
      app.sync.isBroken.value = true
      _ = try await app.engine.upload([try #require(AssetRef(row: RowKey(low: 0), device: try key(app, "gone.HEIC")))])
      #expect(try await offered(app).isEmpty)
      try await app.run()
      #expect(cloud.uploads == ["gone.HEIC"])
      #expect(try await offered(app).isEmpty)
      app.sync.isBroken.value = false
      #expect(await app.sync.sync())
      #expect(try await offered(app).isEmpty)
    }
  }

  /// Deleted on the web on purpose: backup does not bring it back before the user answers, nor counts it as waiting.
  @Test func oneDeletedForGoodIsNotUploadedAgainWhileItIsOffered() async throws {
    try await app(["gone.HEIC", "new.HEIC"]) { app, cloud async throws in
      let gone = cloud.store("anna", bytes("gone.HEIC"))
      #expect(await app.sync.sync())
      try await deletedForGood(app, cloud, gone)
      for _ in 0..<3 {
        #expect(await app.sync.sync())
        try await app.run()
      }
      #expect(cloud.uploads == ["new.HEIC"])
      #expect(try await offered(app) == ["gone.HEIC": false])
      let totals = try await app.totals()
      #expect((totals.waiting, totals.heldForAnswer, totals.deletedOnServer, totals.keptOff, totals.backedUp) == (0, 1, 1, 0, 1))
      #expect(try await app.standings().isEmpty, "in no group")
      // Kept: off the server for good, and still not uploaded.
      try await app.engine.keepOff([try key(app, "gone.HEIC")])
      try await app.run()
      #expect(cloud.uploads == ["new.HEIC"])
      #expect(try await app.standings() == ["gone.HEIC": .keptOff])
      #expect(try await app.totals().heldForAnswer == 0)
    }
  }

  @Test func aPhotoEditedOnTheDeviceSinceIsNotOffered() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      cloud.store("anna", bytes("a.HEIC")) { $0.isTrashed = true }
      app.phone.edit(try key(app, "a.HEIC").localIdentifier, "the edit")
      try await app.scan()
      #expect(await app.sync.sync())
      #expect(try await offered(app).isEmpty)
    }
  }

  @Test func onlyTheChosenGoAndOnlyAfterTheSystemsQuestion() async throws {
    try await app(["a.HEIC", "b.HEIC", "c.HEIC"], isOn: false) { app, cloud async throws in
      for name in ["a.HEIC", "b.HEIC", "c.HEIC"] { cloud.store("anna", bytes(name)) { $0.isTrashed = true } }
      #expect(await app.sync.sync())
      let system = System(app.phone), removal = DeletedOnServerCopies(app.phone, app.phone, remover: system)
      let all = try await app.engine.deletedOnServer()
      #expect(all.count == 3)
      // Nothing happens before the user asks.
      #expect(system.asked.isEmpty)
      let a = try key(app, "a.HEIC"), b = try key(app, "b.HEIC")
      // The user says no to the system.
      system.state.withLock { $0.declines = true }
      let declined = await removal.remove(all.filter { $0.device == a })
      #expect(declined.declined && declined.deleted.isEmpty && system.asked == [[a]])
      #expect(app.phone.visible().count == 3)
      // And yes: exactly the chosen ones go.
      system.state.withLock { $0.declines = false }
      let done = await removal.remove(all.filter { [a, b].contains($0.device) })
      #expect(done.deleted == [a, b] && done.kept.isEmpty && !done.declined)
      #expect(system.asked.last == [a, b].sorted { $0.localIdentifier < $1.localIdentifier })
      #expect(app.phone.visible().map(\.name) == ["c.HEIC"])
      try await app.scan()
      #expect(try await offered(app) == ["c.HEIC": true])
    }
  }

  @Test func theCheckBeforeTheQuestionRefusesAPhotoThatChangedSinceItWasOffered() async throws {
    try await app(["edited.HEIC", "gone.HEIC", "cloud.HEIC", "same.HEIC"], isOn: false) { app, cloud async throws in
      for name in ["edited.HEIC", "gone.HEIC", "cloud.HEIC", "same.HEIC"] { cloud.store("anna", bytes(name)) { $0.isTrashed = true } }
      #expect(await app.sync.sync())
      let offer = try await app.engine.deletedOnServer()
      #expect(offer.count == 4)
      let edited = try key(app, "edited.HEIC"), gone = try key(app, "gone.HEIC"), inCloud = try key(app, "cloud.HEIC")
      let same = try key(app, "same.HEIC")
      // Edited, deleted and offloaded to iCloud after the list was read; the index has not looked yet.
      app.phone.edit(edited.localIdentifier, "the edit")
      app.phone.purge(gone.localIdentifier)
      app.phone.offload(inCloud.localIdentifier)
      let system = System(app.phone)
      let done = await DeletedOnServerCopies(app.phone, app.phone, remover: system).remove(offer)
      // Only in iCloud, at the version its own bytes were read at: as the server had it.
      #expect(done.deleted == [same, inCloud])
      #expect(done.kept == [edited: .differs, gone: .gone])
      #expect(system.asked.count == 1 && Set(system.asked[0]) == [same, inCloud])
    }
  }

  @Test func keepingIsForGoodAndCanBeUndoneFromTheKeptOffGroup() async throws {
    try await app(["a.HEIC", "b.HEIC"]) { app, cloud async throws in
      let own = cloud.store("anna", bytes("a.HEIC")) { $0.isTrashed = true }
      cloud.store("anna", bytes("b.HEIC"))
      #expect(await app.sync.sync())
      #expect(try await offered(app) == ["a.HEIC": true])
      let a = try key(app, "a.HEIC")
      try await app.engine.keepOff([a])
      #expect(try await offered(app).isEmpty)
      #expect(try await app.totals().deletedOnServer == 0)
      #expect(try await app.standings() == ["a.HEIC": .keptOff])
      // The server's trash is emptied: still neither uploaded nor offered.
      try await deletedForGood(app, cloud, own)
      for _ in 0..<3 {
        #expect(await app.sync.sync())
        try await app.run()
      }
      #expect(cloud.uploads.isEmpty)
      #expect(try await offered(app).isEmpty)
      #expect(try await app.standings() == ["a.HEIC": .keptOff])
      // Undone from "Kept off the server": that answers the offer too, and it is uploaded.
      try await app.engine.allowAgain([a])
      #expect(try await app.standings() == ["a.HEIC": .waiting])
      #expect(try await offered(app).isEmpty)
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(await app.sync.sync())
      #expect(try await offered(app).isEmpty)
    }
  }

  @Test func whatTheServerDeletedIsForgottenWithTheAccount() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      let gone = cloud.store("anna", bytes("a.HEIC"))
      #expect(await app.sync.sync())
      try await deletedForGood(app, cloud, gone)
      #expect(try await offered(app) == ["a.HEIC": false])
      try await app.db.write { try $0.wipeRemote() }
      #expect(try await app.db.read { try $0.long("SELECT count(*) FROM remote_asset_gone") } == 0)
    }
  }
}
