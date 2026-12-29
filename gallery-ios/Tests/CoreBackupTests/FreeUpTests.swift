@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
import CoreHTTP
import CoreModel
import CoreREST
import Foundation
import Synchronization
import Testing

/// Free up space across its seams: what the device index and the synced server rows offer, the live check of each photo's
/// bytes against the server, and the system's question. Only what the server has byte for byte when it is asked goes.
@Suite(.timeLimit(.minutes(2)))
struct FreeUpTests {
  /// The system's question: answered yes (the photos go to Recently Deleted) or no.
  final class System: PhotoRemover {
    let phone: Phone
    let state = Mutex<(asked: [[DeviceKey]], declines: Bool)>(([], false))
    init(_ phone: Phone) { self.phone = phone }
    var asked: [[DeviceKey]] { state.withLock { $0.asked } }

    func remove(_ photos: [DeviceKey]) async throws -> Set<DeviceKey> {
      let declines = state.withLock { state in
        state.asked.append(photos.sorted { $0.localIdentifier < $1.localIdentifier })
        return state.declines
      }
      if declines { throw CocoaError(.userCancelled) }
      for key in photos { phone.delete(key.localIdentifier) }
      return Set(photos)
    }
  }

  /// A server that cannot be reached.
  struct Away: HTTPTransport {
    func execute(_: ApiRequest) async throws -> Data { throw AppError.unreachable }
  }

  private func key(_ app: App, _ name: String) throws -> DeviceKey {
    try #require(app.phone.state.withLock { $0.photos.values.first { $0.name == name } }.map { DeviceKey($0.id) })
  }

  private func names(_ app: App, _ keys: some Sequence<DeviceKey>) -> Set<String> {
    let ids = Set(keys.map(\.localIdentifier))
    return Set(app.phone.state.withLock { $0.photos.values.filter { ids.contains($0.id) }.map(\.name) })
  }

  private func scan(_ app: App, _ rules: FreeUpRules = FreeUpRules(before: .max)) async throws -> FreeUpScan {
    try #require(try await DatabaseFreeUp(app.db, app.sessions.state).scan(rules))
  }

  /// What the app makes, over this phone and this server: the switch, each copy read now and the server asked now.
  private func deletion(_ app: App, _ system: System, server: (any HTTPTransport)? = nil) -> CheckedDeletion {
    CheckedDeletion(
      app.phone, app.phone, server: ServerCopyCheck(ApiCaller(server ?? app.connection.transport(app.session))), remover: system
    )
  }

  /// safe, live (with its video there), clip (a video) are on the server whole; never is not, trashed only in its trash, half is
  /// a Live Photo whose video it lacks; edited is there as its edit only, so its original is a part never uploaded; favorite is
  /// kept as a favorite; cloud is only in iCloud.
  private func world(_ app: App, _ cloud: Cloud) async throws {
    app.phone.add("live.HEIC", video: "moving")
    app.phone.add("half.HEIC", video: "half moving")
    app.phone.add("clip.MOV", isVideo: true)
    app.phone.offload(app.phone.add("cloud.HEIC"))
    app.phone.edit(try key(app, "edited.HEIC").localIdentifier, "the edit")
    app.phone.favorite(try key(app, "favorite.HEIC").localIdentifier)
    try await app.scan()
    for name in ["safe.HEIC", "favorite.HEIC", "cloud.HEIC", "half.HEIC"] { cloud.store("anna", bytes(name)) }
    cloud.store("anna", bytes("trashed.HEIC")) { $0.isTrashed = true }
    cloud.store("anna", "the edit")
    let video = cloud.store("anna", "moving", name: "live.MOV")
    cloud.store("anna", bytes("live.HEIC")) { $0.video = video.id }
    cloud.store("anna", bytes("clip.MOV"), name: "clip.MOV")
    #expect(await app.sync.sync())
  }

  private static let photos = ["safe.HEIC", "never.HEIC", "trashed.HEIC", "favorite.HEIC", "edited.HEIC"]

  @Test func onlyWhatTheServerHasWholeIsOfferedAndTheRestIsCounted() async throws {
    try await app(Self.photos, isOn: false) { app, cloud async throws in
      try await world(app, cloud)
      let found = try await scan(app)
      #expect(Set(found.photos.map(\.name)) == ["safe.HEIC", "live.HEIC", "clip.MOV"])
      #expect(found.photos.map(\.createdAt) == found.photos.map(\.createdAt).sorted(by: >), "the newest first")
      #expect(found.partsNotUploaded == 1, "the edit is there, its original never is")
      #expect(found.notOnServer == 3, "never, trashed, and half without its video")
      // Favorites stay while they are kept; iCloud-only photos are never offered nor counted.
      var rules = FreeUpRules(before: .max, keepFavorites: false)
      #expect(Set(try await scan(app, rules).photos.map(\.name)) == ["safe.HEIC", "live.HEIC", "clip.MOV", "favorite.HEIC"])
      rules.keep = .videos
      #expect(Set(try await scan(app, rules).photos.map(\.name)) == ["safe.HEIC", "live.HEIC", "favorite.HEIC"])
      rules.keep = .photos
      #expect(Set(try await scan(app, rules).photos.map(\.name)) == ["clip.MOV"])
      // Only what was taken at or before the cutoff.
      let safe = try #require(found.photos.first { $0.name == "safe.HEIC" })
      let older = try await scan(app, FreeUpRules(before: safe.createdAt))
      #expect(older.photos.map(\.name) == ["safe.HEIC"] && older.notOnServer == 0 && older.partsNotUploaded == 0)
      // A kept album keeps its photos.
      let album = app.phone.album("WhatsApp", [try key(app, "safe.HEIC").localIdentifier])
      try await app.scan()
      let kept = try await scan(app, FreeUpRules(before: .max, keptAlbums: [album]))
      #expect(Set(kept.photos.map(\.name)) == ["live.HEIC", "clip.MOV"])
      // Nothing was asked of anyone, and nothing went.
      #expect(app.phone.visible().count == Self.photos.count + 4)
    }
  }

  @Test func eachIsCheckedAgainAndOnlyWhatTheServerHasNowGoes() async throws {
    try await app(Self.photos, isOn: false) { app, cloud async throws in
      try await world(app, cloud)
      let found = try await scan(app)
      // After the scan: the server's clip goes to its trash, and safe is edited here; neither is what the server has now.
      cloud.edit(try #require(cloud.named("clip.MOV")).id) { $0.isTrashed = true }
      app.phone.edit(try key(app, "safe.HEIC").localIdentifier, "an edit made since")
      let system = System(app.phone)
      let told = Shared<[Int]>([])
      let outcome = await FreeUpRemoval.remove(found.photos.map(\.device), with: deletion(app, system), batch: 2, step: 1) { checked in
        told.change { $0.append(checked) }
      }
      #expect(outcome.deleted == 1 && outcome.keptCount == 2 && !outcome.declined)
      #expect(outcome.kept == [.notOnServer: 2])
      #expect(system.asked.map { names(app, $0) } == [["live.HEIC"]], "one question for what passed, none for a batch with nothing")
      #expect(told.value == [1, 2, 3], "every photo is read again before the system is asked")
      #expect(Set(app.phone.visible().map(\.name)) == Set(Self.photos + ["half.HEIC", "clip.MOV", "cloud.HEIC"]))
      // The server keeps all it had: the harness holds that nothing was deleted there.
      #expect(cloud.of("anna").count == 9)
    }
  }

  /// Deleting the photo Photos shows for a burst deletes every frame of it.
  @Test func theCoverOfABurstGoesOnlyWithEveryFrameOnTheServer() async throws {
    try await app([], isOn: false) { app, cloud async throws in
      let ids = app.phone.burst("cover.HEIC", "b.HEIC", "c.HEIC")
      try await app.scan()
      cloud.store("anna", bytes("cover.HEIC"))
      cloud.store("anna", bytes("b.HEIC"))
      #expect(await app.sync.sync())
      let some = try await scan(app)
      #expect(some.photos.map(\.name) == ["b.HEIC"] && some.notOnServer == 2, "c is not there, so the cover stays")
      // Whatever the list said, the frames are looked at again before anything goes.
      let system = System(app.phone)
      let kept = await FreeUpRemoval.remove([DeviceKey(ids[0])], with: deletion(app, system))
      #expect(kept.deleted == 0 && kept.kept == [.notOnServer: 1] && system.asked.isEmpty)
      cloud.store("anna", bytes("c.HEIC"))
      #expect(await app.sync.sync())
      let all = try await scan(app)
      #expect(Set(all.photos.map(\.name)) == ["cover.HEIC", "b.HEIC", "c.HEIC"] && all.notOnServer == 0)
      let gone = await FreeUpRemoval.remove(all.photos.map(\.device), with: deletion(app, system), step: 1)
      #expect(gone.deleted == 3 && gone.kept.isEmpty && app.phone.visible().isEmpty)
    }
  }

  @Test func theCoverOfABurstStaysForAFavoriteFrameAndForPartsNeverUploaded() async throws {
    try await app([], isOn: false) { app, cloud async throws in
      let favorite = app.phone.burst("a1.HEIC", "a2.HEIC"), edited = app.phone.burst("b1.HEIC", "b2.HEIC")
      app.phone.favorite(favorite[1])
      app.phone.edit(edited[1], "the edit")
      try await app.scan()
      for name in ["a1.HEIC", "a2.HEIC", "b1.HEIC"] { cloud.store("anna", bytes(name)) }
      cloud.store("anna", "the edit")
      #expect(await app.sync.sync())
      let kept = try await scan(app)
      #expect(kept.photos.isEmpty && kept.partsNotUploaded == 2 && kept.notOnServer == 0)
      let all = try await scan(app, FreeUpRules(before: .max, keepFavorites: false))
      #expect(Set(all.photos.map(\.name)) == ["a1.HEIC", "a2.HEIC"])
    }
  }

  @Test func aLivePhotoGoesOnlyWithItsVideoOnTheServer() async throws {
    try await app([], isOn: false) { app, cloud async throws in
      app.phone.add("live.HEIC", video: "moving")
      try await app.scan()
      let video = cloud.store("anna", "moving", name: "live.MOV")
      let photo = cloud.store("anna", bytes("live.HEIC")) { $0.video = video.id }
      #expect(await app.sync.sync())
      let found = try await scan(app)
      #expect(found.photos.map(\.name) == ["live.HEIC"])
      // The video goes to the server's trash after the scan: the photo stays.
      cloud.edit(video.id) { $0.isTrashed = true }
      let system = System(app.phone)
      let outcome = await FreeUpRemoval.remove(found.photos.map(\.device), with: deletion(app, system))
      #expect(outcome.deleted == 0 && outcome.kept == [.incomplete: 1] && system.asked.isEmpty)
      #expect(app.phone.visible().map(\.name) == ["live.HEIC"] && cloud.of("anna").contains { $0.id == photo.id })
    }
  }

  /// Hashed here, then left only in iCloud by the system: still offered as last seen, but its bytes cannot be read now.
  @Test func oneOnlyInICloudByNowStays() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      cloud.store("anna", bytes("a.HEIC"))
      #expect(await app.sync.sync())
      let found = try await scan(app)
      app.phone.offload(try key(app, "a.HEIC").localIdentifier)
      let system = System(app.phone)
      let outcome = await FreeUpRemoval.remove(found.photos.map(\.device), with: deletion(app, system))
      #expect(outcome.deleted == 0 && outcome.kept == [.inCloud: 1] && system.asked.isEmpty)
    }
  }

  @Test func decliningTheSystemEndsItAndNothingGoes() async throws {
    try await app(["a.HEIC", "b.HEIC", "c.HEIC"], isOn: false) { app, cloud async throws in
      for name in ["a.HEIC", "b.HEIC", "c.HEIC"] { cloud.store("anna", bytes(name)) }
      #expect(await app.sync.sync())
      let found = try await scan(app)
      #expect(found.photos.count == 3)
      let system = System(app.phone)
      system.state.withLock { $0.declines = true }
      let outcome = await FreeUpRemoval.remove(found.photos.map(\.device), with: deletion(app, system), batch: 2)
      #expect(outcome.declined && outcome.deleted == 0 && system.asked.count == 1, "the second batch is not asked")
      #expect(app.phone.visible().count == 3)
    }
  }

  @Test func withoutTheServerNothingGoes() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      cloud.store("anna", bytes("a.HEIC"))
      #expect(await app.sync.sync())
      let found = try await scan(app)
      let system = System(app.phone)
      let outcome = await FreeUpRemoval.remove(found.photos.map(\.device), with: deletion(app, system, server: Away()))
      #expect(outcome.deleted == 0 && outcome.kept == [.notOnServer: 1] && system.asked.isEmpty)
      // Signed out, the app's check asks nobody either.
      let signedOut = SessionCopyCheck(LiveValue(.signedOut)) { _ in Away() }
      let none = await CheckedDeletion(app.phone, app.phone, server: signedOut, remover: system).check(found.photos.map(\.device))
      #expect(none.sure.isEmpty && none.kept.values.allSatisfy { $0 == .notOnServer })
      #expect(app.phone.visible().count == 1)
    }
  }

  /// Before a whole sync of this session it is not known what the server has: nothing is offered.
  @Test func nothingIsOfferedBeforeTheServerIsKnown() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      cloud.store("anna", bytes("a.HEIC"))
      #expect(try await DatabaseFreeUp(app.db, app.sessions.state).scan(FreeUpRules(before: .max)) == nil)
      #expect(await app.sync.sync())
      #expect(try await scan(app).photos.count == 1)
    }
  }
}
