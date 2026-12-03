@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// "Don't upload again": a photo deleted on the server that the user keeps off it, until they allow it again.
@Suite(.timeLimit(.minutes(2)))
struct KeptOffTests {
  private func device(_ app: App, _ name: String) async throws -> DeviceKey {
    try #require(try await app.engine.notBackedUp(after: nil, limit: 100).photos.first { $0.name == name }).device
  }

  @Test func whatIsKeptOffIsNotUploadedOnceTheTrashIsEmptiedAlsoAfterARestartUntilItIsAllowedAgain() async throws {
    let cloud = try await Cloud(), install = Install()
    var app = try await App(install, cloud)
    do {
      try await app.signIn()
      install.phone.add("a.HEIC")
      install.phone.add("b.HEIC")
      try await app.scan()
      try await app.choose()
      let own = cloud.store("anna", bytes("a.HEIC")) { $0.isTrashed = true }
      _ = await app.sync.sync()
      try await app.run()
      #expect(cloud.uploads == ["b.HEIC"])
      #expect(try await app.standings() == ["a.HEIC": .inServerTrash])
      let a = try await device(app, "a.HEIC")
      try await app.engine.keepOff([a])
      #expect(try await app.standings() == ["a.HEIC": .keptOff])
      var totals = try await app.totals()
      #expect((totals.keptOff, totals.inServerTrash, totals.waiting, totals.backedUp, totals.total) == (1, 0, 0, 1, 2))

      // The process starts again, and the server's trash is emptied.
      await app.close()
      app = try await App(install, cloud)
      cloud.delete(own.id)
      cloud.forget()
      for _ in 0..<3 {
        _ = await app.sync.sync()
        try await app.run()
      }
      #expect(cloud.uploads.isEmpty, "deleted for good, and still not uploaded")
      #expect(try await app.standings() == ["a.HEIC": .keptOff])
      totals = try await app.totals()
      #expect((totals.keptOff, totals.inServerTrash, totals.waiting, totals.ready) == (1, 0, 0, 0))

      try await app.engine.allowAgain([a])
      #expect(try await app.standings() == ["a.HEIC": .waiting])
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"])
      _ = await app.sync.sync()
      totals = try await app.totals()
      #expect((totals.keptOff, totals.backedUp) == (0, 2))
    } catch {
      await app.close()
      cloud.stop()
      throw error
    }
    await app.close()
    cloud.stop()
  }

  @Test func aDuplicateKeptInsteadThatIsDeletedForGoodIsNotUploadedWhenKeptOff() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let kept = cloud.store("anna", "kept")
      cloud.resolve(kept: kept.id, gone: cloud.store("anna", bytes("a.HEIC")))
      try await app.run()
      cloud.edit(kept.id) { $0.isTrashed = true }
      _ = await app.sync.sync()
      try await app.run()
      #expect(try await app.standings() == ["a.HEIC": .inServerTrash])
      try await app.engine.keepOff([try await device(app, "a.HEIC")])
      #expect(try await app.standings() == ["a.HEIC": .keptOff])
      #expect(try await app.totals().inServerTrash == 0)
      cloud.delete(kept.id)
      for _ in 0..<3 {
        _ = await app.sync.sync()
        try await app.run()
      }
      #expect(cloud.uploads.isEmpty)
      #expect(try await app.standings() == ["a.HEIC": .keptOff])
    }
  }

  @Test func aChoiceNeverHidesWhatTheServerHas() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let own = cloud.store("anna", bytes("a.HEIC")) { $0.isTrashed = true }
      _ = await app.sync.sync()
      try await app.engine.keepOff([try await device(app, "a.HEIC")])
      // Restored on the web.
      cloud.edit(own.id) { $0.isTrashed = false }
      _ = await app.sync.sync()
      #expect(try await app.standings().isEmpty)
      let totals = try await app.totals()
      #expect((totals.keptOff, totals.backedUp) == (0, 1))
    }
  }
}
