import CoreAPI
@testable import CoreDB
@testable import CoreHTTP
import CoreModel
@testable import CoreSync
import Foundation
import Synchronization
import Testing

/// A server by hand.
private final class SpaceServerByHand: HTTPTransport {
  private let seen = Mutex<[ApiRequest]>([])
  private let answer: @Sendable (ApiRequest) async throws -> Data
  init(_ answer: @escaping @Sendable (ApiRequest) async throws -> Data) { self.answer = answer }

  func execute(_ request: ApiRequest) async throws -> Data {
    seen.withLock { $0.append(request) }
    return try await answer(request)
  }

  var requests: [ApiRequest] { seen.withLock { $0 } }
}

private final class TakenUploads: CollectionUploads {
  let taken = Mutex<[(CollectionTarget, [DeviceKey])]>([])
  func request(_ files: [DeviceKey], into target: CollectionTarget) async -> Set<DeviceKey> {
    taken.withLock { $0.append((target, files)) }
    return Set(files)
  }

  func pending(into _: CollectionTarget) -> AsyncStream<[PendingUpload]> { AsyncStream { $0.finish() } }
  func cancel(into _: CollectionTarget) async {}
  func clearFailed(into _: CollectionTarget) async {}
}

private final class SpacePlace: Sendable {
  let folder = Folder()
  let db: CoreDatabase
  let sessions: SessionManager
  let session: Session
  let changes = Shared(0)
  let spaces: SyncedSpaces
  let server: SpaceServerByHand
  let uploads = TakenUploads()

  init(viewer: RemoteId, _ answer: @escaping @Sendable (ApiRequest) async throws -> Data) async throws {
    let db = try await CoreDatabase.open(path: folder.url.appendingPathComponent("core.sqlite").path, durability: .none)
    let sessions = try await SessionManager.restore(KeptSession(), hooks: [clearSyncedData(db, DatabaseServerCache(db))]) { Issue.record($0) }
    let session = try await Rig.signIn(sessions, "\(viewer)", "http://server.test/api")
    try await db.write { try $0.startSession(session) }
    let server = SpaceServerByHand(answer), log = FileLog(folder: folder.url.appendingPathComponent("log"), redactor: Redactor())
    spaces = SyncedSpaces(sessions, db, uploads: uploads, log: log, now: { 1_000 }, transport: { _ in server }) { [changes] in changes.change { $0 += 1 } }
    self.db = db
    self.sessions = sessions
    self.session = session
    self.server = server
  }

  /// Every row of the space tables and what the server said, as text: a refusal must leave it as it was.
  func everything() async throws -> String {
    try await db.read { sql in
      var out: [String] = []
      for table in ["shared_space", "shared_space_member", "shared_space_asset"] {
        out += try sql.query("SELECT * FROM \(table)") { row in (0..<8).map { row.isNull($0) ? "-" : "\(row.long($0))/\(row.text($0))" }.joined(separator: ",") }
      }
      out += try sql.query("SELECT key, value FROM server_cache") { "\($0.text(0))=\($0.text(1))" }
      return out.sorted().joined(separator: "\n")
    }
  }

  func count(_ table: RemoteTable) async throws -> Int64 { try await db.read { try $0.long("SELECT count(*) FROM \(table.table)") } }

  func space() async throws -> Space? {
    let account = session.account
    return try await db.read { try $0.spaces(account).first }
  }
}

private func json(_ value: Any) -> Data { (try? JSONSerialization.data(withJSONObject: value)) ?? Data() }

/// Every call the space screens make, for every role and somebody outside, against a server that answers as Gallery's does. The
/// server's rules are written here, from `shared-space.service.ts`; the app's offer comes from the policy, and the two must agree.
/// A refusal writes nothing: the screen goes back to what it showed, with a message.
struct SpaceCallMatrixTests {
  private enum Call: CaseIterable {
    case edit, setCover, permit, delete, leave, showInTimeline, viewed, addMembers, removeMember, setRole, addPhotos, removePhotos

    /// The control that leads to it. Viewed has none: opening the page does it.
    var control: SpaceOperation? {
      switch self {
      case .edit: .edit
      case .setCover: .setCover
      case .permit: .setMemberPermissions
      case .delete: .delete
      case .leave: .leave
      case .showInTimeline: .showInTimeline
      case .viewed: nil
      case .addMembers: .addMembers
      case .removeMember: .removeMembers
      case .setRole: .changeRoles
      case .addPhotos: .addPhotos
      case .removePhotos: .removePhotos
      }
    }
  }

  /// Owner, editor, viewer, not a member: `a` the server does it, `-` it refuses. Editors' member settings off, then on.
  private static let server: [Call: (off: String, on: String)] = [
    .edit: ("aa--", "aa--"),
    .setCover: ("aa--", "aa--"),
    .permit: ("a---", "a---"),
    .delete: ("a---", "a---"),
    .leave: ("-aa-", "-aa-"),
    .showInTimeline: ("aaa-", "aaa-"),
    .viewed: ("aaa-", "aaa-"),
    .addMembers: ("a---", "aa--"),
    .removeMember: ("a---", "a---"),
    .setRole: ("a---", "aa--"),
    .addPhotos: ("aa--", "aa--"),
    .removePhotos: ("aa--", "aa--"),
  ]

  private static let roles: [SpaceRole?] = [.owner, .editor, .viewer, nil]

  @Test func everyCallOfEveryRoleIsOfferedExactlyWhereTheServerTakesItAndARefusalWritesNothing() async throws {
    #expect(Set(Self.server.keys) == Set(Call.allCases))
    let viewer = remoteId("viewer"), creator = remoteId("creator"), other = remoteId("other"), newcomer = remoteId("newcomer")
    let space = remoteId("space"), mine = remoteId("mine"), there = remoteId("there")
    for editorsMay in [false, true] {
      for (column, role) in Self.roles.enumerated() {
        for call in Call.allCases {
          let allows = Array(editorsMay ? Self.server[call]!.on : Self.server[call]!.off)[column] == "a"
          let at = "\(call) as \(String(describing: role)), editors may \(editorsMay)"
          let p = try await SpacePlace(viewer: viewer) { request in
            let isRead = request.method == "GET"
            if !isRead, !allows {
              if role == nil { throw AppError.forbidden }
              if call == .leave { throw AppError.validation("Owner cannot leave the space") }
              throw AppError.forbidden
            }
            let path = request.path.joined(separator: "/")
            switch (request.method, path) {
            case ("GET", _):
              return json(["id": "\(space)", "createdById": "\(creator)", "name": "Space", "createdAt": "2026-01-01T00:00:00Z"])
            case ("POST", "shared-spaces/\(space)/members"):
              return json(["userId": "\(newcomer)", "role": "viewer", "joinedAt": "2026-01-02T00:00:00Z"])
            case ("DELETE", "shared-spaces/\(space)/assets"): return json(["\(there)"])
            case ("PATCH", "shared-spaces/\(space)/members/me/timeline"): return json(["userId": "\(viewer)", "showInTimeline": false])
            default: return Data()
            }
          }
          let management = MemberManagement(
            editorsCanAddMembers: editorsMay, editorsCanChangeRoles: editorsMay, canAddMembers: role == .owner || role == .editor && editorsMay,
            canChangeRoles: role == .owner || role == .editor && editorsMay
          )
          try await p.db.write { tx in
            try tx.upsert(.sharedSpace, space, "Space", nil, "green", creator, nil, nil, true, true, nil, 0, 0)
            try tx.upsert(.sharedSpaceMember, space, creator, "owner", 0, true)
            try tx.upsert(.sharedSpaceMember, space, other, "viewer", 0, true)
            if let role { try tx.upsert(.sharedSpaceMember, space, viewer, role.rawValue, 0, true) }
            try tx.upsert(.sharedSpaceAsset, space, there)
            let news = SpaceNews(id: space, name: "Space", createdBy: creator, newPhotos: 2, management: management)
            try tx.setServerDocument(SpaceNews.cacheKey, of: p.session.account, to: SpaceNews.encode([news]), now: 0)
          }

          // What the app offers, from what it has read.
          let shown = try await p.space()
          if let control = call.control {
            let offered = spaceAccess(control, shown?.role, SpaceContext(Capabilities([.sharedSpaces, .spaceAlbums], loaded: true)), management: shown?.management)
            #expect((offered == .allowed) == allows, "offered: \(at)")
          }

          let before = try await p.everything()
          let error: AppError? = switch call {
          case .edit: await p.spaces.start(.edit(space, SpaceEdit(name: "Renamed"))).value.error
          case .setCover: await p.spaces.start(.edit(space, SpaceEdit(cover: there))).value.error
          case .permit: await p.spaces.start(.permit(space, .editorsAddMembers, true)).value.error
          case .delete: await p.spaces.start(.delete(space)).value.error
          case .leave: await p.spaces.start(.leave(space)).value.error
          case .showInTimeline: await p.spaces.start(.showInTimeline(space, false)).value.error
          case .viewed: await p.spaces.start(.viewed(space)).value.error
          case .addMembers: await p.spaces.start(.addMembers(space, [newcomer])).value.error
          case .removeMember: await p.spaces.start(.removeMember(space, other)).value.error
          case .setRole: await p.spaces.start(.setRole(space, user: other, .editor)).value.error
          case .addPhotos: await p.spaces.add([AssetRef(row: RowKey(low: 1), remote: mine)!], to: space).value.error
          case .removePhotos: await p.spaces.remove([there], from: space).value.error
          }
          let after = try await p.everything()
          if allows {
            #expect(error == nil, "done: \(at)")
            #expect(before != after || call == .permit, "written at once: \(at)")
          } else {
            #expect(error != nil, "refused: \(at)")
            #expect(before == after, "nothing written: \(at)")
          }
          await p.db.close()
        }
      }
    }
  }
}

/// Changes and what is read with them: `shared_space_api_repository_test.dart`, `space_removal_test.dart`,
/// `space_member_permissions_test.dart`, `spaces_page_test.dart` (refresh).
struct SpaceChangesTests {
  private let viewer = remoteId("viewer"), space = remoteId("space")

  @Test func onlyWhatWasChangedIsSentAndTheDefaultGoesAsNull() async throws {
    let p = try await SpacePlace(viewer: viewer) { _ in Data() }
    _ = await p.spaces.start(.edit(space, SpaceEdit(name: "  Trip "))).value
    _ = await p.spaces.start(.edit(space, SpaceEdit(description: "", color: .amber))).value
    _ = await p.spaces.start(.permit(space, .editorsChangeRoles, nil)).value
    let bodies = p.server.requests.filter { $0.method == "PATCH" }.map { String(decoding: $0.body ?? Data(), as: UTF8.self) }
    #expect(bodies == [#"{"name":"Trip"}"#, #"{"color":"amber","description":""}"#, #"{"editorsCanChangeRoles":null}"#])
    await p.db.close()
  }

  /// The web's request (`updateSpace({ thumbnailAssetId })`): the crop is the server's to put back. Written here at once when the
  /// server took it, and not at all when it did not.
  @Test func aCoverIsTheOnlyFieldSentAndIsWrittenOnlyWhenTheServerTookIt() async throws {
    let refuse = Shared(false), cover = remoteId("cover")
    let p = try await SpacePlace(viewer: viewer) { [refuse] _ in
      if refuse.value { throw AppError.validation("Thumbnail asset must belong to the space") }
      return Data()
    }
    try await p.db.write { [space] tx in
      try tx.upsert(.sharedSpace, space, "Space", nil, "green", remoteId("viewer"), remoteId("before"), 30, true, true, nil, 0, 0)
    }
    func chosen() async throws -> String {
      try await p.db.read { sql in
        try sql.single("SELECT thumbnail_asset_id, thumbnail_crop_y FROM shared_space") { row in
          "\(row.isNull(0) ? "-" : "\(row.id(0))") \(row.longOrNil(1).map(String.init) ?? "-")"
        } ?? ""
      }
    }
    refuse.change { $0 = true }
    if case let .validation(text) = await p.spaces.start(.edit(space, SpaceEdit(cover: cover))).value.error {
      #expect(text == "Thumbnail asset must belong to the space")
    } else {
      Issue.record("the server's words")
    }
    #expect(try await chosen() == "\(remoteId("before")) 30", "a refusal leaves it as it was")
    refuse.change { $0 = false }
    #expect(await p.spaces.start(.edit(space, SpaceEdit(cover: cover))).value.error == nil)
    #expect(try await chosen() == "\(cover) -", "at once, from the middle")
    let requests = p.server.requests.map { "\($0.method) \($0.path.joined(separator: "/")) \(String(decoding: $0.body ?? Data(), as: UTF8.self))" }
    #expect(requests == Array(repeating: #"PATCH shared-spaces/\#(space) {"thumbnailAssetId":"\#(cover)"}"#, count: 2))
    await p.db.close()
  }

  @Test func aRemovalSaysWhatStaysAndWhy() async throws {
    let kept = remoteId("kept"), gone = remoteId("gone")
    let lookup = Shared(true)
    let p = try await SpacePlace(viewer: viewer) { [lookup] request in
      if request.method == "DELETE" { return json(["\(gone)"]) }
      if lookup.value { return json([["albumId": "\(remoteId("album"))", "albumName": "Alps"], ["albumId": "\(remoteId("other"))", "albumName": "Alps"]]) }
      throw AppError.unreachable
    }
    var removal = await p.spaces.remove([gone, kept, kept], from: space).value
    #expect(removal.removed == [gone] && removal.kept == 1 && removal.albums == ["Alps"], "each name once, each photo once")
    lookup.change { $0 = false }
    removal = await p.spaces.remove([gone, kept], from: space).value
    #expect(removal.error == nil && removal.albums == nil, "a failed lookup only loses the reason")
    #expect(p.changes.value == 2, "what was removed asks for a sync")
    await p.db.close()
  }

  @Test func aServerThatDoesNotSayWhichRemovedTakesAllAsRemovedAndTheSyncSettlesIt() async throws {
    let p = try await SpacePlace(viewer: viewer) { _ in Data() }
    let removal = await p.spaces.remove([remoteId("a")], from: space).value
    #expect(removal.removed == [remoteId("a")] && removal.kept == 0)
    await p.db.close()
  }

  @Test func photosOnlyOnThisDeviceGoToTheUploaderUnlessTheServerRefusedTheRest() async throws {
    let refuse = Shared(false)
    let p = try await SpacePlace(viewer: viewer) { [refuse] _ in
      if refuse.value { throw AppError.validation("Not found or no asset.share access") }
      return Data()
    }
    let photos = [AssetRef(row: RowKey(low: 1), remote: remoteId("a"))!, AssetRef(row: RowKey(low: 2), device: DeviceKey("here"))!]
    var result = await p.spaces.add(photos, to: space).value
    #expect(result.isSuccess && result.added == [remoteId("a")] && result.uploading == [DeviceKey("here")])
    #expect(p.uploads.taken.withLock { $0.map(\.0) } == [.space(space)])
    refuse.change { $0 = true }
    result = await p.spaces.add(photos, to: space).value
    #expect(result.left.count == 2 && result.uploading.isEmpty, "both stay selected")
    #expect(p.uploads.taken.withLock { $0.count } == 1, "what cannot go is not uploaded for it")
    await p.db.close()
  }

  @Test func aRequestIsAllOrNothingSoLargeOnesGoInParts() async throws {
    let p = try await SpacePlace(viewer: viewer) { request in
      let ids = (try? JSONSerialization.jsonObject(with: request.body ?? Data())) as? [String: [String]]
      if ids?["assetIds"]?.count ?? 0 < maxSpaceAssets { throw AppError.forbidden }
      return Data()
    }
    let photos = (0..<(maxSpaceAssets + 2)).map { AssetRef(row: RowKey(low: Int64($0)), remote: RemoteId(high: 7, low: UInt64($0)))! }
    let result = await p.spaces.add(photos, to: space).value
    #expect(result.added.count == maxSpaceAssets && result.failed.count == 2 && result.left.count == 2)
    #expect(p.server.requests.count == 2)
    #expect(try await p.count(.sharedSpaceAsset) == Int64(maxSpaceAssets), "the part the server took is here")
    await p.db.close()
  }

  @Test func severalMembersAreAddedInTurnAndThoseTakenAreSaid() async throws {
    let p = try await SpacePlace(viewer: viewer) { request in
      let body = (try? JSONSerialization.jsonObject(with: request.body ?? Data())) as? [String: String]
      if body?["userId"] == "\(remoteId("ben"))" { throw AppError.validation("User is already a member of this space") }
      return json(["userId": body?["userId"] ?? "", "role": "viewer"])
    }
    let result = await p.spaces.start(.addMembers(space, [remoteId("anna"), remoteId("ben"), remoteId("carl")])).value
    #expect(result.done == [remoteId("anna")])
    if case let .validation(text) = result.error { #expect(text == "User is already a member of this space") } else { Issue.record("the reason") }
    #expect(p.server.requests.count == 2, "it stops at the first refusal")
    await p.db.close()
  }

  @Test func theSameChangeTwiceIsOneRequestAndChangesOfOneSpaceGoInTurn() async throws {
    let gate = AsyncStream<Void>.makeStream()
    let p = try await SpacePlace(viewer: viewer) { _ in
      for await _ in gate.stream { break }
      return Data()
    }
    let one = p.spaces.start(.edit(space, SpaceEdit(name: "A")))
    let two = p.spaces.start(.edit(space, SpaceEdit(name: "A")))
    let three = p.spaces.start(.edit(space, SpaceEdit(name: "B")))
    try await Task.sleep(for: .milliseconds(50))
    #expect(p.server.requests.count == 1)
    for _ in 0..<2 { gate.continuation.yield() }
    _ = await (one.value, two.value, three.value)
    #expect(p.server.requests.count == 2)
    await p.db.close()
  }

  @Test func leavingOrDeletingWhatIsGoneAlreadyIsDone() async throws {
    let p = try await SpacePlace(viewer: viewer) { _ in throw AppError.gone }
    try await p.db.write { tx in
      try tx.upsert(.sharedSpace, remoteId("space"), "Space", nil, nil, remoteId("viewer"), nil, nil, true, true, nil, 0, 0)
    }
    #expect(await p.spaces.start(.delete(space)).value.error == nil)
    #expect(try await p.count(.sharedSpace) == 0)
    await p.db.close()
  }

  @Test func withoutASessionNothingIsAskedOrWritten() async throws {
    let p = try await SpacePlace(viewer: viewer) { _ in Data() }
    try await p.sessions.signOut()
    #expect(await p.spaces.start(.create(name: "X")).value.error != nil)
    #expect(await p.spaces.refresh(nil) != nil)
    #expect(p.server.requests.isEmpty)
    await p.db.close()
  }
}

/// Every call against what the real servers answered, as Android recorded it (`gallery-android/tools/record_collections.py`): the
/// app sends what they took, reads what they said, and says of what they refused why. Stock Immich has no spaces: every call fails
/// and nothing is written.
struct SpaceContractTests {
  private struct Recorded: Sendable {
    let name: String, method: String, path: String, body: J?, status: Int, answer: J?
  }

  private static func load(_ server: String) -> (all: [Recorded], ids: [String: RemoteId]) {
    let folder = Repo.root.appendingPathComponent("gallery-ios/fixtures/spaces_contract/\(server)")
    let files = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
    var all: [Recorded] = []
    for file in files.sorted() where file != "world.json" && file.hasSuffix(".json") {
      let json = Repo.json("gallery-ios/fixtures/spaces_contract/\(server)/\(file)")
      guard let request = json["request"], let response = json["response"] else { continue }
      all.append(Recorded(
        name: String(file.dropFirst(4).dropLast(5)), method: request["method"]?.string ?? "", path: request["path"]?.string ?? "",
        body: request["body"], status: Int(response["status"]?.double ?? 0), answer: response["body"]
      ))
    }
    let world = Repo.json("gallery-ios/fixtures/spaces_contract/\(server)/world.json")
    return (all, world.fields.compactMapValues { $0.string.flatMap { RemoteId($0) } })
  }

  /// Reads may be asked again; a change is served once.
  private static func transport(_ all: [Recorded], strays: Holder<[String]>, served: Holder<[String]>) -> @Sendable (ApiRequest) async throws -> Data {
    { request in
      let body = request.body.flatMap { try? J(parsing: $0) }, path = "/api/" + request.path.joined(separator: "/")
      guard let one = all.first(where: {
        $0.method == request.method && $0.path == path && (body ?? .null) == ($0.body ?? .null) && (request.method == "GET" || !served.value.contains($0.name))
      }) else {
        strays.change { $0.append("\(request.method) \(path) \(body?.json ?? "")") }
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

  @Test(arguments: ["gallery", "old"])
  func everyChange(_ server: String) async throws {
    let (all, ids) = Self.load(server)
    #expect(all.count == 29)
    @Sendable func id(_ name: String) throws -> RemoteId { try #require(ids[name]) }
    let space = try id("space"), short = try id("gone"), bens = try id("bensSpace"), me = try id("me"), ben = try id("ben"), eve = try id("eve")
    let a = try id("a"), b = try id("b"), c = try id("c"), others = try id("bens")
    let strays = Holder<[String]>([]), served = Holder<[String]>([])
    let p = try await SpacePlace(viewer: me, Self.transport(all, strays: strays, served: served))
    func run(_ change: SpaceChange) async -> SpaceResult { await p.spaces.start(change).value }
    func refusal(_ change: SpaceChange) async -> String? {
      if case let .validation(text) = await run(change).error { text } else { nil }
    }
    func photos(_ assets: RemoteId...) -> [AssetRef] { assets.enumerated().map { AssetRef(row: RowKey(low: Int64($0)), remote: $1)! } }

    #expect(await run(.create(name: " Family ")).created == space)
    #expect(await run(.create(name: "Short", description: "lived")).created == short)
    #expect(await run(.edit(space, SpaceEdit(name: "The family"))).error == nil)
    #expect(await run(.edit(space, SpaceEdit(description: ""))).error == nil)
    #expect(await run(.edit(space, SpaceEdit(color: .green))).error == nil)
    #expect(await run(.permit(space, .editorsAddMembers, true)).error == nil)
    #expect(await run(.permit(space, .editorsChangeRoles, nil)).error == nil)
    #expect(await run(.viewed(space)).error == nil)
    #expect(await run(.showInTimeline(space, false)).error == nil)
    #expect(await run(.addMembers(space, [ben])).done == [ben])
    #expect(await refusal(.addMembers(space, [ben])) == "User is already a member of this space")
    #expect(await run(.setRole(space, user: ben, .editor)).error == nil)
    #expect(await refusal(.setRole(space, user: me, .viewer)) == "Cannot change your own role")
    #expect(await p.spaces.add(photos(a, b), to: space).value.added == [a, b])
    let refused = await p.spaces.add(photos(c, others), to: space).value
    if case let .validation(text) = refused.error { #expect(text == "Not found or no asset.share access") } else { Issue.record("not mine") }
    #expect(refused.left.count == 2)
    #expect(await p.spaces.remove([a, b], from: space).value.removed == [a, b])
    let kept = await p.spaces.remove([a], from: space).value
    #expect(kept.removed.isEmpty && kept.kept == 1 && kept.albums == ["Alps 2024"])
    #expect(await p.spaces.refresh(nil) == nil)
    #expect(await p.spaces.refresh(space) == nil)
    #expect(await run(.removeMember(space, ben)).error == nil)
    #expect(await refusal(.leave(space)) == "Owner cannot leave the space")
    #expect(await p.spaces.refresh(bens) == nil, "one the viewer is not in is forgotten")
    if case .forbidden = await p.spaces.add(photos(a), to: bens).value.error {} else { Issue.record("a viewer's add") }
    if case .forbidden = await run(.addMembers(bens, [eve])).error {} else { Issue.record("a viewer's invite") }
    #expect(await run(.leave(bens)).error == nil)
    #expect(await run(.delete(short)).error == nil)

    #expect(strays.value == [])
    #expect(Set(all.map(\.name)).subtracting(served.value) == ["space-color-unknown", "members"], "a color the app does not know is never sent")
    let now = try #require(try await p.space())
    #expect(now.name == "The family" && now.color == .green && now.description == "" && !now.showsInTimeline)
    #expect(now.members.map(\.id) == [me], "who was removed is gone here at once")
    let news = SpaceNews.decode(try await p.db.read { try $0.serverDocument(SpaceNews.cacheKey, of: p.session.account) })
    #expect(news.map(\.id) == [space], "the server's words of the space the viewer left are gone")
    if server == "gallery" {
      #expect(now.management?.editorsCanAddMembers == true && now.management?.canAddMembers == true)
      #expect(now.newPhotos == 1 && now.lastContributor == "Ben")
    } else {
      #expect(now.management == nil, "an older server says nothing of it: owners alone manage members")
    }
    await p.db.close()
  }

  @Test func stockImmichHasNoSpacesAndNothingIsWritten() async throws {
    let (all, ids) = Self.load("immich")
    let strays = Holder<[String]>([]), served = Holder<[String]>([])
    let p = try await SpacePlace(viewer: try #require(ids["me"]), Self.transport(all, strays: strays, served: served))
    let made = await p.spaces.start(.create(name: " Family ")).value
    #expect(made.created == nil && made.error != nil)
    #expect(await p.spaces.refresh(nil) != nil)
    #expect(try await p.everything() == "")
    #expect(strays.value == [])
    await p.db.close()
  }
}

/// What Space pulse reads of the Spaces list: who added last, by id too, and the newest photos; an older server's leave nil.
struct SpaceNewsReadingTests {
  @Test func theLastContributorAndTheRecentPhotosAreKept() throws {
    let space = "50000000-0000-4000-8000-000000000001", ana = "a0000000-0000-4000-8000-000000000001"
    let photos = ["00000000-0000-4000-8000-000000000001", "00000000-0000-4000-8000-000000000002"]
    let json: [String: Any] = [
      "id": space, "name": "Family", "createdById": ana, "newAssetCount": 3, "assetCount": 9,
      "lastContributor": ["id": ana, "name": "Ana"], "recentAssetIds": photos + ["not an id"],
    ]
    let object = try #require(JSONObject(json))
    let news = try #require(SpaceServer.news(Payload(object)))
    #expect(news.lastContributor == "Ana" && news.lastContributorId == RemoteId(ana) && news.newPhotos == 3 && news.photos == 9)
    #expect(news.recent == photos.compactMap(RemoteId.init))
    let bare = try #require(JSONObject(["id": space, "name": "Family", "createdById": ana]))
    let older = try #require(SpaceServer.news(Payload(bare)))
    #expect(older.lastContributorId == nil && older.recent == nil && older.newPhotos == nil)
    // Kept as the app wrote it before: read back, the fields it did not have are nil.
    let kept = #"[{"id":"\#(space)","name":"Family","createdBy":"\#(ana)","createdAt":0,"updatedAt":0,"members":[]}]"#
    #expect(SpaceNews.decode(kept).first?.recent == nil && SpaceNews.decode(kept).count == 1)
  }
}
