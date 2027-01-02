import CoreModel
@testable import CoreSync
import Foundation
import Testing

/// Android 4.4, rule 4: a declaration beats the version, none is not an empty one, and without one the version rules of the app
/// apply.
struct SyncRequestsTests {
  private func types(_ version: String, _ declared: Set<String>? = nil, level: Int = 0, kind: ServerKind = .gallery) -> Set<String> {
    let parts = version.split(separator: ".").compactMap { Int($0) }
    let types = requestTypes(
      SyncServerFacts(major: parts[0], minor: parts[1], patch: parts[2], featureLevel: level, declared: declared, kind: kind))
    #expect(types.count == Set(types).count, "no type twice")
    return Set(types.map(\.rawValue))
  }

  private let all = Set(allTypes).subtracting(["PendingResetV1"])
  private let spaces: Set<String> = [
    "SharedSpacesV1", "SharedSpaceMembersV1", "SharedSpaceAssetsV1", "SharedSpaceAssetExifsV1", "SharedSpaceToAssetsV1",
    "LibrariesV1", "LibraryAssetsV1", "LibraryAssetExifsV1", "SharedSpaceLibrariesV1",
  ]
  private let spaceAlbums: Set<String> = [
    "SharedSpaceAlbumsV1", "SharedSpaceAlbumLinksV1", "SharedSpaceAlbumToAssetsV1", "SharedSpaceAlbumAssetsV1",
    "SharedSpaceAlbumAssetExifsV1",
  ]
  private let hidden: Set<String> = ["SharedSpaceAlbumHiddensV1"]
  private let younger: Set<String> = [
    "SharedSpaceAlbumFoldersV1", "AssetFavoritesV1", "SharedSpaceStacksV1", "SharedSpacePeopleV1", "SharedSpaceAssetFacesV1",
    "SharedSpacePersonFacesV1", "SharedSpacePersonAliasesV1", "SpacePersonFavoritesV1",
  ]
  private let spacePeople = [
    "SharedSpacePeopleV1", "SharedSpaceAssetFacesV1", "SharedSpacePersonFacesV1", "SharedSpacePersonAliasesV1", "SpacePersonFavoritesV1",
  ]
  private var fork: Set<String> { spaces.union(spaceAlbums).union(hidden).union(younger) }
  private let versions = ["1.140.0", "2.5.0", "3.0.1", "3.4.2", "5.0.0", "5.0.1", "5.1.0", "5.2.0", "5.6.0", "5.7.1", "5.12.0", "6.0.0"]

  /// One type it does not know fails its whole stream, whatever its number. A server of which nothing was read may be Immich.
  @Test(arguments: [ServerKind.stock, .unknown]) func immichIsAskedForNothingOfGallerys(_ kind: ServerKind) {
    for version in versions { #expect(types(version, kind: kind).isDisjoint(with: fork), "\(version)") }
  }

  /// What each release knew; a type it did not know would have failed the whole stream.
  @Test func aGalleryThatDeclaresNothingIsAskedForWhatItsReleaseHad() {
    let withAlbums = spaces.union(spaceAlbums), withHidden = withAlbums.union(hidden)
    let expected: [(String, Set<String>)] = [
      ("4.58.0", []), ("5.0.0", []), ("5.0.1", spaces), ("5.1.0", spaces), ("5.1.1", spaces), ("5.2.0", withAlbums), ("5.2.2", withAlbums), ("5.5.0", withAlbums),
      ("5.6.0", withHidden), ("5.12.0", withHidden), ("6.0.0", withHidden),
    ]
    for (version, expected) in expected { #expect(types(version).intersection(fork) == expected, "\(version)") }
  }

  @Test func aFullDeclarationBringsEveryTypeWhateverTheVersionSays() {
    for version in versions { #expect(types(version, all).intersection(fork) == fork, "\(version)") }
  }

  @Test func anEmptyDeclarationBringsNoneHoweverNewTheVersion() {
    for version in versions { #expect(types(version, []).isDisjoint(with: fork), "\(version)") }
  }

  @Test func eachGalleryTypeAloneFollowsItsDeclaration() {
    for version in versions {
      for type in fork {
        #expect(types(version, [type]).intersection(fork) == [type], "\(type) declared at \(version)")
        #expect(types(version, all.subtracting([type])).intersection(fork) == fork.subtracting([type]), "\(type) missing at \(version)")
      }
    }
  }

  /// The later versions that a 5.x number alone says nothing about.
  @Test func aGalleryIsAskedForTheTypesOfImmich33OnlyWhereItDeclaresThem() {
    let newer = [("AuthUsersV2", "AuthUsersV1"), ("MemoriesV2", "MemoriesV1"), ("MemoryToAssetsV2", "MemoryToAssetsV1"), ("AssetFacesV3", "AssetFacesV2")]
    for version in versions {
      for (new, old) in newer {
        let earlier = old == "AssetFacesV2" && ["1.140.0", "2.5.0"].contains(version) ? "AssetFacesV1" : old
        let declared = types(version, [new])
        #expect(declared.contains(new) && !declared.contains(earlier), "\(new) at \(version)")
        for declaration in [nil, [], all.subtracting([new])] as [Set<String>?] {
          let types = types(version, declaration)
          #expect(!types.contains(new) && types.contains(earlier), "\(old) at \(version)")
        }
      }
    }
  }

  /// Immich declares nothing. It marks the older ones for removal, and one it does not know fails the whole stream.
  @Test func immichIsAskedForTheTypesItHasHadSince33() {
    let newer: Set<String> = ["AuthUsersV2", "MemoriesV2", "MemoryToAssetsV2", "AssetFacesV3"]
    let older: Set<String> = ["AuthUsersV1", "MemoriesV1", "MemoryToAssetsV1", "AssetFacesV2"]
    let both = newer.union(older)
    for version in ["3.0.1", "3.2.4"] { #expect(types(version, kind: .stock).intersection(both) == older, "\(version)") }
    for version in ["3.3.0", "4.0.1", "5.0.1"] { #expect(types(version, kind: .stock).intersection(both) == newer, "\(version)") }
    #expect(types("5.0.1", kind: .unknown).intersection(both) == older)
  }

  @Test func theSecondAssetPayloadFrom30EditsAndSecondFacesFrom26ReadTextFrom30() {
    let second: Set<String> = ["AssetsV2", "PartnerAssetsV2", "AlbumsV2", "AlbumAssetsV2", "AssetOcrV1"]
    let first: Set<String> = ["AssetsV1", "PartnerAssetsV1", "AlbumsV1", "AlbumAssetsV1"]
    for version in versions {
      let types = types(version)
      let parts = version.split(separator: ".").compactMap { Int($0) }
      #expect(types.intersection(second) == (parts[0] >= 3 ? second : []), "\(version)")
      #expect(types.intersection(first) == (parts[0] >= 3 ? [] : first), "\(version)")
      let edits = parts[0] > 2 || (parts[0] == 2 && parts[1] >= 6)
      #expect(types.contains("AssetEditsV1") == edits, "\(version)")
      #expect(types.filter { $0.hasPrefix("AssetFaces") } == [edits ? "AssetFacesV2" : "AssetFacesV1"], "\(version)")
    }
    #expect(types("2.6.0").contains("AssetEditsV1"))
  }

  /// By the feature level alone, as the Flutter app asks (fixtures/sync, request_types_gallery_declared declares both at level 0).
  @Test func aSingleTypeResetIsAskedForFromImmich4On() {
    #expect(!types("5.12.0", all).contains("PendingResetV1"))
    #expect(types("4.0.0", level: 3).contains("PendingResetV1"))
    #expect(types("6.0.0", all.union(["PendingResetV1"]), level: 3).contains("PendingResetV1"))
    #expect(!types("6.0.0", all.union(["PendingResetV1"]), level: 2).contains("PendingResetV1"))
    #expect(!types("4.0.0", level: 2).contains("PendingResetV1"))
  }

  @Test func pinnedAlbumsAreAskedForFromImmich4sAlbumPinningOnInsteadOfTheSecondVersion() {
    for (level, declared) in [(4, nil), (4, all), (5, Set<String>())] as [(Int, Set<String>?)] {
      #expect(Set(types("6.0.0", declared, level: level).filter { $0.hasPrefix("Albums") }) == ["AlbumsV3"], "\(level)")
    }
    for level in 0...3 {
      #expect(Set(types("6.0.0", all, level: level).filter { $0.hasPrefix("Albums") }) == ["AlbumsV2"], "\(level)")
    }
    #expect(Set(types("2.5.0").filter { $0.hasPrefix("Albums") }) == ["AlbumsV1"])
  }

  @Test func absentIsNotEmpty() throws {
    func facts(_ features: String?) throws -> SyncServerFacts {
      let version = try #require(JSONObject(parsing: #"{"major":5,"minor":12,"patch":0}"#))
      return try #require(SyncServerFacts.of(version: version, features: features.flatMap { JSONObject(parsing: $0) }))
    }
    #expect(try facts(nil).declared == nil)
    #expect(try facts(nil).kind == .unknown)
    #expect(try facts("{}").declared == nil)
    #expect(try facts("{}").kind == .stock)
    #expect(try facts(#"{"peopleStatistics":false}"#).kind == .gallery)
    #expect(try facts(#"{"syncRequestTypes":null}"#).declared == nil)
    #expect(try facts(#"{"syncRequestTypes":[]}"#).declared == [])
    #expect(try facts(#"{"syncRequestTypes":["SharedSpacesV1",3]}"#).declared == ["SharedSpacesV1"])
    #expect(SyncServerFacts.of(version: .empty, features: nil) == nil)
  }

  /// Gallery 1379 (specs/2026-12-04-space-people-sync-design.md): a space's people are built here only after a stream that asked
  /// for all five of their types and held none of their lines back.
  @Test func thePeopleOfSpacesAreBuiltHereOnlyAfterAStreamThatAskedForAllFiveAndHeldNoneOfTheirLines() {
    let asked = requestTypes(SyncServerFacts(major: 5, minor: 12, patch: 0, declared: all))
    #expect(spacePeopleSynced(asked, held: []))
    #expect(spacePeopleSynced(asked, held: ["MemoryV2"]), "another type held back says nothing about them")
    for held in [
      "SharedSpacePersonV1", "SharedSpacePersonDeleteV1", "SharedSpacePersonFaceDeleteV1", "SharedSpaceAssetFaceUpdateV1",
      "SharedSpacePersonAliasV1", "FaceIdentityFavoriteDeleteV1", "PersonIdentityV1",
    ] {
      #expect(!spacePeopleSynced(asked, held: [held]), "\(held)")
    }
    for missing in spacePeople {
      let without = requestTypes(SyncServerFacts(major: 5, minor: 12, patch: 0, declared: all.subtracting([missing])))
      #expect(!spacePeopleSynced(without, held: []), "\(missing)")
    }
    // A server that declares nothing is asked for none of them, whatever its version: they are younger than the declaration.
    for version in versions {
      #expect(types(version).isDisjoint(with: spacePeople), "\(version)")
      let parts = version.split(separator: ".").compactMap { Int($0) }
      #expect(!spacePeopleSynced(requestTypes(SyncServerFacts(major: parts[0], minor: parts[1], patch: parts[2], kind: .gallery)), held: []), "\(version)")
    }
  }
}
