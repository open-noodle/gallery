import CoreAPI
@testable import CoreDB
@testable import CoreHTTP
import CoreModel
@testable import CoreSync
import Foundation
import Synchronization
import Testing

/// A server by hand.
private final class ByHand: HTTPTransport {
  private let seen = Mutex<[ApiRequest]>([])
  private let answer: @Sendable (ApiRequest) async throws -> Data
  init(_ answer: @escaping @Sendable (ApiRequest) async throws -> Data) { self.answer = answer }

  func execute(_ request: ApiRequest) async throws -> Data {
    seen.withLock { $0.append(request) }
    return try await answer(request)
  }

  var requests: [ApiRequest] { seen.withLock { $0 } }
}

/// Spaces, albums and the albums of spaces over one database and one server, as the app wires them.
private final class AlbumPlace: Sendable {
  let folder = Folder()
  let db: CoreDatabase
  let sessions: SessionManager
  let session: Session
  let changes = Shared(0)
  let spaces: SyncedSpaces
  let albums: SyncedAlbums
  let port: SyncedSpaceAlbums
  let server: ByHand

  init(viewer: RemoteId, _ answer: @escaping @Sendable (ApiRequest) async throws -> Data) async throws {
    let db = try await CoreDatabase.open(path: folder.url.appendingPathComponent("core.sqlite").path, durability: .none)
    let sessions = try await SessionManager.restore(KeptSession(), hooks: [clearSyncedData(db, DatabaseServerCache(db))]) { Issue.record($0) }
    let session = try await Rig.signIn(sessions, "\(viewer)", "http://server.test/api")
    try await db.write { try $0.startSession(session) }
    let server = ByHand(answer), log = FileLog(folder: folder.url.appendingPathComponent("log"), redactor: Redactor())
    spaces = SyncedSpaces(sessions, db, log: log, now: { 1_000 }, transport: { _ in server }) { [changes] in changes.change { $0 += 1 } }
    albums = SyncedAlbums(sessions, db, log: log, transport: { _ in server }) { [changes] in changes.change { $0 += 1 } }
    port = SyncedSpaceAlbums(spaces, albums: albums)
    self.db = db
    self.sessions = sessions
    self.session = session
    self.server = server
  }

  /// Every row of the tables of the albums of spaces, as text: a refusal must leave them as they were.
  func everything(_ tables: [String] = spaceTables) async throws -> String {
    try await db.read { sql in
      var out: [String] = []
      for table in tables {
        out += try sql.query("SELECT * FROM \(table)") { row in (0..<8).map { row.isNull($0) ? "-" : "\(row.long($0))/\(row.text($0))" }.joined(separator: ",") }
          .map { "\(table): \($0)" }
      }
      return out.sorted().joined(separator: "\n")
    }
  }

  static let spaceTables = ["shared_space_album", "shared_space_album_asset", "shared_space_album_link", "shared_space_album_folder", "shared_space_album_hidden"]

  func content(_ space: RemoteId) async throws -> SpaceAlbumsContent {
    let viewer = session.account.userId
    return try await db.read { try $0.spaceAlbums(space, viewer: viewer) }
  }
}

private func json(_ value: Any) -> Data { (try? JSONSerialization.data(withJSONObject: value)) ?? Data() }

private func asset(_ id: RemoteId, owner: RemoteId, local: String) -> RemoteAssetRow {
  var row = RemoteAssetRow(
    id: id, ownerId: owner, checksum: Data("\(id)".utf8), name: "a.jpg", type: "image", visibility: "timeline", createdAt: 1, updatedAt: 1
  )
  row.localDateTime = Int64((try! Date.ISO8601FormatStyle().parse(local).timeIntervalSince1970) * 1000)
  return row
}

/// Every call the album screens of a space make, for every space role and somebody outside it, as the album's owner and as nobody
/// of it, against a server that answers as Gallery's does. The server's rules are written here from `shared-space.service.ts` and
/// `access-grants.ts`; the app's offer comes from the policy, and the two must agree. A refusal writes nothing.
struct SpaceAlbumCallMatrixTests {
  private enum Call: CaseIterable {
    case link, createAlbum, unlink, showInSpace, showInMyTimeline, createFolder, renameFolder, moveFolder, deleteFolder, moveAlbum, addPhotos, removePhotos

    var control: SpaceAlbumOperation {
      switch self {
      case .link: .link
      case .createAlbum: .createAlbum
      case .unlink: .unlink
      case .showInSpace: .showInSpace
      case .showInMyTimeline: .showInMyTimeline
      case .createFolder, .renameFolder, .moveFolder, .deleteFolder: .manageFolders
      case .moveAlbum: .moveAlbum
      case .addPhotos: .addPhotos
      case .removePhotos: .removePhotos
      }
    }
  }

  /// Space owner, editor, viewer, not a member; in each, the album's owner, then nobody of it. `a` the server does it.
  private static let server: [Call: String] = [
    .link: "a- a- -- --",
    .createAlbum: "aa aa -- --",
    .unlink: "aa aa a- --",
    .showInSpace: "aa aa -- --",
    .showInMyTimeline: "aa aa aa --",
    .createFolder: "aa aa -- --",
    .renameFolder: "aa aa -- --",
    .moveFolder: "aa aa -- --",
    .deleteFolder: "aa aa -- --",
    .moveAlbum: "aa aa -- --",
    .addPhotos: "aa aa a- --",
    .removePhotos: "aa aa a- --",
  ]

  private static let roles: [SpaceRole?] = [.owner, .editor, .viewer, nil]
  private static let albumRoles: [AlbumRole?] = [.owner, nil]

  @Test func everyCallOfEveryRoleIsOfferedExactlyWhereTheServerTakesItAndARefusalWritesNothing() async throws {
    #expect(Set(Self.server.keys) == Set(Call.allCases))
    let viewer = remoteId("viewer"), creator = remoteId("creator"), space = remoteId("space"), linked = remoteId("linked")
    let fresh = remoteId("fresh"), made = remoteId("made"), there = remoteId("there"), mine = remoteId("mine")
    let trips = remoteId("trips"), year = remoteId("year"), newFolder = remoteId("newFolder")
    let context = SpaceContext(Capabilities([.sharedSpaces, .spaceAlbums, .spaceAlbumFolders, .spaceAlbumHiding], loaded: true))
    for (s, role) in Self.roles.enumerated() {
      for (a, albumRole) in Self.albumRoles.enumerated() {
        for call in Call.allCases {
          let cells = Array(Self.server[call]!.replacingOccurrences(of: " ", with: ""))
          let allows = cells[s * 2 + a] == "a"
          let at = "\(call) as \(String(describing: role)), album \(String(describing: albumRole))"
          let p = try await AlbumPlace(viewer: viewer) { request in
            let path = request.path.joined(separator: "/")
            // Making an album is anybody's; linking it is the space's to allow.
            if request.method == "POST", path == "albums" {
              return json(["id": "\(made)", "albumName": "New", "createdAt": "2026-01-01T00:00:00Z"])
            }
            if !allows { throw role == nil ? AppError.forbidden : AppError.validation("Insufficient role") }
            switch (request.method, path) {
            case ("POST", "shared-spaces/\(space)/album-folders"): return json(["id": "\(newFolder)", "name": "New", "createdAt": "2026-01-01T00:00:00Z"])
            case ("PUT", "albums/\(linked)/assets"): return json([["id": "\(mine)", "success": true]])
            case ("DELETE", "albums/\(linked)/assets"): return json([["id": "\(there)", "success": true]])
            default: return Data()
            }
          }
          try await p.db.write { tx in
            try tx.upsert(.sharedSpace, space, "Space", nil, nil, creator, nil, nil, true, true, nil, 0, 0)
            try tx.upsert(.sharedSpaceMember, space, creator, "owner", 0, true)
            if let role { try tx.upsert(.sharedSpaceMember, space, viewer, role.rawValue, 0, true) }
            for album in [linked, fresh] {
              try tx.upsert(.remoteAlbum, album, "Album", "", 0, 0, nil, true, false, "desc")
              try tx.upsert(.remoteAlbumUser, album, albumRole == .owner ? viewer : creator, "owner")
            }
            try tx.upsert(.sharedSpaceAlbum, linked, "Album", nil, nil, 0, 0, true, "desc")
            try tx.upsert(.sharedSpaceAlbumLink, space, linked, true, nil, creator, 0, 0)
            try tx.upsert(.sharedSpaceAlbumAsset, linked, there)
            try tx.upsert(.sharedSpaceAlbumFolder, trips, space, nil, "Trips", 0, 0)
            try tx.upsert(.sharedSpaceAlbumFolder, year, space, trips, "2024", 0, 0)
          }

          // What the app offers, from what it has read.
          let shown = try #require(try await p.content(space).albums.first { $0.id == linked })
          let spaceRole = try await p.db.read { try $0.spaces(p.session.account, only: space).first?.role }
          let target = call == .link ? albumRole : shown.role
          var offered = spaceAlbumAccess(call.control, spaceRole, album: target, context) == .allowed
          if call == .link { offered = offered && mayLinkAlbum(albumRole) }
          #expect(offered == allows, "offered: \(at)")

          let before = try await p.everything()
          let ports = p.port
          func run(_ change: SpaceAlbumChange) async -> SpaceAlbumResult { await ports.start(change).value }
          var result: SpaceAlbumResult
          switch call {
          case .link: result = await run(.link(space, albums: [fresh], folder: trips))
          case .createAlbum: result = await run(.createAlbum(space, name: "New", folder: year))
          case .unlink: result = await run(.unlink(space, album: linked))
          case .showInSpace: result = await run(.showInSpace(space, album: linked, false))
          case .showInMyTimeline: result = await run(.showInMyTimeline(space, album: linked, false))
          case .createFolder: result = await run(.createFolder(space, name: "New", parent: trips))
          case .renameFolder: result = await run(.renameFolder(space, folder: year, name: "2025"))
          case .moveFolder: result = await run(.moveFolder(space, folder: year, parent: nil))
          case .deleteFolder: result = await run(.deleteFolder(space, folder: trips))
          case .moveAlbum: result = await run(.moveAlbum(space, album: linked, folder: year))
          case .addPhotos: result = SpaceAlbumResult(error: await ports.add([AssetRef(row: RowKey(low: 1), remote: mine)!], to: linked, in: space).value.error)
          case .removePhotos: result = SpaceAlbumResult(error: await ports.remove([there], from: linked).value.error)
          }
          let after = try await p.everything()
          if allows {
            #expect(result.error == nil, "done: \(at)")
            #expect(before != after, "written at once: \(at)")
          } else {
            #expect(result.error != nil, "refused: \(at)")
            #expect(before == after, "nothing written: \(at)")
          }
          if call == .createAlbum, !allows { #expect(result.wasMade, "the album that was made is said to be there: \(at)") }
          await p.db.close()
        }
      }
    }
  }
}

/// What is read and written of the albums of a space: `space_album_repository_test.dart`, `space_album_actions_test.dart`.
struct SpaceAlbumChangesTests {
  private let viewer = remoteId("viewer"), space = remoteId("space")

  @Test func aSpacesAlbumsComeWithTheirFolderCountDaysCoverAndTheViewersRoleInEach() async throws {
    let p = try await AlbumPlace(viewer: viewer) { _ in Data() }
    let one = remoteId("one"), two = remoteId("two"), trips = remoteId("trips"), a = remoteId("a"), b = remoteId("b"), c = remoteId("c")
    try await p.db.write { [viewer, space] tx in
      try tx.upsertAssets(
        [asset(a, owner: viewer, local: "2024-03-01T23:30:00Z"), asset(b, owner: viewer, local: "2024-05-02T08:00:00Z"),
         { var row = asset(c, owner: viewer, local: "2025-01-01T00:00:00Z"); row.visibility = "locked"; return row }()],
        viewer: viewer, now: 0, zone: TimeZone(identifier: "UTC")!
      )
      try tx.upsert(.sharedSpaceAlbum, one, "One", "the first", nil, 10, 20, true, "desc")
      try tx.upsert(.sharedSpaceAlbum, two, "Two", nil, nil, 30, 40, true, "desc")
      try tx.upsert(.sharedSpaceAlbumLink, space, one, false, trips, nil, 100, 100)
      try tx.upsert(.sharedSpaceAlbumLink, space, two, true, nil, nil, 200, 200)
      for photo in [a, b, c] { try tx.upsert(.sharedSpaceAlbumAsset, one, photo) }
      try tx.upsert(.remoteAlbumUser, one, viewer, "editor")
      try tx.upsert(.sharedSpaceAlbumFolder, trips, space, nil, "Trips", 0, 0)
      try tx.upsert(.sharedSpaceAlbumFolder, remoteId("elsewhere"), remoteId("other"), nil, "Other", 0, 0)
    }
    let content = try await p.content(space)
    let first = try #require(content.albums.first { $0.id == one }), second = try #require(content.albums.first { $0.id == two })
    #expect(first.name == "One" && first.description == "the first" && !first.showsInSpace && first.folder == trips && first.linkedAt == 100)
    #expect(first.photos == 2, "a locked photo is never counted")
    #expect(first.firstDay == Int64(19783) * 86_400_000 && first.lastDay == Int64(19845) * 86_400_000, "the day, not the time")
    #expect(first.cover != nil && first.role == .editor)
    #expect(second.photos == 0 && second.firstDay == nil && second.cover == nil && second.role == nil && second.showsInSpace)
    #expect(content.folders == [SpaceAlbumFolder(id: trips, name: "Trips")], "another space's folders are not this one's")
    await p.db.close()
  }

  /// #1461: what `updateAlbumTimelineForMember` takes, and what the page and the timeline read at once, before any sync.
  @Test func hidingAnAlbumFromTheViewersTimelineIsAskedOfTheServerAndShownAtOnceForThemAlone() async throws {
    let viewer = remoteId("viewer"), other = remoteId("other"), space = remoteId("space"), album = remoteId("album"), photo = remoteId("photo")
    let p = try await AlbumPlace(viewer: viewer) { _ in Data() }
    try await p.db.write { tx in
      try tx.upsert(.sharedSpace, space, "Space", nil, nil, other, nil, nil, true, true, nil, 0, 0)
      try tx.upsert(.sharedSpaceMember, space, viewer, "viewer", 0, true)
      try tx.upsert(.sharedSpaceAlbum, album, "Album", nil, nil, 0, 0, true, "desc")
      try tx.upsert(.sharedSpaceAlbumLink, space, album, true, nil, other, 0, 0)
      try tx.upsert(.sharedSpaceAlbumAsset, album, photo)
      try tx.upsert(.sharedSpaceAlbumHidden, space, album, other)
      try tx.upsertAssets(
        [asset(photo, owner: other, local: "2026-01-01T00:00:00Z")], viewer: viewer, now: 0, zone: TimeZone(identifier: "UTC")!)
    }
    func hidden() async throws -> Bool? { try await p.content(space).albums.first?.isHiddenFromMyTimeline }
    func timeline() async throws -> Int {
      let account = p.session.account
      return try await p.db.read { try MainTimeline(account: account).snapshot($0, version: 1).count }
    }
    #expect(try await hidden() == false, "what another member hid is theirs")
    #expect(try await timeline() == 1)
    #expect(await p.port.start(.showInMyTimeline(space, album: album, false)).value.error == nil)
    #expect(try await hidden() == true)
    #expect(try await timeline() == 0)
    #expect(try await p.content(space).albums.first?.showsInSpace == true, "the space's photos stay")
    #expect(await p.port.start(.showInMyTimeline(space, album: album, true)).value.error == nil)
    #expect(try await hidden() == false)
    #expect(try await timeline() == 1)
    #expect(try await p.db.read { try $0.long("SELECT count(*) FROM shared_space_album_hidden") } == 1, "the other member's stays")
    #expect(p.server.requests.map(\.method) == ["PATCH", "PATCH"])
    #expect(p.server.requests.allSatisfy { $0.path == ["shared-spaces", "\(space)", "albums", "\(album)", "me", "timeline"] })
    #expect(p.server.requests.map { String(decoding: $0.body ?? Data(), as: UTF8.self) } == [#"{"showInTimeline":false}"#, #"{"showInTimeline":true}"#])
    await p.db.close()
  }

  @Test func aLinkTakesTheViewersAlbumWithItsPhotosAtOnceAndALinkAgainOnlyMovesIt() async throws {
    let p = try await AlbumPlace(viewer: viewer) { _ in Data() }
    let album = remoteId("album"), folder = remoteId("folder"), photo = remoteId("photo")
    try await p.db.write { [viewer] tx in
      try tx.upsert(.remoteAlbum, album, "Mine", "", 5, 6, nil, true, false, "desc")
      try tx.upsert(.remoteAlbumUser, album, viewer, "owner")
      try tx.upsert(.remoteAlbumAsset, album, photo)
    }
    #expect(await p.port.start(.link(space, albums: [album])).value.linked == [album])
    var content = try await p.content(space)
    #expect(content.albums.map(\.id) == [album] && content.albums.first?.folder == nil && content.albums.first?.role == .owner)
    #expect(try await p.everything(["shared_space_album_asset"]).contains("shared_space_album_asset"), "its photos come with it")
    #expect(await p.port.start(.link(space, albums: [album], folder: folder)).value.error == nil)
    content = try await p.content(space)
    #expect(content.albums.first?.folder == folder)
    let query = p.server.requests.last?.query.first
    #expect(query?.0 == "folderId" && query?.1 == ["\(folder)"], "the place goes with the link")
    #expect(p.server.requests.first?.query.isEmpty == true, "no folder is no query: the server refuses a null")
    await p.db.close()
  }

  @Test func severalLinksStopAtTheFirstRefusal() async throws {
    let refused = remoteId("refused")
    let p = try await AlbumPlace(viewer: viewer) { request in
      if request.path.contains("\(refused)") { throw AppError.validation("Not found or no album.update access") }
      return Data()
    }
    let result = await p.port.start(.link(space, albums: [remoteId("a"), refused, remoteId("c")])).value
    #expect(result.linked == [remoteId("a")] && result.error != nil)
    #expect(p.server.requests.count == 2)
    #expect(p.changes.value == 1, "a refusal of one asks for a sync: what is here may be old")
    await p.db.close()
  }

  @Test func deletingAFolderPutsWhatWasDirectlyInItOneLevelUpAndKeepsTheRest() async throws {
    let p = try await AlbumPlace(viewer: viewer) { _ in Data() }
    let top = remoteId("top"), middle = remoteId("middle"), child = remoteId("child"), grandchild = remoteId("grandchild")
    let inMiddle = remoteId("inMiddle"), inChild = remoteId("inChild")
    try await p.db.write { [space] tx in
      try tx.upsert(.sharedSpaceAlbumFolder, top, space, nil, "Top", 0, 0)
      try tx.upsert(.sharedSpaceAlbumFolder, middle, space, top, "Middle", 0, 0)
      try tx.upsert(.sharedSpaceAlbumFolder, child, space, middle, "Child", 0, 0)
      try tx.upsert(.sharedSpaceAlbumFolder, grandchild, space, child, "Grandchild", 0, 0)
      for (album, folder) in [(inMiddle, middle), (inChild, child)] {
        try tx.upsert(.sharedSpaceAlbum, album, "A", nil, nil, 0, 0, true, "desc")
        try tx.upsert(.sharedSpaceAlbumLink, space, album, true, folder, nil, 0, 0)
      }
    }
    #expect(await p.port.start(.deleteFolder(space, folder: middle)).value.error == nil)
    let content = try await p.content(space)
    let parents = Dictionary(uniqueKeysWithValues: content.folders.map { ($0.id, $0.parent) })
    #expect(parents.count == 3 && parents[child] == top && parents[grandchild] == child)
    #expect(content.albums.first { $0.id == inMiddle }?.folder == top && content.albums.first { $0.id == inChild }?.folder == child)
    await p.db.close()
  }

  @Test func aNewAlbumWhoseLinkFailsIsSaidToBeMade() async throws {
    let made = remoteId("made")
    let p = try await AlbumPlace(viewer: viewer) { request in
      if request.method == "POST" { return json(["id": "\(made)", "albumName": "New", "createdAt": "2026-01-01T00:00:00Z"]) }
      throw AppError.unreachable
    }
    let result = await p.port.start(.createAlbum(space, name: "New")).value
    #expect(result.error != nil && result.wasMade && result.created == made)
    #expect(try await p.everything(["remote_album"]).contains("remote_album"), "the album is the viewer's, there")
    #expect(try await p.everything() == "", "and not in the space")
    await p.db.close()
  }

  @Test func whatSomebodyElseUnlinkedAlreadyIsAsItWasToBe() async throws {
    let p = try await AlbumPlace(viewer: viewer) { _ in throw AppError.gone }
    let album = remoteId("album")
    try await p.db.write { [space] tx in try tx.upsert(.sharedSpaceAlbumLink, space, album, true, nil, nil, 0, 0) }
    #expect(await p.port.start(.unlink(space, album: album)).value.error == nil)
    #expect(try await p.everything(["shared_space_album_link"]) == "")
    await p.db.close()
  }

  @Test func aBlankOrTooLongFolderNameIsNeverSent() async throws {
    let p = try await AlbumPlace(viewer: viewer) { _ in Data() }
    for name in ["  ", String(repeating: "x", count: 129)] {
      if case .validation = await p.port.start(.createFolder(space, name: name)).value.error {} else { Issue.record("refused here: \(name.count)") }
      if case .validation = await p.port.start(.renameFolder(space, folder: remoteId("f"), name: name)).value.error {} else { Issue.record("rename") }
    }
    #expect(p.server.requests.isEmpty)
    _ = await p.port.start(.createFolder(space, name: "  Trips  ")).value
    #expect(String(decoding: p.server.requests.first?.body ?? Data(), as: UTF8.self) == #"{"name":"Trips"}"#, "trimmed, as the server keeps it")
    await p.db.close()
  }

  @Test func theLinkPickerOffersTheViewersAlbumsNotInTheSpaceByName() async throws {
    let p = try await AlbumPlace(viewer: viewer) { _ in Data() }
    let other = remoteId("other")
    try await p.db.write { [viewer, space] tx in
      for (n, name, owner, role) in [("a", "b album", viewer, "owner"), ("b", "A album", other, "editor"), ("c", "seen", other, "viewer"), ("d", "linked", viewer, "owner")] {
        try tx.upsert(.remoteAlbum, remoteId(n), name, "", 0, 0, nil, true, false, "desc")
        try tx.upsert(.remoteAlbumUser, remoteId(n), owner, "owner")
        if owner != viewer { try tx.upsert(.remoteAlbumUser, remoteId(n), viewer, role) }
      }
      try tx.upsert(.sharedSpaceAlbumLink, space, remoteId("d"), true, nil, nil, 0, 0)
    }
    #expect(try await p.port.linkable(into: space).map(\.name) == ["A album", "b album"])
    await p.db.close()
  }

  @Test func withoutASessionNothingIsAskedOrWritten() async throws {
    let p = try await AlbumPlace(viewer: viewer) { _ in Data() }
    try await p.sessions.signOut()
    #expect(await p.port.start(.createFolder(space, name: "X")).value.error != nil)
    #expect(await p.port.start(.link(space, albums: [remoteId("a")])).value.error != nil)
    #expect(p.server.requests.isEmpty)
    await p.db.close()
  }
}

/// Every call against what the real servers answered, as Android recorded it (`gallery-android/tools/record_collections.py`): the app
/// sends what they took, reads what they said, and names what they refused. 5.1 has no folders; stock Immich has no spaces.
struct SpaceAlbumContractTests {
  private struct Recorded: Sendable {
    let name: String, method: String, path: String, query: [String: String], body: J?, status: Int, answer: J?
  }

  private static func load(_ server: String) -> (all: [Recorded], ids: [String: RemoteId]) {
    let folder = Repo.root.appendingPathComponent("gallery-ios/fixtures/space_albums_contract/\(server)")
    let files = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
    var all: [Recorded] = []
    for file in files.sorted() where file != "world.json" && file.hasSuffix(".json") {
      let json = Repo.json("gallery-ios/fixtures/space_albums_contract/\(server)/\(file)")
      guard let request = json["request"], let response = json["response"] else { continue }
      all.append(Recorded(
        name: String(file.dropFirst(4).dropLast(5)), method: request["method"]?.string ?? "", path: request["path"]?.string ?? "",
        query: request["query"]?.fields.compactMapValues(\.string) ?? [:], body: request["body"], status: Int(response["status"]?.double ?? 0),
        answer: response["body"]
      ))
    }
    let world = Repo.json("gallery-ios/fixtures/space_albums_contract/\(server)/world.json")
    return (all, world.fields.compactMapValues { $0.string.flatMap { RemoteId($0) } })
  }

  /// A change is served once, and only to the very request that was recorded, its query too.
  private static func transport(_ all: [Recorded], strays: Holder<[String]>, served: Holder<[String]>) -> @Sendable (ApiRequest) async throws -> Data {
    { request in
      let body = request.body.flatMap { try? J(parsing: $0) }, path = "/api/" + request.path.joined(separator: "/")
      let query = Dictionary(request.query.map { ($0.0, $0.1.joined(separator: ",")) }) { a, _ in a }
      guard let one = all.first(where: {
        $0.method == request.method && $0.path == path && $0.query == query && (body ?? .null) == ($0.body ?? .null) && !served.value.contains($0.name)
      }) else {
        strays.change { $0.append("\(request.method) \(path) \(query) \(body?.json ?? "")") }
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

  @Test func everyChangeOfTheCurrentGallery() async throws {
    let (all, ids) = Self.load("gallery")
    #expect(all.count == 17)
    @Sendable func id(_ name: String) throws -> RemoteId { try #require(ids[name]) }
    let me = try id("me"), space = try id("space"), album = try id("album"), described = try id("described"), bens = try id("bensAlbum")
    let folder = try id("folder"), nested = try id("nested"), deep = try id("deep")
    let strays = Holder<[String]>([]), served = Holder<[String]>([])
    let p = try await AlbumPlace(viewer: me, Self.transport(all, strays: strays, served: served))
    try await p.db.write { tx in
      for one in [album, described] {
        try tx.upsert(.remoteAlbum, one, "Album", "", 0, 0, nil, true, false, "desc")
        try tx.upsert(.remoteAlbumUser, one, me, "owner")
      }
    }
    func run(_ change: SpaceAlbumChange) async -> SpaceAlbumResult { await p.port.start(change).value }

    #expect(await run(.link(space, albums: [album])).linked == [album])
    let notMine = await run(.link(space, albums: [bens]))
    if case let .validation(text) = notMine.error { #expect(text == "Not found or no album.update access") } else { Issue.record("not mine") }
    #expect(await run(.createFolder(space, name: "Trips")).created == folder)
    #expect(await run(.createFolder(space, name: "2024", parent: folder)).created == nested)
    #expect(await run(.createFolder(space, name: "Trips")).problem == .nameTaken)
    #expect(await run(.createFolder(space, name: "eleven", parent: deep)).problem == .tooDeep)
    #expect(await run(.renameFolder(space, folder: nested, name: "2025")).error == nil)
    #expect(await run(.moveFolder(space, folder: folder, parent: nested)).error != nil, "not into its own child")
    #expect(await run(.moveFolder(space, folder: nested, parent: nil)).error == nil)
    #expect(await run(.moveAlbum(space, album: album, folder: folder)).error == nil)
    #expect(await run(.moveAlbum(space, album: album, folder: nil)).error == nil)
    #expect(await run(.link(space, albums: [described], folder: folder)).linked == [described])
    #expect(await run(.showInSpace(space, album: album, false)).error == nil)
    #expect(await run(.showInSpace(space, album: album, true)).error == nil)
    var content = try await p.content(space)
    #expect(content.folders.map(\.name).sorted() == ["2025", "Trips"] && content.folders.allSatisfy { $0.parent == nil })
    #expect(content.albums.first { $0.id == described }?.folder == folder)
    #expect(await run(.deleteFolder(space, folder: folder)).error == nil)
    #expect(await run(.unlink(space, album: album)).error == nil)
    #expect(await run(.unlink(space, album: album)).error == nil, "unlinked already is as it was to be")

    #expect(strays.value == [])
    #expect(Set(all.map(\.name)).subtracting(served.value).isEmpty)
    content = try await p.content(space)
    #expect(content.albums.map(\.id) == [described] && content.albums.first?.folder == nil, "out of the deleted folder, one level up")
    #expect(content.folders.map(\.name) == ["2025"])
    await p.db.close()
  }

  /// 5.1 links but has no folders: their calls fail and write nothing. The app never offers them there (`hasAlbumFolders`).
  @Test func anOlderGalleryLinksAndHasNoFolders() async throws {
    let (all, ids) = Self.load("old")
    let me = try #require(ids["me"]), space = try #require(ids["space"]), album = try #require(ids["album"]), folder = try #require(ids["folder"])
    let strays = Holder<[String]>([]), served = Holder<[String]>([])
    let p = try await AlbumPlace(viewer: me, Self.transport(all, strays: strays, served: served))
    #expect(await p.port.start(.link(space, albums: [album])).value.error == nil)
    let before = try await p.everything()
    for change in [SpaceAlbumChange.createFolder(space, name: "Trips"), .renameFolder(space, folder: folder, name: "2025"),
                   .moveFolder(space, folder: folder, parent: nil), .deleteFolder(space, folder: folder), .moveAlbum(space, album: album, folder: folder)] {
      #expect(await p.port.start(change).value.error != nil, "\(change.name)")
    }
    #expect(try await p.everything() == before)
    #expect(await p.port.start(.showInSpace(space, album: album, false)).value.error == nil)
    #expect(await p.port.start(.unlink(space, album: album)).value.error == nil)
    #expect(strays.value == [])
    await p.db.close()
  }

  @Test func stockImmichHasNoAlbumsInSpacesAndNothingIsWritten() async throws {
    let (all, ids) = Self.load("immich")
    let me = try #require(ids["me"]), space = try #require(ids["space"]), album = try #require(ids["album"])
    let strays = Holder<[String]>([]), served = Holder<[String]>([])
    let p = try await AlbumPlace(viewer: me, Self.transport(all, strays: strays, served: served))
    #expect(await p.port.start(.link(space, albums: [album])).value.error != nil)
    #expect(await p.port.start(.createFolder(space, name: "Trips")).value.error != nil)
    #expect(await p.port.start(.showInSpace(space, album: album, false)).value.error != nil)
    #expect(try await p.everything() == "")
    #expect(strays.value == [])
    await p.db.close()
  }
}
