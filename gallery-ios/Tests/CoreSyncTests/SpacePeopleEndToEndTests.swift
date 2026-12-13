@testable import CoreAPI
@testable import CoreDB
import CoreModel
import CoreREST
@testable import CoreSync
import Foundation
import Testing

/// Which server the space people tests run against: `new` for a build of open-noodle/gallery 1379 (`GNA_GALLERY_IMAGE`), `old`
/// for one from before it. Unset, neither runs.
private let spacePeopleServer = ProcessInfo.processInfo.environment["GNA_SPACE_PEOPLE"]

/// A space's people against a real server, through the stream, the engine, the database and the app's own calls. Android's
/// `PeopleEndToEndTest` addition. `GNA_SET=ios-spp GNA_PORT_OFFSET=1500 GNA_GALLERY_IMAGE=gallery-server:pr1379 … up gallery`,
/// then `GNA_SET=ios-spp GNA_TESTSERVERS=1500 GNA_SPACE_PEOPLE=new swift test --filter SpacePeopleEndToEnd`; with the default
/// image, `GNA_SPACE_PEOPLE=old`.
extension SyncEndToEndTests {
  private static let gallery = Variant(name: "gallery", port: 24811)
  private static let five: Set<String> = [
    "SharedSpacePeopleV1", "SharedSpaceAssetFacesV1", "SharedSpacePersonFacesV1", "SharedSpacePersonAliasesV1", "SpacePersonFavoritesV1",
  ]

  /// Somebody of `owner`'s own on `asset`.
  private func person(_ owner: Api, _ name: String, on asset: String) async throws {
    let person = try #require(try await owner.call("POST", "/people", ["name": J(name)])["id"]?.string)
    try await owner.call("POST", "/faces", [
      "assetId": J(asset), "personId": J(person), "x": 1, "y": 1, "width": 20, "height": 20, "imageWidth": 64, "imageHeight": 48,
    ])
  }

  /// A space of Ben's with two of his photos, Bella and Carl on one and somebody unnamed on the other, and me in it as a viewer.
  private func family(_ me: Api, _ ben: Api) async throws -> (space: String, people: [String: String]) {
    let photos = [try await ben.upload("one"), try await ben.upload("two")]
    try await Task.sleep(for: .seconds(4))
    for (name, photo) in [("Bella", photos[0]), ("Carl", photos[0]), ("", photos[1])] { try await person(ben, name, on: photo) }
    let space = try #require(try await ben.call("POST", "/shared-spaces", ["name": "Family"])["id"]?.string)
    try await ben.call("POST", "/shared-spaces/\(space)/members", ["userId": J(me.userId), "role": "viewer"])
    try await ben.call("POST", "/shared-spaces/\(space)/assets", ["assetIds": J(photos)])
    var faces: [String: String] = [:]
    for photo in photos {
      for face in try await ben.call("GET", "/faces?id=\(photo)").items {
        if let id = face["id"]?.string { faces[face["person"]?["name"]?.string ?? ""] = id }
      }
    }
    var people: [String: String] = [:]
    for name in ["Bella", "Carl", ""] {
      var body: J = ["assetFaceId": J(try #require(faces[name]))]
      if !name.isEmpty { body = ["assetFaceId": J(try #require(faces[name])), "name": J(name)] }
      people[name] = try await ben.call("POST", "/shared-spaces/\(space)/people", body)["id"]?.string
    }
    return (space, people)
  }

  private func declared(_ server: Variant) async throws -> Set<String> {
    Set(try await Api(server: server).call("GET", "/server/features")["syncRequestTypes"]?.items.compactMap(\.string) ?? [])
  }

  /// What the app's own calls read of the space's list on the server.
  private func listed(_ rig: Rig, _ space: String) async throws -> [Person] {
    try await PeopleCalls(ApiCaller(rig.connection.transport(rig.session))).people(of: try #require(RemoteId(space)), .all)
  }

  private func built(_ rig: Rig, _ space: String) async throws -> [Person]? {
    try await DatabasePeople(rig.db).people(in: try #require(RemoteId(space)), of: rig.session.account.userId, minimumFaces: 3)
  }

  /// What a list shows of somebody.
  private struct Seen: Equatable, CustomStringConvertible {
    let ref: PersonRef
    let name: String
    let isFavorite: Bool
    let photos: Int?
    let isPet: Bool
    init(_ p: Person) { (ref, name, isFavorite, photos, isPet) = (p.ref, p.name, p.isFavorite, p.photos, p.isPet) }
    var description: String { "\(name) \(ref.id) favorite \(isFavorite) photos \(photos ?? -1) pet \(isPet)" }
  }

  @Test(.enabled(if: spacePeopleServer == "new", "GNA_SPACE_PEOPLE=new: a server with the space people streams"))
  func aSpacesPeopleAreBuiltHereFromTheStreamsAsTheServerListsThem() async throws {
    let server = Self.gallery
    #expect(try await declared(server).isSuperset(of: Self.five), "this server has the space people streams")
    let (me, ben) = (try await newUser(server, "me"), try await newUser(server, "ben"))
    let (space, people) = try await family(me, ben)
    let carl = try #require(people["Carl"]), bella = try #require(people["Bella"])
    try await me.call("PUT", "/shared-spaces/\(space)/people/\(carl)/alias", ["alias": "Uncle"])
    try await me.call("PUT", "/shared-spaces/\(space)/people/\(carl)/favorite")
    let folder = Folder()
    let rig = try await app(me, folder)

    func matches(_ what: String, sourceLocation: SourceLocation = #_sourceLocation) async throws {
      try await syncs(rig, sourceLocation: sourceLocation)
      let flag = try await rig.db.read { try $0.long("SELECT space_people FROM sync_state") }
      #expect(flag == 1, "the stream brought them in full", sourceLocation: sourceLocation)
      let there = try await listed(rig, space)
      let here = try #require(try await built(rig, space), sourceLocation: sourceLocation)
      // In the server's order, with what each list shows of them; the picture's version too.
      #expect(here.map(Seen.init) == there.map(Seen.init), "\(what)", sourceLocation: sourceLocation)
      #expect(here.map(\.updatedAt) == there.map(\.updatedAt), "\(what): the version of the face", sourceLocation: sourceLocation)
      #expect(here.map(\.birthDate) == there.map(\.birthDate), sourceLocation: sourceLocation)
    }

    try await matches("named, nicknamed and a favorite; nobody unnamed on too few photos")
    let first = try #require(try await built(rig, space))
    #expect(Set(first.map(\.name)) == ["Bella", "Uncle"])
    #expect(first.filter(\.isFavorite).map(\.ref.id) == [try #require(RemoteId(carl))])

    try await ben.call("PUT", "/shared-spaces/\(space)/people/\(bella)", ["isHidden": true])
    try await me.call("DELETE", "/shared-spaces/\(space)/people/\(carl)/alias")
    try await me.call("DELETE", "/shared-spaces/\(space)/people/\(carl)/favorite")
    try await matches("hidden, and the nickname and favorite taken back")
    #expect(try await built(rig, space)?.map { "\($0.name) \($0.isFavorite)" } == ["Carl false"])

    try await ben.call("PUT", "/shared-spaces/\(space)/people/\(bella)", ["isHidden": false])
    try await matches("shown again")

    try await ben.call("DELETE", "/shared-spaces/\(space)/members/\(me.userId)")
    try await syncs(rig)
    #expect(try await rig.db.read { try $0.long("SELECT count(*) FROM shared_space_person") } == 0, "a space that is left takes its people")
    #expect(try await built(rig, space) == [])
    await rig.close()
  }

  /// Rule 6: a new app against an older server fails closed to what it did before.
  @Test(.enabled(if: spacePeopleServer == "old", "GNA_SPACE_PEOPLE=old: a server from before the space people streams"))
  func againstAServerWithoutTheStreamsTheyAreNotAskedForAndTheKeptAnswerIsWhatThereIs() async throws {
    let server = Self.gallery
    let declared = try await declared(server)
    #expect(!declared.isEmpty && declared.isDisjoint(with: Self.five), "this server declares its types, and not these")
    let (me, ben) = (try await newUser(server, "me"), try await newUser(server, "ben"))
    let (space, _) = try await family(me, ben)
    let folder = Folder()
    let rig = try await app(me, folder)
    let facts = try #require(SyncServerFacts.of(version: try await rig.server.version(), features: try await rig.server.features()))
    #expect(Set(requestTypes(facts).map(\.rawValue)).isDisjoint(with: Self.five), "not asked for")
    try await syncs(rig)
    #expect(try await rig.db.read { try $0.long("SELECT space_people FROM sync_state") } == 0)
    #expect(try await built(rig, space) == nil, "nothing is built here")
    #expect(try await rig.db.read { try $0.long("SELECT count(*) FROM shared_space_person") } == 0)
    // The page shows the server's answer and keeps it for the next opening, as before.
    let there = try await listed(rig, space)
    #expect(Set(there.map(\.name)) == ["Bella", "Carl"])
    let kept = KeptPeopleLists(rig.cache, rig.sessions, rig.session)
    let id = try #require(RemoteId(space))
    await kept.keep(KeptPeopleList(there, readAt: 7), id, .all)
    #expect(await kept.list(id, .all) == KeptPeopleList(there, readAt: 7))
    await rig.close()
  }
}
