import CoreModel

/// Every request type this app may send, with the entity types it brings. Named as on the wire.
enum SyncRequest: String, CaseIterable, Sendable {
  case AuthUsersV1, AuthUsersV2, UsersV1, AssetsV1, AssetsV2, AssetExifsV1, AssetEditsV1, AssetMetadataV1, PartnersV1,
    PartnerAssetsV1, PartnerAssetsV2, PartnerAssetExifsV1, AlbumsV1, AlbumsV2, AlbumsV3, AlbumUsersV1, AlbumAssetsV1, AlbumAssetsV2,
    AlbumAssetExifsV1, AlbumToAssetsV1, MemoriesV1, MemoriesV2, MemoryToAssetsV1, MemoryToAssetsV2, StacksV1,
    PartnerStacksV1, UserMetadataV1, PeopleV1, AssetFacesV1, AssetFacesV2, AssetFacesV3, AssetOcrV1, PendingResetV1

  case SharedSpacesV1, SharedSpaceMembersV1, SharedSpaceAssetsV1, SharedSpaceAssetExifsV1, SharedSpaceToAssetsV1,
    SharedSpaceStacksV1, LibrariesV1, LibraryAssetsV1, LibraryAssetExifsV1, SharedSpaceLibrariesV1, SharedSpaceAlbumsV1,
    SharedSpaceAlbumLinksV1, SharedSpaceAlbumFoldersV1, SharedSpaceAlbumToAssetsV1, SharedSpaceAlbumAssetsV1,
    SharedSpaceAlbumAssetExifsV1, SharedSpaceAlbumHiddensV1, AssetFavoritesV1

  /// Space people (specs/2026-12-04-space-people-sync-design.md): their faces are rows of asset_face like the viewer's own.
  case SharedSpacePeopleV1, SharedSpaceAssetFacesV1, SharedSpacePersonFacesV1, SharedSpacePersonAliasesV1, SpacePersonFavoritesV1

  var brings: [SyncEntity] {
    switch self {
    case .AuthUsersV1: [.AuthUserV1]
    case .AuthUsersV2: [.AuthUserV2]
    case .UsersV1: [.UserV1, .UserDeleteV1]
    case .AssetsV1: [.AssetV1, .AssetDeleteV1]
    case .AssetsV2: [.AssetV2, .AssetDeleteV1]
    case .AssetExifsV1: [.AssetExifV1]
    case .AssetEditsV1: [.AssetEditV1, .AssetEditDeleteV1]
    case .AssetMetadataV1: [.AssetMetadataV1, .AssetMetadataDeleteV1]
    case .PartnersV1: [.PartnerV1, .PartnerDeleteV1]
    case .PartnerAssetsV1: [.PartnerAssetV1, .PartnerAssetBackfillV1, .PartnerAssetDeleteV1]
    case .PartnerAssetsV2: [.PartnerAssetV2, .PartnerAssetBackfillV2, .PartnerAssetDeleteV1]
    case .PartnerAssetExifsV1: [.PartnerAssetExifV1, .PartnerAssetExifBackfillV1]
    case .AlbumsV1: [.AlbumV1, .AlbumDeleteV1]
    case .AlbumsV2: [.AlbumV2, .AlbumDeleteV1]
    case .AlbumsV3: [.AlbumV3, .AlbumDeleteV1]
    case .AlbumUsersV1: [.AlbumUserV1, .AlbumUserBackfillV1, .AlbumUserDeleteV1]
    case .AlbumAssetsV1: [.AlbumAssetCreateV1, .AlbumAssetUpdateV1, .AlbumAssetBackfillV1]
    case .AlbumAssetsV2: [.AlbumAssetCreateV2, .AlbumAssetUpdateV2, .AlbumAssetBackfillV2]
    case .AlbumAssetExifsV1: [.AlbumAssetExifCreateV1, .AlbumAssetExifUpdateV1, .AlbumAssetExifBackfillV1]
    case .AlbumToAssetsV1: [.AlbumToAssetV1, .AlbumToAssetBackfillV1, .AlbumToAssetDeleteV1]
    case .MemoriesV1: [.MemoryV1, .MemoryDeleteV1]
    case .MemoriesV2: [.MemoryV2, .MemoryDeleteV1]
    case .MemoryToAssetsV1: [.MemoryToAssetV1, .MemoryToAssetDeleteV1]
    case .MemoryToAssetsV2: [.MemoryToAssetV2, .MemoryToAssetDeleteV1]
    case .StacksV1: [.StackV1, .StackDeleteV1]
    case .PartnerStacksV1: [.PartnerStackV1, .PartnerStackBackfillV1, .PartnerStackDeleteV1]
    case .UserMetadataV1: [.UserMetadataV1, .UserMetadataDeleteV1]
    case .PeopleV1: [.PersonV1, .PersonDeleteV1]
    case .AssetFacesV1: [.AssetFaceV1, .AssetFaceDeleteV1]
    case .AssetFacesV2: [.AssetFaceV2, .AssetFaceDeleteV1]
    case .AssetFacesV3: [.AssetFaceV3, .AssetFaceDeleteV1]
    case .AssetOcrV1: [.AssetOcrV1, .AssetOcrDeleteV1]
    case .PendingResetV1: [.SyncPendingResetV1]
    case .SharedSpacesV1: [.SharedSpaceV1, .SharedSpaceDeleteV1]
    case .SharedSpaceMembersV1: [.SharedSpaceMemberV1, .SharedSpaceMemberBackfillV1, .SharedSpaceMemberDeleteV1]
    case .SharedSpaceAssetsV1: [.SharedSpaceAssetCreateV1, .SharedSpaceAssetUpdateV1, .SharedSpaceAssetBackfillV1]
    case .SharedSpaceAssetExifsV1: [.SharedSpaceAssetExifCreateV1, .SharedSpaceAssetExifUpdateV1,
      .SharedSpaceAssetExifBackfillV1]
    case .SharedSpaceToAssetsV1: [.SharedSpaceToAssetV1, .SharedSpaceToAssetBackfillV1, .SharedSpaceToAssetDeleteV1]
    case .SharedSpaceStacksV1: [.SharedSpaceStackV1, .SharedSpaceStackBackfillV1, .SharedSpaceStackAlbumBackfillV1,
      .SharedSpaceStackLibraryBackfillV1, .SharedSpaceStackDeleteV1]
    case .LibrariesV1: [.LibraryV1, .LibraryDeleteV1]
    case .LibraryAssetsV1: [.LibraryAssetCreateV1, .LibraryAssetBackfillV1, .LibraryAssetDeleteV1]
    case .LibraryAssetExifsV1: [.LibraryAssetExifCreateV1, .LibraryAssetExifBackfillV1]
    case .SharedSpaceLibrariesV1: [.SharedSpaceLibraryV1, .SharedSpaceLibraryBackfillV1, .SharedSpaceLibraryDeleteV1]
    case .SharedSpaceAlbumsV1: [.SharedSpaceAlbumV1, .SharedSpaceAlbumBackfillV1, .SharedSpaceAlbumDeleteV1]
    case .SharedSpaceAlbumLinksV1: [.SharedSpaceAlbumLinkV1, .SharedSpaceAlbumLinkBackfillV1, .SharedSpaceAlbumLinkDeleteV1]
    case .SharedSpaceAlbumFoldersV1: [.SharedSpaceAlbumFolderV1, .SharedSpaceAlbumFolderBackfillV1,
      .SharedSpaceAlbumFolderDeleteV1]
    case .SharedSpaceAlbumToAssetsV1: [.SharedSpaceAlbumToAssetV1, .SharedSpaceAlbumToAssetBackfillV1,
      .SharedSpaceAlbumToAssetDeleteV1]
    case .SharedSpaceAlbumAssetsV1: [.SharedSpaceAlbumAssetCreateV1, .SharedSpaceAlbumAssetUpdateV1,
      .SharedSpaceAlbumAssetBackfillV1]
    case .SharedSpaceAlbumAssetExifsV1: [.SharedSpaceAlbumAssetExifCreateV1, .SharedSpaceAlbumAssetExifUpdateV1,
      .SharedSpaceAlbumAssetExifBackfillV1]
    case .SharedSpaceAlbumHiddensV1: [.SharedSpaceAlbumHiddenV1, .SharedSpaceAlbumHiddenBackfillV1,
      .SharedSpaceAlbumHiddenDeleteV1]
    case .AssetFavoritesV1: [.AssetFavoriteV1, .AssetFavoriteDeleteV1]
    case .SharedSpacePeopleV1: [.SharedSpacePersonV1, .SharedSpacePersonBackfillV1, .SharedSpacePersonDeleteV1]
    case .SharedSpaceAssetFacesV1: [.SharedSpaceAssetFaceCreateV1, .SharedSpaceAssetFaceUpdateV1, .SharedSpaceAssetFaceBackfillV1]
    case .SharedSpacePersonFacesV1: [.SharedSpacePersonFaceV1, .SharedSpacePersonFaceBackfillV1, .SharedSpacePersonFaceDeleteV1]
    case .SharedSpacePersonAliasesV1: [.SharedSpacePersonAliasV1, .SharedSpacePersonAliasDeleteV1]
    case .SpacePersonFavoritesV1: [.FaceIdentityFavoriteV1, .FaceIdentityFavoriteDeleteV1, .PersonIdentityV1, .PersonIdentityDeleteV1]
    }
  }
}

/// What decides the request. `declared` is nil where the server declares nothing, which is not an empty list.
struct SyncServerFacts: Sendable {
  let major: Int
  let minor: Int
  let patch: Int
  var featureLevel = 0
  var declared: Set<String>?
  var kind = ServerKind.unknown

  func atLeast(_ major: Int, _ minor: Int, _ patch: Int = 0) -> Bool { (self.major, self.minor, self.patch) >= (major, minor, patch) }

  /// From the server's version and features. Nil when it says no version.
  static func of(version: JSONObject, features: JSONObject?) -> SyncServerFacts? {
    guard let major = version.int("major"), let minor = version.int("minor"), let patch = version.int("patch") else { return nil }
    let declared = features?.list("syncRequestTypes").map { Set($0.compactMap { $0 as? String }) }
    return SyncServerFacts(
      major: major, minor: minor, patch: patch, featureLevel: version.int("featureLevel") ?? 0, declared: declared,
      kind: ServerKind(featuresRead: features != nil, declaredSyncTypes: declared, peopleStatistics: features?["peopleStatistics"].map { $0 as? Bool ?? false })
    )
  }
}

private let spaces: [SyncRequest] = [
  .SharedSpacesV1, .SharedSpaceMembersV1, .SharedSpaceAssetsV1, .SharedSpaceAssetExifsV1, .SharedSpaceToAssetsV1, .LibrariesV1,
  .LibraryAssetsV1, .LibraryAssetExifsV1, .SharedSpaceLibrariesV1,
]

private let spaceAlbums: [SyncRequest] = [
  .SharedSpaceAlbumsV1, .SharedSpaceAlbumLinksV1, .SharedSpaceAlbumToAssetsV1, .SharedSpaceAlbumAssetsV1,
  .SharedSpaceAlbumAssetExifsV1,
]

private let hiddenSpaceAlbums: [SyncRequest] = [.SharedSpaceAlbumHiddensV1]

/// Younger than the declaration, so never sent without one. Space people came with gallery 1379.
private let declaredOnly: [SyncRequest] = [.SharedSpaceAlbumFoldersV1, .AssetFavoritesV1, .SharedSpaceStacksV1] + spacePeople

private let spacePeople: [SyncRequest] = [
  .SharedSpacePeopleV1, .SharedSpaceAssetFacesV1, .SharedSpacePersonFacesV1, .SharedSpacePersonAliasesV1, .SpacePersonFavoritesV1,
]

/// A complete stream of `types` that held back `held` brought the people of spaces in full, so that their lists can be built here.
func spacePeopleSynced(_ types: [SyncRequest], held: Set<String>) -> Bool {
  spacePeople.allSatisfy(types.contains) && !spacePeople.contains { $0.brings.contains { held.contains($0.rawValue) } }
}

/// Immich 4's feature levels for `PendingResetV1` and `AlbumsV3`. Like the Flutter app (`ServerVersion.supportsSyncPendingReset`,
/// `supportsAlbumPinning`) these go by the level alone, not by a declaration: a Gallery server's level is Immich's, so it does not
/// lie as its version does, and fixtures/sync records a server that declares both at level 0 being asked for neither.
private let pendingReset = 3
private let albumPinning = 4

/// The types to ask `server` for. One it does not know fails the whole stream on every server before 5.8, so a declaration
/// decides alone where there is one, and the version of a Gallery otherwise: space albums came with 5.2.0, hidden ones with
/// 5.6.0, and declarations with 5.2.3. Any other server is asked for Immich's alone. (The Flutter app asks for both from 5.0.1 on, which 5.1.0 to 5.2.2 answer with 400.)
func requestTypes(_ server: SyncServerFacts) -> [SyncRequest] {
  func declares(_ type: SyncRequest) -> Bool { server.declared?.contains(type.rawValue) ?? false }
  // Immich declares nothing and has had these since 3.3.0, as its own app asks. Its version 5 is to drop the older faces.
  let immich33 = server.kind == .stock && server.atLeast(3, 3)
  func newest(_ newer: SyncRequest, _ older: SyncRequest, if known: Bool? = nil) -> SyncRequest {
    known ?? (declares(newer) || immich33) ? newer : older
  }
  let v2 = server.atLeast(3, 0)
  var types: [SyncRequest] = [
    newest(.AuthUsersV2, .AuthUsersV1), .UsersV1, newest(.AssetsV2, .AssetsV1, if: v2), .AssetExifsV1,
  ]
  if server.atLeast(2, 6) { types.append(.AssetEditsV1) }
  types += [
    .AssetMetadataV1, .PartnersV1, newest(.PartnerAssetsV2, .PartnerAssetsV1, if: v2), .PartnerAssetExifsV1,
    server.featureLevel >= albumPinning ? .AlbumsV3 : newest(.AlbumsV2, .AlbumsV1, if: v2), .AlbumUsersV1, newest(.AlbumAssetsV2, .AlbumAssetsV1, if: v2), .AlbumAssetExifsV1,
    .AlbumToAssetsV1, newest(.MemoriesV2, .MemoriesV1), newest(.MemoryToAssetsV2, .MemoryToAssetsV1), .StacksV1,
    .PartnerStacksV1, .UserMetadataV1, .PeopleV1,
    newest(.AssetFacesV3, newest(.AssetFacesV2, .AssetFacesV1, if: server.atLeast(2, 6))),
  ]
  if v2 { types.append(.AssetOcrV1) }
  if server.featureLevel >= pendingReset { types.append(.PendingResetV1) }
  if server.declared != nil {
    types += (spaces + spaceAlbums + hiddenSpaceAlbums + declaredOnly).filter(declares)
  } else if server.kind == .gallery {
    if server.atLeast(5, 0, 1) { types += spaces }
    if server.atLeast(5, 2) { types += spaceAlbums }
    if server.atLeast(5, 6) { types += hiddenSpaceAlbums }
  }
  return types
}
