@testable import CoreDB
import CoreModel
@testable import CoreSync
import Foundation
import Testing

/// The space people streams of gallery 1379 through the engine (iOS 4.4, row 22.5): asked for where declared, written where
/// they belong, and the list built here only after a stream that brought them in full.
struct SpacePeopleSyncTests {
  private static let five = [
    "SharedSpacePeopleV1", "SharedSpaceAssetFacesV1", "SharedSpacePersonFacesV1", "SharedSpacePersonAliasesV1", "SpacePersonFavoritesV1",
  ]

  /// A space with one photo of somebody else's in it, and Ann on it, named by the viewer "Mum", a favorite of theirs.
  private static let family: String = [
    line("SharedSpaceV1", [
      "id": id("family"), "name": "Family", "createdById": id("ben"), "faceRecognitionEnabled": true, "petsEnabled": true,
      "createdAt": J(noon), "updatedAt": J(noon),
    ], "SharedSpaceV1|1"),
    line("SharedSpaceAssetCreateV1", asset("photo", "ben"), "SharedSpaceAssetCreateV1|2"),
    line("SharedSpaceToAssetV1", ["spaceId": id("family"), "assetId": id("photo")], "SharedSpaceToAssetV1|3"),
    line("SharedSpacePersonV1", person("ann", "Ann"), "SharedSpacePersonV1|4"),
    line("SharedSpaceAssetFaceCreateV1", face("face"), "SharedSpaceAssetFaceCreateV1|5"),
    line("SharedSpacePersonFaceV1", ["spaceId": id("family"), "personId": id("ann"), "assetFaceId": id("face")], "SharedSpacePersonFaceV1|6"),
    line("SharedSpacePersonAliasV1", ["personId": id("ann"), "userId": id("viewer"), "alias": "Mum"], "SharedSpacePersonAliasV1|7"),
    line("FaceIdentityFavoriteV1", ["identityId": id("ann's identity")], "FaceIdentityFavoriteV1|8"),
  ].joined()

  private static func person(_ name: String, _ shown: String) -> J {
    [
      "id": id(name), "spaceId": id("family"), "name": J(shown), "birthDate": "1990-07-21", "isHidden": false, "type": "person",
      "identityId": id("\(name)'s identity"), "representativeFaceId": nil, "faceCount": 1, "assetCount": 1, "createdAt": J(noon),
      "updatedAt": "2026-07-04T00:24:20.922Z",
    ]
  }

  private static func face(_ name: String) -> J {
    [
      "id": id(name), "assetId": id("photo"), "personId": nil, "imageWidth": 4000, "imageHeight": 3000, "boundingBoxX1": 1,
      "boundingBoxY1": 2, "boundingBoxX2": 3, "boundingBoxY2": 4, "sourceType": "machine-learning", "deletedAt": nil, "isVisible": true,
    ]
  }

  private func people(_ rig: Rig) async throws -> [Person]? {
    try await DatabasePeople(rig.db).people(in: remoteId("family"), of: rig.session.account.userId, minimumFaces: 3)
  }

  private func asked(_ server: SyncServerModel) -> Set<String> {
    Set(server.requests.last { $0.path == "/api/sync/stream" }?.json["types"]?.items.compactMap(\.string) ?? [])
  }

  @Test func whereTheServerDeclaresTheFiveTheyAreAskedForAndTheListIsBuiltHereFromWhatTheyBring() async throws {
    try await rig { server, rig in
      server.script([Self.family + complete()])
      let result = try await rig.sync()
      #expect(result == .complete(held: []))
      #expect(asked(server).isSuperset(of: Self.five))
      let listed = try #require(try await people(rig))
      #expect(listed.map(\.name) == ["Mum"])
      #expect(listed.first?.ref == PersonRef(remoteId("ann"), space: remoteId("family")))
      #expect(listed.first?.isFavorite == true)
      #expect(listed.first?.updatedAt == "2026-07-04T00:24:20.922Z")
      #expect(try await rig.db.read { try $0.long("SELECT count(*) FROM asset_face") } == 1, "the face is a row of asset_face")
    }
  }

  @Test func aServerThatDoesNotDeclareThemIsNotAskedForThemAndNothingIsBuiltHere() async throws {
    try await rig { server, rig in
      server.set { $0.types = allTypes.filter { !Self.five.contains($0) } }
      server.script([complete()])
      let result = try await rig.sync()
      #expect(result == .complete(held: []))
      #expect(asked(server).isDisjoint(with: Self.five))
      #expect(try await people(rig) == nil)
    }
  }

  @Test func aServerThatDeclaresNothingIsNotAskedForThem() async throws {
    try await rig { server, rig in
      server.set { $0.types = nil }
      server.script([complete()])
      let result = try await rig.sync()
      #expect(result == .complete(held: []))
      #expect(asked(server).isDisjoint(with: Self.five))
      #expect(try await people(rig) == nil)
    }
  }

  /// A line that cannot be read may be a person, a link, a nickname or a favorite that is missing here.
  @Test(arguments: ["SharedSpacePersonV1", "SharedSpacePersonFaceDeleteV1", "SharedSpaceAssetFaceUpdateV1", "PersonIdentityV1"])
  func aHeldLineOfTheirsKeepsTheListOffUntilAStreamBringsThemInFull(_ type: String) async throws {
    try await rig { server, rig in
      server.script([Self.family + line(type, [:], "\(type)|9") + complete()])
      var result = try await rig.sync()
      #expect(result == .complete(held: [type]))
      #expect(try await people(rig) == nil)
      server.script([complete()])
      result = try await rig.sync()
      #expect(result == .complete(held: []))
      #expect(try await people(rig)?.map(\.name) == ["Mum"])
    }
  }

  @Test func aPersonDeleteTakesTheirLinksAndTheViewersNicknameAndLeavesTheFace() async throws {
    try await rig { server, rig in
      server.script([Self.family + complete()])
      try await rig.sync()
      server.script([line("SharedSpacePersonDeleteV1", ["personId": id("ann"), "spaceId": id("family")], "SharedSpacePersonDeleteV1|10") + complete()])
      let result = try await rig.sync()
      #expect(result == .complete(held: []))
      #expect(try await people(rig) == [])
      let counts = try await rig.db.read { sql in
        try ["shared_space_person", "shared_space_person_face", "shared_space_person_alias", "asset_face"].map {
          try sql.long("SELECT count(*) FROM \($0)")
        }
      }
      #expect(counts == [0, 0, 0, 1])
    }
  }

  /// A face moved to another person comes as a delete of the old link and the new one.
  @Test func aLinkMovedToAnotherPersonListsThemInstead() async throws {
    try await rig { server, rig in
      server.script([Self.family + complete()])
      try await rig.sync()
      server.script([
        line("SharedSpacePersonV1", Self.person("bea", "Bea"), "SharedSpacePersonV1|11")
          + line("SharedSpacePersonFaceDeleteV1", ["personId": id("ann"), "assetFaceId": id("face")], "SharedSpacePersonFaceDeleteV1|12")
          + line("SharedSpacePersonFaceV1", ["spaceId": id("family"), "personId": id("bea"), "assetFaceId": id("face")], "SharedSpacePersonFaceV1|13")
          + complete()
      ])
      let result = try await rig.sync()
      #expect(result == .complete(held: []))
      #expect(try await people(rig)?.map(\.name) == ["Bea"])
    }
  }

  @Test func leavingTheSpaceTakesItsPeople() async throws {
    try await rig { server, rig in
      server.script([Self.family + complete()])
      try await rig.sync()
      server.script([line("SharedSpaceDeleteV1", ["spaceId": id("family")], "SharedSpaceDeleteV1|20") + complete()])
      let result = try await rig.sync()
      #expect(result == .complete(held: []))
      #expect(try await people(rig) == [])
      #expect(try await rig.db.read { try $0.long("SELECT count(*) FROM shared_space_person") } == 0)
    }
  }
}
