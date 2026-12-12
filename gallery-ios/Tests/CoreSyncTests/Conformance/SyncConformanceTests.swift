import CoreAPI
import CoreModel
import Foundation
import Testing

extension Tag {
  /// Behaviour only Gallery has: the list of what another core would need (Android 4.10, rule 6).
  @Tag static var fork: Self
}

/// One core over one folder, as an app would hold it.
protocol CoreUnderTest: Sendable {
  var session: any SessionPort { get }
  var sync: any SyncStatusPort { get }

  /// The app comes to the front, or leaves it.
  func front(_ visible: Bool)

  /// The canonical export (fixtures/sync/README.md): what is known of the server, whatever the storage.
  func tables() async throws -> J
  func close() async
}

/// Where one core keeps its things. Another core in the same place is the same app started again.
protocol CorePlace: Sendable {
  associatedtype Core: CoreUnderTest
  func core(_ address: String) async throws -> Core
}

/// What any core makes of a server, and what it says about it. Only ports in, requests and tables out. Which core is in
/// `CoreHere`; this file knows only the ports.
@Suite(.serialized)
struct SyncConformanceTests {
  final class Scene<Place: CorePlace>: Sendable {
    let server: SyncServerModel
    let place: Place
    private let held: Holder<Place.Core>

    init(_ server: SyncServerModel, _ place: Place) async throws {
      self.server = server
      self.place = place
      held = Holder(try await place.core(server.address))
    }

    var core: Place.Core { held.value }
    var model: Model { server.model }
    var status: SyncStatus { core.sync.status.value }

    @discardableResult
    func signIn(_ user: String = "viewer") async throws -> Session {
      let secret = SessionSecret(
        endpoint: server.address, token: "token-of-\(user)", user: SignedInUser(name: user, email: "\(user)@test.local")
      )
      return try await core.session.signIn(AccountKey(userId: remoteId(user), local: "here"), secret)
    }

    func restart() async throws {
      await core.close()
      held.value = try await place.core(server.address)
    }

    func rows(_ table: String) async throws -> [J] { try await core.tables()[table]?.items ?? [] }
    func names() async throws -> [String] { try await rows("remote_asset").compactMap { $0["name"]?.string }.sorted() }

    func until(_ what: Comment, sourceLocation: SourceLocation = #_sourceLocation, _ condition: () async throws -> Bool) async throws {
      let end = ContinuousClock.now + .seconds(30)
      while try await !condition() {
        if ContinuousClock.now > end {
          Issue.record(what, sourceLocation: sourceLocation)
          throw Never()
        }
        try await Task.sleep(for: .milliseconds(20))
      }
    }

    struct Never: Error {}

    func asset(_ name: String, _ owner: String = "viewer", _ more: J = [:]) -> J {
      let base: J = [
        "id": id(name), "checksum": J(Data(name.utf8).base64EncodedString()), "originalFileName": J(name), "type": "IMAGE",
        "visibility": "timeline", "ownerId": id(owner), "isFavorite": false, "isEdited": false, "createdAt": noonJ,
        "fileCreatedAt": noonJ, "fileModifiedAt": noonJ, "localDateTime": noonJ, "height": 3, "width": 4,
      ]
      return base.with(more)
    }

    func mine(_ names: String...) { names.forEach { model.put("AssetV2", asset($0)) } }

    func goneForGood(_ name: String) {
      model.remove("gone", [:]) { $1.json.contains(uuid(name)) }
      model.forgetDeletions()
    }

    func broken() {
      model.transmit { body in .lines(body.split(separator: "\n").filter { !$0.contains("SyncCompleteV1") }.map { $0 + "\n" }.joined()) }
    }

    func unreadable(_ type: String) { model.put(type, ["id": "not an id"]) }

    func connected() async throws {
      try await signIn()
      core.front(true)
      try await until("connected") { server.sockets > 0 }
      try await until("synced") { status.completedAt != nil && !status.isRunning }
      // The sync that a new connection asks for, besides the one of coming to the front.
      try await until("the connection's sync") { model.streamed.count >= 2 }
      try await until("idle") { !status.isRunning }
    }

    func uploadReady(_ name: String, _ more: J = [:]) -> J {
      ["asset": asset(name, "viewer", more), "exif": ["assetId": id(name), "city": "Berlin"]]
    }
  }

  private typealias Here = Scene<CoreHere>

  /// `quick`: events gathered for less long than the app does (`CoreHere.quick`), for tests that wait for them again and again.
  private func scene(quick: Bool = false, _ body: @escaping @Sendable (Here) async throws -> Void) async throws {
    let server = try await SyncServerModel(uuid("viewer"))
    let scene = try await Here(server, quick ? CoreHere.quick : CoreHere())
    do {
      try await within(120) { try await body(scene) }
    } catch {
      server.stop()
      await scene.core.close()
      throw error
    }
    server.stop()
    await scene.core.close()
  }

  // MARK: What is here

  @Test func afterASyncEverythingTheServerHasIsHereAndTheStatusSaysWhen() async throws {
    try await scene { s in
      s.mine("a", "b")
      s.model.put("UserV1", ["id": id("viewer"), "name": "Viewer", "email": "viewer@test.local"])
      try await s.signIn()
      #expect(s.status.completedAt == nil)
      #expect(await s.core.sync.sync())
      #expect(try await s.names() == ["a", "b"])
      try await s.until("idle") { !s.status.isRunning }
      #expect(s.status.error == nil)
      try await s.until("completed") { s.status.completedAt != nil }
    }
  }

  @Test func nobodySignedInNothingToSync() async throws {
    try await scene { s in
      let synced = await s.core.sync.sync()
      #expect(!synced)
      #expect(s.server.requests.isEmpty)
    }
  }

  @Test func aStreamThatBreaksOffIsReportedAndProvesNothing() async throws {
    try await scene { s in
      s.mine("a")
      s.broken()
      try await s.signIn()
      #expect(await !s.core.sync.sync())
      #expect(try await s.names() == ["a"])
      #expect(kind(s.status.error) == "unreachable")
      #expect(s.status.completedAt == nil)
    }
  }

  @Test func aServerThatRefusesSaysWhy() async throws {
    try await scene { s in
      s.server.set { $0.features = .json([:], 500) }
      s.server.script(.json(["message": "no"], 400))
      try await s.signIn()
      #expect(await !s.core.sync.sync())
      #expect(kind(s.status.error) == "validation(no)")
    }
  }

  @Test func whileAResetIsUnderWayTheOldStaysAndTheStatusKnowsNothingIsComplete() async throws {
    try await scene { s in
      s.mine("old", "kept")
      try await s.signIn()
      _ = await s.core.sync.sync()
      s.goneForGood("old")
      s.mine("new")
      s.model.pendingReset = true
      s.broken()
      #expect(await !s.core.sync.sync())
      #expect(try await s.names() == ["kept", "new", "old"])
      try await s.until("not complete") { s.status.completedAt == nil }
      s.model.transmitAll()
      #expect(await s.core.sync.sync())
      #expect(try await s.names() == ["kept", "new"])
      try await s.until("complete") { s.status.completedAt != nil }
    }
  }

  @Test func aFullResyncOnDemandDropsWhatIsGoneWithoutAGap() async throws {
    try await scene { s in
      s.mine("gone", "kept")
      try await s.signIn()
      _ = await s.core.sync.sync()
      s.goneForGood("gone")
      #expect(await s.core.sync.sync())
      #expect(try await s.names() == ["gone", "kept"], "the server no longer says so")
      let before = s.model.streamed.count
      #expect(await s.core.sync.resync())
      #expect(try await s.names() == ["kept"])
      #expect(s.model.streamed.count == before + 1)
    }
  }

  @Test func aRestartWithoutTheServerShowsWhatWasHereAndStillKnowsItWasComplete() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      _ = await s.core.sync.sync()
      try await s.until("completed") { s.status.completedAt != nil }
      let at = s.status.completedAt
      s.server.stop()
      try await s.restart()
      try await s.until("completed again") { s.status.completedAt == at }
      #expect(try await s.names() == ["a"])
      #expect(await !s.core.sync.sync())
      #expect(s.status.error != nil)
      #expect(try await s.names() == ["a"])
    }
  }

  @Test func nothingOfAnAccountIsLeftAfterItsSignOutNorSeenByTheNextUser() async throws {
    try await scene { s in
      s.mine("secret")
      try await s.signIn()
      _ = await s.core.sync.sync()
      try await s.core.session.signOut()
      #expect(try await s.core.tables() == [:])
      try await s.until("no status") { s.status.completedAt == nil }
      try await s.signIn()
      _ = await s.core.sync.sync()
      #expect(try await s.names() == ["secret"])
      try await s.signIn("other")
      #expect(try await s.core.tables() == [:])
    }
  }

  // MARK: What cannot be read

  @Test func whatCannotBeReadIsSaidStaysOnTheServerAndNothingItMayHaveBroughtIsTakenAway() async throws {
    try await scene { s in
      s.mine("kept", "gone")
      s.model.put("PersonV1", ["id": id("person"), "ownerId": id("viewer"), "name": "Ann"])
      try await s.signIn()
      #expect(await s.core.sync.sync())
      #expect(s.status.held.isEmpty)
      s.goneForGood("gone")
      s.goneForGood("person")
      s.unreadable("AssetV2")
      s.model.pendingReset = true
      #expect(await s.core.sync.sync(), "a whole stream")
      try await s.until("said") { s.status.held == ["AssetV2"] }
      #expect(s.status.holdsBackup)
      #expect(s.status.completedAt != nil)
      #expect(s.status.error == nil)
      #expect(try await s.names() == ["gone", "kept"])
      #expect(try await s.rows("person").isEmpty)
      #expect(s.model.checkpoints["SyncCompleteV1"] == nil)
      // Still known after a restart without the server.
      try await s.restart()
      try await s.until("remembered") { s.status.held == ["AssetV2"] && s.status.holdsBackup }
      // A version, or a server, that can.
      s.model.remove("gone", [:]) { $1.json.contains("not an id") }
      s.model.forgetDeletions()
      #expect(await s.core.sync.sync())
      #expect(try await s.names() == ["kept"])
      try await s.until("nothing held") { s.status.held.isEmpty && !s.status.holdsBackup }
    }
  }

  @Test func aMemoryThatCannotBeReadDoesNotHoldTheBackup() async throws {
    try await scene { s in
      s.mine("a")
      s.unreadable("MemoryV2")
      try await s.signIn()
      #expect(await s.core.sync.sync())
      try await s.until("said") { s.status.held == ["MemoryV2"] }
      #expect(!s.status.holdsBackup)
      try await s.core.session.signOut()
      try await s.until("nothing of another account's") { s.status.held.isEmpty }
    }
  }

  /// The server asks for a reset where an acknowledged end of a sync is too old; here it always is.
  @Test func whatIsHeldMakesNoResetsWithoutEnd() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      _ = await s.core.sync.sync()
      s.unreadable("MemoryV2")
      s.model.endsAreTooOld = true
      for _ in 1...5 { #expect(await s.core.sync.sync()) }
      #expect(s.model.streamed.filter { $0[0].contains("SyncResetV1") }.count == 1)
      #expect(try await s.names() == ["a"])
    }
  }

  // MARK: One at a time

  @Test func severalWhoAskAtOnceShareOneSync() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      let hold = s.server.holdStreams()
      let asking = (1...8).map { _ in Task { await s.core.sync.sync() } }
      try await s.until("the stream is open") { s.server.held > 0 }
      try await Task.sleep(for: .milliseconds(300))
      hold.release()
      for task in asking { #expect(await task.value) }
      #expect(s.model.streamed.count == 1)
    }
  }

  @Test func whatChangesWhileASyncRunsIsFetchedByOneMore() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      let hold = s.server.holdStreams()
      let first = Task { await s.core.sync.sync() }
      try await s.until("the stream is open") { s.server.held > 0 }
      #expect(s.status.isRunning)
      s.mine("b")
      for _ in 1...5 { s.core.sync.request() }
      // Longer than requests are gathered for.
      try await Task.sleep(for: .milliseconds(1_500))
      hold.release()
      #expect(await first.value)
      try await s.until("b") { try await s.names() == ["a", "b"] }
      try await Task.sleep(for: .milliseconds(500))
      #expect(s.model.streamed.count == 2)
    }
  }

  @Test func whatWasAskedForDuringASyncThatFailedWaitsForTheNextOne() async throws {
    try await scene { s in
      s.mine("a")
      s.broken()
      try await s.signIn()
      let hold = s.server.holdStreams()
      let first = Task { await s.core.sync.sync() }
      try await s.until("the stream is open") { s.server.held > 0 }
      s.core.sync.request()
      try await Task.sleep(for: .milliseconds(1_500))
      hold.release()
      #expect(await !first.value)
      try await Task.sleep(for: .seconds(1))
      #expect(s.model.streamed.count == 1)
    }
  }

  // MARK: By itself

  @Test func comingToTheFrontSyncsStayingInTheBackDoesNot() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      try await Task.sleep(for: .milliseconds(300))
      #expect(s.model.streamed.isEmpty)
      s.core.front(true)
      try await s.until("a") { try await s.names() == ["a"] }
      // And the one a new connection asks for.
      try await s.until("connected") { s.model.streamed.count == 2 }
      try await s.until("idle") { !s.status.isRunning }
      let before = s.model.streamed.count
      s.core.front(false)
      s.mine("b")
      try await Task.sleep(for: .seconds(2))
      #expect(s.model.streamed.count == before)
      s.core.front(true)
      try await s.until("b") { try await s.names() == ["a", "b"] }
    }
  }

  @Test func signingInWhileInFrontSyncs() async throws {
    try await scene { s in
      s.mine("a")
      s.core.front(true)
      try await s.signIn()
      try await s.until("a") { try await s.names() == ["a"] }
    }
  }

  @Test func aSyncThatHungWhileTheAppWasAwayIsGivenUpForANewOne() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      s.core.front(true)
      try await s.until("a") { try await s.names() == ["a"] }
      try await s.until("idle") { !s.status.isRunning }
      s.mine("b")
      let errors = Holder<[String]>([])
      let watch = Task {
        for await status in s.core.sync.status.values() { if let error = kind(status.error) { errors.value.append(error) } }
      }
      let hold = s.server.holdStreams()
      s.core.sync.request()
      try await s.until("a stream hangs") { s.server.held > 0 }
      s.core.front(false)
      try await s.until("away") { s.server.sockets == 0 }
      s.server.holdNoStreams()
      s.core.front(true)
      try await s.until("b") { try await s.names() == ["a", "b"] }
      #expect(errors.value.isEmpty, "giving up is no error")
      watch.cancel()
      hold.release()
    }
  }

  @Test func aServerThatComesBackIsSyncedWith() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      s.server.set { $0.ping = .text("", 502) }
      s.core.front(true)
      try await Task.sleep(for: .milliseconds(500))
      #expect(s.model.streamed.isEmpty)
      s.server.set { $0.ping = SyncServerModel.alive }
      try await s.until("a") { try await s.names() == ["a"] }
    }
  }

  // MARK: Events

  @Test func anUploadIsHereBeforeAnySyncGatheredWithOthers() async throws {
    try await scene(quick: true) { s in
      try await s.connected()
      let syncs = s.model.streamed.count
      s.server.emit("AssetUploadReadyV2", s.uploadReady("one"))
      s.server.emit("AssetUploadReadyV1", s.uploadReady("two", ["duration": "0:00:01.500000"]))
      // A quarter of the time uploads are gathered for.
      try await Task.sleep(for: .milliseconds(500))
      #expect(try await s.names() == [], "gathered")
      try await s.until("both") { try await s.names() == ["one", "two"] }
      #expect(try await s.rows("remote_asset").filter { $0["name"] == "two" }.map { $0["duration_ms"] } == [1500])
      #expect(try await s.rows("remote_exif").count == 2)
      #expect(s.model.streamed.count == syncs)
    }
  }

  @Test func theEditorHearsOfItsEditOnceItIsStored() async throws {
    try await scene { s in
      s.mine("photo")
      s.model.put("AssetEditV1", ["id": id("old edit"), "assetId": id("photo"), "action": "rotate", "parameters": [:], "sequence": 0])
      try await s.connected()
      let edits = s.core.sync.edited()
      let edit: J = ["id": id("edit"), "assetId": id("photo"), "action": "crop", "parameters": ["x": 1], "sequence": 0]
      s.server.emit("AssetEditReadyV2", ["asset": s.asset("photo", "viewer", ["isEdited": true]), "edit": [edit]])
      let (heard, rows) = try await within(10) {
        for await asset in edits { return (asset, try await s.rows("asset_edit")) }
        return (remoteId("none"), [])
      }
      #expect(heard == remoteId("photo"))
      #expect(rows.compactMap { $0["action"]?.string } == ["crop"])
      #expect(try await s.rows("remote_asset").map { $0["is_edited"] } == [true])
    }
  }

  @Test func anyOtherChangeIsFetchedSoon() async throws {
    try await scene(quick: true) { s in
      try await s.connected()
      let events = [
        "on_album_update", "on_asset_trash", "on_asset_update", "on_asset_stack_update", "on_asset_delete", "on_asset_restore",
        "on_asset_hidden",
      ]
      for (i, event) in events.enumerated() {
        s.mine("photo \(i)")
        s.server.emit(event, "x")
        try await s.until("\(event) is followed") { try await s.names().contains("photo \(i)") }
      }
      // Unreadable ones are followed as well, others ignored.
      s.mine("photo 7")
      s.server.emit("AssetUploadReadyV2", ["asset": 3])
      try await s.until("an unreadable upload is fetched") { try await s.names().contains("photo 7") }
      let syncs = s.model.streamed.count
      s.server.emit("on_person_thumbnail", "x")
      // Three times as long as events are gathered for.
      try await Task.sleep(for: .milliseconds(900))
      #expect(s.model.streamed.count == syncs)
    }
  }

  @Test func aStormOfEventsIsOneSync() async throws {
    try await scene(quick: true) { s in
      try await s.connected()
      let syncs = s.model.streamed.count
      s.mine("a")
      for i in 1...50 { s.server.emit("on_asset_update", "\(i)") }
      try await s.until("a") { try await s.names().contains("a") }
      try await Task.sleep(for: .milliseconds(900))
      #expect(s.model.streamed.count == syncs + 1)
    }
  }

  @Test func aLostConnectionIsMadeAgainAndWhatWasMissedIsFetched() async throws {
    try await scene { s in
      try await s.connected()
      s.server.dropSockets()
      s.mine("missed")
      try await s.until("connected again") { s.server.sockets > 0 }
      try await s.until("missed") { try await s.names().contains("missed") }
    }
  }

  @Test func eventsAreHeardOnlyInFront() async throws {
    try await scene { s in
      try await s.connected()
      s.core.front(false)
      try await s.until("disconnected") { s.server.sockets == 0 }
      try await Task.sleep(for: .milliseconds(1_500))
      #expect(s.server.sockets == 0)
    }
  }

  @Test func theHandshakeSaysItIsGallery() async throws {
    try await scene { s in
      try await s.connected()
      let handshake = try #require(s.server.asked("/api/socket.io/").first)
      #expect(handshake.header("x-gallery-app") != nil)
      #expect(handshake.header("Cookie")?.contains("immich_access_token=token-of-viewer") == true)
      #expect(handshake.query("EIO") == "4" && handshake.query("transport") == "websocket")
    }
  }

  // MARK: Preferences

  @Test func preferencesFollowTheServers() async throws {
    try await scene { s in
      try await s.signIn()
      #expect(s.core.sync.preferences.value == nil)
      let put: @Sendable (J) -> Void = {
        s.model.put("UserMetadataV1", ["userId": id("viewer"), "key": "preferences", "value": $0], "userId", "key")
      }
      put(["ratings": ["enabled": true], "people": ["enabled": false, "minimumFaces": 5]])
      _ = await s.core.sync.sync()
      var expected = UserPreferences()
      expected.ratings = true
      expected.people = false
      expected.minimumFaces = 5
      let first = expected
      try await s.until("the first") { s.core.sync.preferences.value == first }
      put(["ratings": ["enabled": nil], "tags": ["enabled": true], "memories": ["enabled": false]])
      _ = await s.core.sync.sync()
      expected = UserPreferences()
      expected.tags = true
      expected.memories = false
      let second = expected
      try await s.until("the second") { s.core.sync.preferences.value == second }
      try await s.core.session.signOut()
      try await s.until("none") { s.core.sync.preferences.value == nil }
    }
  }

  // MARK: Gallery's own

  @Test(.tags(.fork)) func aSpacesPhotoIsHereAsLongAsOnePathLeadsToIt() async throws {
    try await scene { s in
      s.model.put(
        "SharedSpaceMemberV1", ["spaceId": id("space"), "userId": id("viewer"), "role": "editor", "showInTimeline": true], "spaceId", "userId"
      )
      s.model.put("SharedSpaceAssetCreateV1", s.asset("theirs", "peer"))
      s.model.put("SharedSpaceToAssetV1", ["spaceId": id("space"), "assetId": id("theirs")], "spaceId", "assetId")
      s.model.put("SharedSpaceAlbumToAssetV1", ["albumId": id("album"), "assetId": id("theirs")], "albumId", "assetId")
      try await s.signIn()
      _ = await s.core.sync.sync()
      #expect(try await s.names() == ["theirs"])
      s.model.remove("SharedSpaceToAssetDeleteV1", ["spaceId": id("space"), "assetId": id("theirs")]) { type, _ in type == "SharedSpaceToAssetV1" }
      _ = await s.core.sync.sync()
      #expect(try await s.names() == ["theirs"])
      s.model.remove("SharedSpaceAlbumToAssetDeleteV1", ["albumId": id("album"), "assetId": id("theirs")]) { type, _ in type == "SharedSpaceAlbumToAssetV1" }
      _ = await s.core.sync.sync()
      #expect(try await s.names() == [])
    }
  }

  @Test(.tags(.fork)) func theViewersFavoriteIsTheViewersOnPhotosOfAnyone() async throws {
    try await scene { s in
      s.model.put("PartnerV1", ["sharedById": id("peer"), "sharedWithId": id("viewer"), "inTimeline": true], "sharedById")
      s.model.put("PartnerAssetV2", s.asset("theirs", "peer"))
      s.model.put("AssetFavoriteV1", ["assetId": id("theirs")], "assetId")
      try await s.signIn()
      _ = await s.core.sync.sync()
      #expect(try await s.rows("remote_asset").map { $0["is_favorite"] } == [true])
      s.model.remove("AssetFavoriteDeleteV1", ["assetId": id("theirs")]) { type, _ in type == "AssetFavoriteV1" }
      _ = await s.core.sync.sync()
      #expect(try await s.rows("remote_asset").map { $0["is_favorite"] } == [false])
    }
  }

  @Test(.tags(.fork)) func featuresThatCannotBeReadForOnceLeaveTheForksTypesAsTheyWere() async throws {
    try await scene { s in
      s.server.set { $0.types = ["SharedSpacesV1", "AssetFavoritesV1"] }
      try await s.signIn()
      _ = await s.core.sync.sync()
      s.server.set { $0.features = .json([:], 500) }
      _ = await s.core.sync.sync()
      let asked = s.server.asked("/api/sync/stream").map { $0.json["types"]?.items.contains("AssetFavoritesV1") }
      #expect(asked == [true, true])
    }
  }
}

let noonJ: J = "2024-01-01T12:00:00.000Z"
