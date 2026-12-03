@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
@testable import CoreSync
import Foundation
import Testing

/// Device albums to server albums (32), as Flutter's `SyncLinkedAlbumService`: an album of the same name for every selected device
/// album, the user's own reused, uploads put into it afterwards, "Organize now" for what was there before. Nothing is ever deleted
/// or taken out of an album (`app` fails on any DELETE).
@Suite(.timeLimit(.minutes(3)))
struct AlbumSyncTests {
  private func links(_ app: App) async throws -> [String: RemoteId] {
    try await app.db.read { sql in
      Dictionary(uniqueKeysWithValues: try sql.query("SELECT album_id, remote_album_id FROM device_album_link") { ($0.text(0), $0.id(1)) })
    }
  }

  private func done(_ outcome: AlbumSyncOutcome, sourceLocation: SourceLocation = #_sourceLocation) -> AlbumSyncResult? {
    guard case let .done(result) = outcome else {
      Issue.record("\(outcome)", sourceLocation: sourceLocation)
      return nil
    }
    return result
  }

  private func id(_ app: App, _ name: String) throws -> String { try #require(app.phone.visible().first { $0.name == name }).id }

  private func made(_ cloud: Cloud) -> [String] { cloud.events.compactMap { if case let .albumMade(name) = $0 { name } else { nil } } }

  private func sorted(_ contents: [String: [String]]) -> [String: [String]] { contents.mapValues { $0.sorted() } }

  // 32.1: the albums

  @Test func eachSelectedDeviceAlbumGetsTheNewestOfTheUsersOwnAlbumsOfItsNameOrANewOne() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let a = try id(app, "a.HEIC")
      let trip = app.phone.album("Trip", [a]), pets = app.phone.album("Pets", [a]), work = app.phone.album("Work", [a])
      cloud.album("anna", "Trip")
      let newer = cloud.album("anna", "Trip")
      // Someone else's album of that name is not the user's.
      cloud.album("ben", "Pets")
      try await app.scan()
      try await app.choose(albums: [Phone.recents: .none, trip: .selected, pets: .selected, work: .none], syncAlbums: true)
      #expect(done(await app.albums.link()) == AlbumSyncResult(created: 1, linked: 1))
      let pet = try #require(cloud.albums(of: "anna").first { $0.name == "Pets" })
      #expect(try await links(app) == [trip: newer.id, pets: pet.id])
      #expect(made(cloud) == ["Pets"])
      // Linked is linked: nothing is made twice, nothing asked of photos.
      #expect(done(await app.albums.link()) == AlbumSyncResult())
      #expect(made(cloud) == ["Pets"] && cloud.albums(of: "anna").count == 3)
      #expect(!cloud.events.contains { if case .addedToAlbum = $0 { true } else { false } })
    }
  }

  /// The switch, the album choice and "Organize now" may all ask at once.
  @Test func passesAtOnceMakeOneAlbumOfAName() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let trip = app.phone.album("Trip", [try id(app, "a.HEIC")])
      try await app.scan()
      try await app.choose(albums: [Phone.recents: .none, trip: .selected], syncAlbums: true)
      async let one = app.albums.link()
      async let two = app.albums.link()
      async let three = app.albums.link()
      _ = await (one, two, three)
      #expect(made(cloud) == ["Trip"])
    }
  }

  @Test func recentsIsAnAlbumLikeAnyOtherAsInFlutter() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.choose(syncAlbums: true)
      #expect(done(await app.albums.link()) == AlbumSyncResult(created: 1))
      #expect(made(cloud) == ["Recents"])
    }
  }

  // 32.2: Organize now

  @Test func organizePutsWhatIsBackedUpIntoItsAlbumOnceButNotWhatIsInTheTrashOrLocked() async throws {
    try await app(["a.HEIC", "b.HEIC", "c.HEIC", "d.HEIC"]) { app, cloud async throws in
      try await app.run()
      let names = ["a.HEIC", "b.HEIC", "c.HEIC", "d.HEIC"]
      let trip = app.phone.album("Trip", try names.map { try id(app, $0) })
      try await app.scan()
      try await app.choose(albums: [Phone.recents: .none, trip: .selected], syncAlbums: true)
      cloud.edit(try #require(cloud.named("c.HEIC")).id) { $0.isTrashed = true }
      cloud.edit(try #require(cloud.named("d.HEIC")).id) { $0.visibility = "locked" }
      _ = await app.sync.sync()
      #expect(done(await app.albums.organize()) == AlbumSyncResult(created: 1, added: 2))
      #expect(sorted(cloud.albumContents("anna")) == ["Trip": ["a.HEIC", "b.HEIC"]])
      _ = await app.sync.sync()
      cloud.forget()
      #expect(done(await app.albums.organize()) == AlbumSyncResult())
      #expect(cloud.events.isEmpty, "nothing was missing, so nothing was asked: \(cloud.events)")
    }
  }

  @Test func organizeWaitsForACompleteSync() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.choose(syncAlbums: true)
      guard case .notPossible(.checking) = await app.albums.organize() else { Issue.record("not refused"); return }
      #expect(cloud.events.isEmpty)
    }
  }

  @Test func signedOutNothingIsAsked() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.choose(syncAlbums: true)
      try await app.sessions.signOut()
      guard case .notPossible(.signedOut) = await app.albums.link() else { Issue.record("not refused"); return }
      #expect(cloud.albums(of: "anna").isEmpty)
    }
  }

  // 32.3: uploads

  @Test func anUploadGoesIntoTheAlbumsOfEveryDeviceAlbumItIsIn() async throws {
    try await app { app, cloud async throws in
      let a = app.phone.add("a.HEIC"), b = app.phone.add("b.HEIC")
      app.phone.add("c.HEIC")
      let trip = app.phone.album("Trip", [a, b]), best = app.phone.album("Best", [b])
      try await app.scan()
      try await app.choose(albums: [Phone.recents: .selected, trip: .selected, best: .selected], syncAlbums: true)
      _ = try #require(done(await app.albums.link()))
      try await app.run()
      #expect(
        sorted(cloud.albumContents("anna"))
          == ["Recents": ["a.HEIC", "b.HEIC", "c.HEIC"], "Trip": ["a.HEIC", "b.HEIC"], "Best": ["b.HEIC"]])
      #expect(try await app.journal.followups(app.account).isEmpty)
    }
  }

  @Test func photosGoIntoAlbumsTenAtATimeAndTheRestAtTheEnd() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    try await app(limits: limits) { app, cloud async throws in
      let photos = (0..<12).map { app.phone.add("\($0).HEIC") }
      let trip = app.phone.album("Trip", photos)
      try await app.scan()
      try await app.choose(albums: [Phone.recents: .none, trip: .selected], syncAlbums: true)
      _ = try #require(done(await app.albums.link()))
      _ = await app.sync.sync()
      try await app.run()
      let asked = cloud.events.compactMap { if case let .addedToAlbum(_, _, asked) = $0 { asked } else { nil } }
      #expect(asked == [Settler.albumBatch, 12 - Settler.albumBatch], "\(asked)")
      #expect(cloud.albumContents("anna")["Trip"]?.count == 12)
    }
  }

  @Test func offNothingGoesIntoAlbumsAndTurningItOffDropsWhatWaited() async throws {
    try await app { app, cloud async throws in
      let a = app.phone.add("a.HEIC")
      let trip = app.phone.album("Trip", [a])
      try await app.scan()
      try await app.choose(albums: [Phone.recents: .none, trip: .selected], syncAlbums: true)
      _ = try #require(done(await app.albums.link()))
      // Accepted while on, so it waits; then the user turns it off.
      let key = DeviceKey(a), sha1 = CoreBackupTests.sha1(Data(bytes("a.HEIC").utf8))
      try await app.journal.accept(
        app.account,
        Accepted(sha1: sha1, id: .number(999), relation: .same, isTrashed: false, acceptedAt: 1, syncedAt: nil, absentAt: nil),
        [], [.albums(key)])
      #expect(try await app.journal.followups(app.account).count == 1)
      try await app.engine.choose(app.account, BackupSettings(isOn: true, syncAlbums: false))
      #expect(try await app.journal.followups(app.account).isEmpty)
      try await app.run()
      #expect(cloud.albumContents("anna") == ["Trip": []])
      #expect(!cloud.server.requests.contains { $0.path.hasSuffix("/assets") && $0.method == "PUT" })
    }
  }

  @Test func whatIsInTheTrashByTheTimeItsTurnComesGoesIntoNoAlbum() async throws {
    try await app { app, cloud async throws in
      let a = app.phone.add("a.HEIC")
      let trip = app.phone.album("Trip", [a])
      try await app.scan()
      try await app.choose(albums: [Phone.recents: .none, trip: .selected], syncAlbums: true)
      _ = try #require(done(await app.albums.link()))
      // Trashed on the web before the follow-up ran.
      app.onStep.value = { [cloud] step in
        if step == "journal accept: after", let id = cloud.named("a.HEIC")?.id { cloud.edit(id) { $0.isTrashed = true } }
      }
      try await app.run()
      #expect(cloud.albumContents("anna") == ["Trip": []])
      #expect(try await app.journal.followups(app.account).isEmpty)
    }
  }

  // A deleted one unlinks

  @Test func aDeviceAlbumDeletedOnThePhoneUnlinksAndItsServerAlbumStays() async throws {
    try await app { app, cloud async throws in
      let a = app.phone.add("a.HEIC")
      let trip = app.phone.album("Trip", [a]), best = app.phone.album("Best", [a])
      try await app.scan()
      try await app.choose(albums: [Phone.recents: .none, trip: .selected, best: .selected], syncAlbums: true)
      _ = try #require(done(await app.albums.link()))
      try await app.run()
      app.phone.deleteAlbum(trip)
      let b = app.phone.add("b.HEIC")
      app.phone.members(best) { $0.append(b) }
      try await app.scan()
      #expect(try await links(app).keys.sorted() == [best])
      try await app.run()
      #expect(sorted(cloud.albumContents("anna")) == ["Trip": ["a.HEIC"], "Best": ["a.HEIC", "b.HEIC"]])
      // Still chosen, still listed, and given no album again.
      _ = await app.sync.sync()
      #expect(done(await app.albums.organize()) == AlbumSyncResult())
      #expect(made(cloud) == ["Best", "Trip"])
      // One that comes back is linked again by its name.
      try await app.store.putAlbums([
        AlbumUpdate(id: trip, name: "Trip", kind: .user, updatedAt: nil, members: [DeviceKey(a)], isPartial: false)
      ])
      #expect(done(await app.albums.link()) == AlbumSyncResult(linked: 1))
    }
  }

  @Test func aServerAlbumDeletedOnTheWebUnlinksAndIsMadeAgainOnlyWhenAsked() async throws {
    try await app { app, cloud async throws in
      let a = app.phone.add("a.HEIC")
      let trip = app.phone.album("Trip", [a])
      try await app.scan()
      try await app.choose(albums: [Phone.recents: .none, trip: .selected], syncAlbums: true)
      _ = try #require(done(await app.albums.link()))
      _ = await app.sync.sync()
      cloud.deleteAlbum(try #require(try await links(app)[trip]))
      // The upload's follow-up finds it gone before any sync does.
      app.sync.forgets.value = false
      try await app.run()
      #expect(cloud.server.requests.contains { $0.method == "PUT" && $0.path.hasPrefix("/api/albums/") })
      app.sync.forgets.value = true
      #expect(try await links(app).isEmpty)
      #expect(try await app.journal.followups(app.account).isEmpty)
      #expect(cloud.albums(of: "anna").isEmpty)
      #expect(done(await app.albums.link()) == AlbumSyncResult(created: 1))
      _ = await app.sync.sync()
      // A sync that proves it gone unlinks it too.
      cloud.deleteAlbum(try #require(try await links(app)[trip]))
      _ = await app.sync.sync()
      #expect(try await links(app).isEmpty)
    }
  }

  @Test func namesAreTheSameWhenTheirUnitsAreAsInDart() async throws {
    // Precomposed and decomposed: equal to Swift, not to Dart.
    let owned = [
      AlbumServer.Owned(id: .number(1), name: "Caf\u{E9}", createdAt: 5),
      AlbumServer.Owned(id: .number(2), name: "Cafe\u{301}", createdAt: 9),
      AlbumServer.Owned(id: .number(3), name: "Caf\u{E9}", createdAt: 7),
    ]
    #expect(LinkedAlbums.newest(named: "Caf\u{E9}", in: owned) == .number(3))
    #expect(LinkedAlbums.newest(named: "Cafe\u{301}", in: owned) == .number(2))
    #expect(LinkedAlbums.newest(named: "cafe", in: owned) == nil)
  }
}
