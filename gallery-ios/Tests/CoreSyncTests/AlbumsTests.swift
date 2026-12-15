import CoreAPI
@testable import CoreDB
@testable import CoreHTTP
import CoreModel
@testable import CoreSync
import Foundation
import Synchronization
import Testing

/// A server by hand.
private final class Scripted: HTTPTransport {
  private let seen = Mutex<[ApiRequest]>([])
  private let answer: @Sendable (ApiRequest) async throws -> Data
  init(_ answer: @escaping @Sendable (ApiRequest) async throws -> Data) { self.answer = answer }

  func execute(_ request: ApiRequest) async throws -> Data {
    seen.withLock { $0.append(request) }
    return try await answer(request)
  }

  var requests: [ApiRequest] { seen.withLock { $0 } }
  var lines: [String] { requests.map { "\($0.method) \($0.path.joined(separator: "/")) \($0.body.map { String(decoding: $0, as: UTF8.self) } ?? "")" } }
}

private final class Uploads: CollectionUploads {
  let taken = Mutex<[(CollectionTarget, [DeviceKey])]>([])
  let gone: Set<DeviceKey>
  init(gone: Set<DeviceKey> = []) { self.gone = gone }

  func request(_ files: [DeviceKey], into target: CollectionTarget) async -> Set<DeviceKey> {
    taken.withLock { $0.append((target, files)) }
    return Set(files).subtracting(gone)
  }

  func pending(into _: CollectionTarget) -> AsyncStream<[PendingUpload]> { AsyncStream { $0.finish() } }
  func cancel(into _: CollectionTarget) async {}
  func clearFailed(into _: CollectionTarget) async {}
}

private final class Place: Sendable {
  let folder = Folder()
  let db: CoreDatabase
  let sessions: SessionManager
  let session: Session
  let changes = Shared(0)
  let albums: SyncedAlbums
  let server: Scripted
  let uploads: Uploads

  init(
    viewer: RemoteId = remoteId("viewer"), uploads: Uploads = Uploads(), step: Int = 500,
    _ answer: @escaping @Sendable (ApiRequest) async throws -> Data
  ) async throws {
    let db = try await CoreDatabase.open(path: folder.url.appendingPathComponent("core.sqlite").path, durability: .none)
    let sessions = try await SessionManager.restore(KeptSession(), hooks: [clearSyncedData(db, DatabaseServerCache(db))]) { Issue.record($0) }
    let session = try await Rig.signIn(sessions, "\(viewer)", "http://server.test/api")
    try await db.write { try $0.startSession(session) }
    let server = Scripted(answer), log = FileLog(folder: folder.url.appendingPathComponent("log"), redactor: Redactor())
    albums = SyncedAlbums(sessions, db, uploads: uploads, log: log, step: step, transport: { _ in server }) { [changes] in changes.change { $0 += 1 } }
    self.db = db
    self.sessions = sessions
    self.session = session
    self.server = server
    self.uploads = uploads
  }

  var syncsAsked: Int { changes.value }

  func album(_ name: String, _ assets: [String] = [], order: String = "desc") async throws {
    try await db.write { tx in
      try tx.upsert(.remoteAlbum, remoteId(name), name, "", 0, 0, nil, true, false, order)
      for asset in assets { try tx.upsert(.remoteAlbumAsset, remoteId(name), remoteId(asset)) }
    }
  }

  func count(_ table: RemoteTable) async throws -> Int64 { try await db.read { try $0.long("SELECT count(*) FROM \(table.table)") } }
  func text(_ sql: String) async throws -> String? { try await db.read { try $0.single(sql) { $0.text(0) } } }
}

private func place(
  uploads: Uploads = Uploads(), step: Int = 500, _ answer: @escaping @Sendable (ApiRequest) async throws -> Data,
  _ body: @escaping @Sendable (Place) async throws -> Void
) async throws {
  let place = try await Place(uploads: uploads, step: step, answer)
  do { try await within(60) { try await body(place) } } catch {
    await place.db.close()
    throw error
  }
  await place.db.close()
}

private func photo(_ name: String, device: Bool = false, row: Int64) -> AssetRef {
  AssetRef(row: RowKey(low: row), remote: device ? nil : remoteId(name), device: device ? DeviceKey(name) : nil)!
}

private func answers(_ items: [(String, String?)]) -> Data {
  let list = items.map { name, error in
    ["id": uuid(name), "success": error == nil].merging(error.map { ["error": $0] } ?? [:]) { a, _ in a }
  }
  return (try? JSONSerialization.data(withJSONObject: list)) ?? Data()
}

private func ids(_ request: ApiRequest) -> [String] {
  (try? J(parsing: request.body ?? Data()))?["ids"]?.items.compactMap(\.string) ?? []
}

/// Photos into albums and out of them: `album_api_repository_test.dart`, `remote_album_service_test.dart` (unit),
/// `collection_dispatch_test.dart` (albums), `remove_from_album_nudge_test.dart`, `album_action_test.dart`.
struct AlbumPhotosTests {
  @Test func whatTheServerSaysOfEachPhotoIsToldApart() async throws {
    let reasons: [(String, String?)] = [
      ("new", nil), ("there", "duplicate"), ("theirs", "no_permission"), ("missing", "not_found"), ("odd", "unknown"),
    ]
    try await place { _ in answers(reasons) } _: { p in
      try await p.album("album")
      let photos = (reasons.map(\.0) + ["unsaid"]).enumerated().map { photo($1, row: Int64($0)) }
      let result = await p.albums.add(photos, to: remoteId("album")).value
      #expect(result.added == [remoteId("new")] && result.already == [remoteId("there")])
      #expect(Set(result.failed.keys) == Set(["theirs", "missing", "odd", "unsaid"].map(remoteId)), "what it says nothing of is not there")
      #expect(result.left.map(\.remote) == ["theirs", "missing", "odd", "unsaid"].map(remoteId))
      if case .forbidden = result.failed[remoteId("theirs")] {} else { Issue.record("no_permission") }
      if case .gone = result.failed[remoteId("missing")] {} else { Issue.record("not_found") }
      if case .forbidden = result.error {} else { Issue.record("the first one's reason") }
      #expect(try await p.count(.remoteAlbumAsset) == 1, "only what it took is written")
      #expect(p.syncsAsked == 1)
    }
  }

  @Test func whatIsThereAlreadyIsNoFailureAndNoNews() async throws {
    try await place { _ in answers([("a", "duplicate")]) } _: { p in
      try await p.album("album", ["a"])
      let result = await p.albums.add([photo("a", row: 1)], to: remoteId("album")).value
      #expect(result.isSuccess && result.added.isEmpty && result.already == [remoteId("a")])
      #expect(p.syncsAsked == 0)
    }
  }

  @Test func photosOnlyOnThisDeviceGoToTheUploaderWithTheirAlbumAndTheOthersAtOnce() async throws {
    try await place(uploads: Uploads(gone: [DeviceKey("gone")])) { answers(ids($0).map { _ in ("a", nil) }) } _: { p in
      try await p.album("album")
      let photos = [photo("here", device: true, row: 1), photo("a", row: 2), photo("gone", device: true, row: 3), photo("a", row: 2)]
      let result = await p.albums.add(photos, to: remoteId("album")).value
      #expect(p.server.lines == ["PUT albums/\(uuid("album"))/assets {\"ids\":[\"\(uuid("a"))\"]}"], "each once")
      #expect(result.added == [remoteId("a")] && result.uploading == [DeviceKey("here")])
      #expect(result.left.map(\.device) == [DeviceKey("gone")], "what is gone stays selected")
      p.uploads.taken.withLock { taken in
        #expect(taken.map(\.0) == [.album(remoteId("album"))] && taken.map(\.1) == [[DeviceKey("here"), DeviceKey("gone")]])
      }
    }
  }

  @Test func whatTheServerRefusesWholeUploadsNothingForIt() async throws {
    try await place { _ in throw AppError.forbidden } _: { p in
      try await p.album("album")
      let photos = [photo("a", row: 1), photo("here", device: true, row: 2)]
      let result = await p.albums.add(photos, to: remoteId("album")).value
      #expect(result.left == photos && result.uploading.isEmpty && !result.isSuccess)
      #expect(p.uploads.taken.withLock { $0.isEmpty })
      #expect(try await p.count(.remoteAlbumAsset) == 0)
    }
  }

  @Test func manyGoInStepsAndWhatCouldNotBeAskedIsLeft() async throws {
    let calls = Mutex(0)
    try await place(step: 2) { request in
      if calls.withLock({ $0 += 1; return $0 }) == 2 { throw AppError.unreachable }
      return answers(["a", "b"].map { ($0, nil) })
    } _: { p in
      try await p.album("album")
      let photos = ["a", "b", "c", "d", "e"].enumerated().map { photo($1, row: Int64($0)) }
      let result = await p.albums.add(photos, to: remoteId("album")).value
      #expect(result.added == ["a", "b"].map(remoteId) && result.left.map(\.remote) == ["c", "d", "e"].map(remoteId))
      #expect(p.server.requests.count == 2, "a server that cannot be asked is not asked again")
      #expect(p.syncsAsked == 1)
    }
  }

  @Test func ofWhatWasToBeRemovedOnlyWhatTheServerRemovedGoes() async throws {
    try await place { _ in answers([("a", nil), ("b", "no_permission")]) } _: { p in
      try await p.album("album", ["a", "b", "c"])
      let result = await p.albums.remove([remoteId("a"), remoteId("b")], from: remoteId("album")).value
      #expect(result.removed == [remoteId("a")] && Set(result.failed.keys) == [remoteId("b")])
      #expect(p.server.lines.first?.hasPrefix("DELETE albums/\(uuid("album"))/assets") == true)
      #expect(try await p.count(.remoteAlbumAsset) == 2)
    }
  }

  @Test func removingAsksForASyncThatNobodyWaitsForAndOnlyIfSomethingWent() async throws {
    try await place { request in
      if ids(request) == [uuid("a")] { return answers([("a", nil)]) }
      throw AppError.forbidden
    } _: { p in
      try await p.album("album", ["a", "b"])
      _ = await p.albums.remove([remoteId("b")], from: remoteId("album")).value
      #expect(p.syncsAsked == 0)
      _ = await p.albums.remove([remoteId("a")], from: remoteId("album")).value
      #expect(p.syncsAsked == 1)
    }
  }
}

/// `remote_album_service_test.dart` and what changes of albums do besides.
struct AlbumChangesTests {
  private static let made = #"{"id":"\#(uuid("new"))","albumName":"Alps","createdAt":"2024-01-01T00:00:00.000Z","albumThumbnailAssetId":null}"#

  @Test func aNewAlbumIsThereAtOnceAndWhatIsOnThisDeviceFollows() async throws {
    try await place { _ in Data(Self.made.utf8) } _: { p in
      let result = await p.albums.start(
        .create(name: " Alps ", description: " ", assets: [remoteId("a")], device: [DeviceKey("here")])
      ).value
      #expect(result.error == nil && result.created == remoteId("new") && result.notUploading == 0)
      #expect(p.server.lines == ["POST albums {\"albumName\":\"Alps\",\"assetIds\":[\"\(uuid("a"))\"]}"], "an empty description is not sent")
      p.uploads.taken.withLock { #expect($0.map(\.0) == [.album(remoteId("new"))]) }
      let count = try await p.count(.remoteAlbum)
      #expect(count == 1)
      #expect(p.syncsAsked == 1)
    }
  }

  @Test func whatCannotBeReadIsMadeAllTheSameAndUploadsNothingByItself() async throws {
    try await place { _ in Data("<html>".utf8) } _: { p in
      let result = await p.albums.start(.create(name: "Alps", device: [DeviceKey("here")])).value
      #expect(result.error == nil && result.created == nil && result.notUploading == 1)
      #expect(p.uploads.taken.withLock { $0.isEmpty })
      #expect(p.syncsAsked == 1)
    }
  }

  @Test func aRefusalChangesNothingHereAndIsToldInTheServersWords() async throws {
    let changes: [AlbumChange] = [
      .create(name: "x"), .edit(remoteId("album"), AlbumEdit(name: "x")), .edit(remoteId("album"), AlbumEdit(isPinned: true)),
      .delete(remoteId("album")), .leave(remoteId("album")),
      .addUsers(remoteId("album"), [remoteId("ben")]), .removeUser(remoteId("album"), remoteId("anna")),
      .unlink(space: remoteId("space"), album: remoteId("album")),
    ]
    for error in [AppError.validation("No"), .forbidden, .unreachable, .offline] {
      try await place { _ in throw error } _: { p in
        try await p.album("album", ["a"])
        try await p.db.write {
          try $0.upsert(.remoteAlbumUser, remoteId("album"), remoteId("anna"), "editor")
          try $0.upsert(.sharedSpaceAlbumLink, remoteId("space"), remoteId("album"), true, nil, nil, 0, 0)
        }
        let before = try await p.db.read { try $0.canonicalExport() }
        for change in changes {
          let result = await p.albums.start(change).value
          #expect("\(result.error.map { "\($0)" } ?? "none")" == "\(error)", "\(change.name)")
        }
        #expect(try await p.db.read { try $0.canonicalExport() } == before)
        // Where it was the server that said no, what is here may be old.
        let isServers = if case .validation = error { true } else if case .forbidden = error { true } else { false }
        #expect(p.syncsAsked == (isServers ? changes.count : 0))
      }
    }
  }

  /// `PATCH /albums/{id}` with `isPinned`, and the album is pinned here at once: the list puts it first without waiting for a sync.
  /// Unpinned, it goes back to its place.
  @Test func aPinnedAlbumIsPinnedHereAtOnceAndLeadsTheList() async throws {
    try await place { _ in Data("{}".utf8) } _: { p in
      for name in ["a", "b", "c"] { try await p.album(name) }
      func listed() async throws -> [String] {
        try await within(20) {
          for await now in p.albums.albums() { if case let .ready(all) = now { return sortAlbums(all, AlbumSort(.title)).map(\.name) } }
          throw TookTooLong()
        }
      }
      #expect(try await listed() == ["a", "b", "c"])
      #expect(await p.albums.start(.edit(remoteId("c"), AlbumEdit(isPinned: true))).value.error == nil)
      #expect(p.server.lines == ["PATCH albums/\(uuid("c")) {\"isPinned\":true}"])
      #expect(try await p.text("SELECT group_concat(name) FROM remote_album WHERE is_pinned = 1") == "c")
      #expect(try await listed() == ["c", "a", "b"])
      #expect(await p.albums.start(.edit(remoteId("c"), AlbumEdit(isPinned: false))).value.error == nil)
      #expect(p.server.lines.last == "PATCH albums/\(uuid("c")) {\"isPinned\":false}")
      #expect(try await listed() == ["a", "b", "c"])
    }
  }

  @Test func whatSomebodyElseHasDoneAwayWithIsAsItWasToBe() async throws {
    try await place { _ in throw AppError.gone } _: { p in
      for name in ["deleted", "left"] { try await p.album(name, ["a"]) }
      #expect(await p.albums.start(.delete(remoteId("deleted"))).value.error == nil)
      #expect(await p.albums.start(.leave(remoteId("left"))).value.error == nil)
      #expect(try await p.count(.remoteAlbum) == 0)
      let edit = await p.albums.start(.edit(remoteId("other"), AlbumEdit(name: "x"))).value
      if case .gone = edit.error {} else { Issue.record("an edit of nothing") }
    }
  }

  @Test func changesOfOneAlbumComeInTheirOrderAndOfAnotherAtOnce() async throws {
    let begun = Mutex<[String]>([]), open = Mutex<CheckedContinuation<Void, Never>?>(nil)
    try await place { request in
      let what = request.body.map { String(decoding: $0, as: UTF8.self) } ?? ""
      begun.withLock { $0.append(what) }
      if what.contains("first") { await withCheckedContinuation { c in open.withLock { $0 = c } } }
      return Data("{}".utf8)
    } _: { p in
      for name in ["one", "two"] { try await p.album(name) }
      let first = p.albums.start(.edit(remoteId("one"), AlbumEdit(name: "first")))
      let again = p.albums.start(.edit(remoteId("one"), AlbumEdit(name: "first")))
      let second = p.albums.start(.edit(remoteId("one"), AlbumEdit(name: "second")))
      let other = p.albums.start(.edit(remoteId("two"), AlbumEdit(name: "other")))
      #expect(await other.value.error == nil)
      while open.withLock({ $0 == nil }) { try await Task.sleep(for: .milliseconds(1)) }
      #expect(begun.withLock { !$0.contains { $0.contains("second") } })
      open.withLock { $0 }?.resume()
      for task in [first, again, second] { #expect(await task.value.error == nil) }
      #expect(begun.withLock { $0.filter { $0.contains("first") }.count } == 1, "the very same thing is under way already")
      #expect(try await p.text("SELECT name FROM remote_album WHERE name LIKE '%second%'") == "second")
    }
  }

  @Test func nothingIsWrittenOfASessionThatEnded() async throws {
    let open = Mutex<CheckedContinuation<Void, Never>?>(nil)
    try await place { _ in
      await withCheckedContinuation { c in open.withLock { $0 = c } }
      return Data(Self.made.utf8)
    } _: { p in
      let task = p.albums.start(.create(name: "Alps"))
      while open.withLock({ $0 == nil }) { try await Task.sleep(for: .milliseconds(1)) }
      let out = Task { try await p.sessions.signOut() }
      while case .active = p.sessions.state.value { try await Task.sleep(for: .milliseconds(1)) }
      open.withLock { $0 }?.resume()
      let result = await task.value
      if case .unauthorized = result.error {} else { Issue.record("\(String(describing: result.error))") }
      try await out.value
      #expect(try await p.count(.remoteAlbum) == 0)
      #expect(await p.albums.start(.delete(remoteId("album"))).value.error != nil, "and nobody asks for anything after it")
      #expect(p.server.requests.count == 1)
    }
  }
}

/// Every change against what the real servers answered, as Android recorded it (`gallery-android/tools/record_collections.py`): the
/// app sends what they took, reads what they said, and says of what they refused why.
struct AlbumContractTests {
  private struct Recorded: Sendable {
    let name: String, method: String, path: String, body: J?, status: Int, answer: J?
  }

  private static func load(_ server: String) -> (all: [Recorded], ids: [String: RemoteId]) {
    let folder = Repo.root.appendingPathComponent("gallery-ios/fixtures/albums_contract/\(server)")
    let files = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
    var all: [Recorded] = []
    for file in files.sorted() where file != "world.json" && file.hasSuffix(".json") {
      let json = Repo.json("gallery-ios/fixtures/albums_contract/\(server)/\(file)")
      guard let request = json["request"], let response = json["response"] else { continue }
      all.append(Recorded(
        name: String(file.dropFirst(4).dropLast(5)), method: request["method"]?.string ?? "", path: request["path"]?.string ?? "",
        body: request["body"], status: Int(response["status"]?.double ?? 0), answer: response["body"]
      ))
    }
    let world = Repo.json("gallery-ios/fixtures/albums_contract/\(server)/world.json")
    return (all, world.fields.compactMapValues { $0.string.flatMap { RemoteId($0) } })
  }

  /// Times are compared as times: whether a fraction of nothing is written is nobody's business.
  private static func same(_ sent: J?, _ recorded: J?) -> Bool {
    func plain(_ body: J?) -> J? {
      guard var body, let time = body["createdAt"]?.string else { return body }
      body["createdAt"] = .text("\(parseTime(time) ?? -1)")
      return body
    }
    return plain(sent) == plain(recorded)
  }

  private static func transport(_ all: [Recorded], strays: Holder<[String]>, served: Holder<[String]>) -> @Sendable (ApiRequest) async throws -> Data {
    { request in
      let body = request.body.flatMap { try? J(parsing: $0) }, path = "/api/" + request.path.joined(separator: "/")
      let name = served.value.count
      guard let one = all.first(where: { $0.method == request.method && $0.path == path && same(body, $0.body) && !served.value.contains($0.name) })
      else {
        strays.change { $0.append("\(name): \(request.method) \(path) \(body?.json ?? "")") }
        throw AppError.bug(CancellationError())
      }
      served.change { $0.append(one.name) }
      switch one.status {
      case 200..<300: return Data((one.answer?.json ?? "").utf8)
      case 403: throw AppError.forbidden
      case 404: throw AppError.gone
      default: throw AppError.validation(one.answer?["message"]?.string)
      }
    }
  }

  @Test(arguments: ["gallery", "immich", "old"])
  func everyChange(_ server: String) async throws {
    let (all, ids) = Self.load(server)
    #expect(all.count == 26)
    @Sendable func id(_ name: String) throws -> RemoteId { try #require(ids[name]) }
    let album = try id("album"), ben = try id("ben"), eve = try id("eve"), bens = try id("bensAlbum"), stranger = try id("stranger")
    let a = try id("a"), b = try id("b"), others = try id("bens"), me = try id("me"), described = try id("described")
    let strays = Holder<[String]>([]), served = Holder<[String]>([])
    let p = try await Place(viewer: me, Self.transport(all, strays: strays, served: served))
    try await p.db.write { tx in
      try tx.upsert(.remoteAlbum, bens, "Ben's", "", 0, 0, nil, true, false, "desc")
      try tx.upsert(.remoteAlbumUser, bens, ben, "owner")
      try tx.upsert(.remoteAlbumUser, bens, me, "viewer")
    }
    func run(_ change: AlbumChange) async -> AlbumResult { await p.albums.start(change).value }
    func refusal(_ change: AlbumChange) async -> String? {
      if case let .validation(text) = await run(change).error { text } else { nil }
    }
    /// Fails rather than waits for an album that never comes.
    func details() async throws -> AlbumDetails {
      try await within(20) {
        for await now in p.albums.album(album) { if let now { return now } }
        throw TookTooLong()
      }
    }

    #expect(await run(.create(name: "  Alps ", assets: [a])).created == album)
    #expect(await run(.create(name: "Empty", description: "of snow")).created == ids["described"])
    #expect(await run(.edit(album, AlbumEdit(name: "Alps 2024 "))).error == nil)
    #expect(await run(.edit(album, AlbumEdit(description: "in winter"))).error == nil)
    #expect(try await details().album.description == "in winter")
    #expect(await run(.edit(album, AlbumEdit(description: " "))).error == nil)
    let date = try #require(parseTime("2020-05-06T07:08:09Z"))
    let dated = await run(.edit(album, AlbumEdit(createdAt: date)))
    if server == "gallery" {
      #expect(dated.error == nil)
      #expect(try await details().album.createdAt == date)
    } else {
      // They take it and leave it out.
      if case .unsupported = dated.error {} else { Issue.record("\(server) \(String(describing: dated.error))") }
      #expect(try await details().album.createdAt != date, "nothing here claims what the server left out")
    }
    #expect(await run(.edit(album, AlbumEdit(order: .oldestFirst))).error == nil)
    #expect(await run(.edit(album, AlbumEdit(isActivityEnabled: false))).error == nil)
    #expect(await run(.edit(album, AlbumEdit(cover: a))).error == nil)
    #expect(await refusal(.edit(album, AlbumEdit(cover: others))) == "Invalid album thumbnail")
    let added = await p.albums.add([a, b, others, stranger].enumerated().compactMap { AssetRef(row: RowKey(low: Int64($0)), remote: $1) }, to: album).value
    #expect(added.added == [b] && added.already == [a] && Set(added.failed.keys) == [others, stranger])
    #expect(await run(.addUsers(album, [ben, eve])).error == nil)
    #expect(await refusal(.addUsers(album, [stranger])) == "Invalid user")
    #expect(await run(.removeUser(album, eve)).error == nil)
    #expect(await refusal(.removeUser(album, eve)) == "Album not shared with user")
    #expect(await refusal(.leave(album)) == "Cannot remove the last album owner")
    #expect(await refusal(.edit(stranger, AlbumEdit(name: "No"))) == "Not found or no album.update access")
    #expect(await refusal(.delete(stranger)) == "Not found or no album.delete access")
    let removed = await p.albums.remove([b, stranger], from: album).value
    #expect(removed.removed == [b] && Set(removed.failed.keys) == [stranger])
    let refused = await p.albums.add([try #require(AssetRef(row: RowKey(low: 9), remote: a))], to: bens).value
    if case let .validation(text) = refused.error { #expect(text == "Not found or no albumAsset.create access") } else { Issue.record("a viewer's add") }
    #expect(await refusal(.edit(bens, AlbumEdit(name: "Mine"))) == "Not found or no album.update access")
    #expect(await run(.leave(bens)).error == nil)

    if server == "gallery" {
      let links = try await p.albums.spaceLinks(of: album)
      #expect(links == [AlbumSpaceLink(space: try id("space"), name: "The family", showsInTimeline: true)])
    } else if server == "immich" {
      #expect(try await p.albums.spaceLinks(of: album).isEmpty, "stock Immich has none")
    } else {
      _ = try await p.albums.spaceLinks(of: album)
    }
    if server != "immich" {
      let space = try id("space")
      #expect(await run(.unlink(space: space, album: album)).error == nil)
      #expect(await run(.unlink(space: space, album: album)).error == nil, "it is as it was to be")
    }
    #expect(await run(.delete(described)).error == nil)

    #expect(strays.value == [])
    let left = Set(all.map(\.name)).subtracting(served.value)
    #expect(left == (server == "immich" ? ["unlink", "unlink-again"] : []))
    let now = try await details()
    #expect(now.album.name == "Alps 2024" && now.album.order == .oldestFirst && !now.album.isActivityEnabled && now.album.description == "")
    #expect(try await p.text("SELECT group_concat(role) FROM remote_album_user WHERE user_id <> (SELECT user_id FROM account)") == "editor")
    #expect(try await p.count(.remoteAlbum) == 1, "left and deleted ones are gone")
    await p.db.close()
  }
}
