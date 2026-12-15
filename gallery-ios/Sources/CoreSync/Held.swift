import CoreDB

extension SyncEntity {
  /// The tables a line of this type can put a row into. Deletes and flags bring none. `SyncHeldTests` holds it against the
  /// readers.
  var brings: Set<RemoteTable> {
    switch self {
    case .AssetEditV1: [.assetEdit]
    case .AssetFaceV1, .AssetFaceV2, .AssetFaceV3, .SharedSpaceAssetFaceCreateV1, .SharedSpaceAssetFaceUpdateV1,
         .SharedSpaceAssetFaceBackfillV1:
      [.assetFace]
    case .SharedSpacePersonV1, .SharedSpacePersonBackfillV1: [.sharedSpacePerson]
    case .SharedSpacePersonFaceV1, .SharedSpacePersonFaceBackfillV1: [.sharedSpacePersonFace]
    case .SharedSpacePersonAliasV1: [.sharedSpacePersonAlias]
    case .FaceIdentityFavoriteV1: [.faceIdentityFavorite]
    case .PersonIdentityV1: [.personIdentity]
    case .AssetOcrV1: [.assetOcr]
    case .AuthUserV1, .AuthUserV2: [.authUser]
    case .LibraryV1: [.library]
    case .MemoryV1, .MemoryV2: [.memory]
    case .MemoryToAssetV1, .MemoryToAssetV2: [.memoryAsset]
    case .PartnerV1: [.partner]
    case .PersonV1: [.person]
    case .AlbumV2, .AlbumV3: [.remoteAlbum]
    case .AlbumV1: [.remoteAlbum, .remoteAlbumUser]
    case .AlbumToAssetV1, .AlbumToAssetBackfillV1: [.remoteAlbumAsset]
    case .AlbumUserV1, .AlbumUserBackfillV1: [.remoteAlbumUser]
    case .AssetV1, .AssetV2, .PartnerAssetV1, .PartnerAssetV2, .PartnerAssetBackfillV1, .PartnerAssetBackfillV2,
         .AlbumAssetCreateV1, .AlbumAssetCreateV2, .AlbumAssetUpdateV1, .AlbumAssetUpdateV2, .AlbumAssetBackfillV1,
         .AlbumAssetBackfillV2, .SharedSpaceAssetCreateV1, .SharedSpaceAssetUpdateV1, .SharedSpaceAssetBackfillV1,
         .LibraryAssetCreateV1, .LibraryAssetBackfillV1, .SharedSpaceAlbumAssetCreateV1, .SharedSpaceAlbumAssetUpdateV1,
         .SharedSpaceAlbumAssetBackfillV1:
      [.remoteAsset]
    case .AssetMetadataV1: [.remoteAssetCloudId]
    case .AssetExifV1, .PartnerAssetExifV1, .PartnerAssetExifBackfillV1, .AlbumAssetExifCreateV1, .AlbumAssetExifUpdateV1,
         .AlbumAssetExifBackfillV1, .SharedSpaceAssetExifCreateV1, .SharedSpaceAssetExifUpdateV1,
         .SharedSpaceAssetExifBackfillV1, .LibraryAssetExifCreateV1, .LibraryAssetExifBackfillV1,
         .SharedSpaceAlbumAssetExifCreateV1, .SharedSpaceAlbumAssetExifUpdateV1, .SharedSpaceAlbumAssetExifBackfillV1:
      [.remoteExif]
    case .SharedSpaceV1: [.sharedSpace]
    case .SharedSpaceAlbumV1, .SharedSpaceAlbumBackfillV1: [.sharedSpaceAlbum]
    case .SharedSpaceAlbumToAssetV1, .SharedSpaceAlbumToAssetBackfillV1: [.sharedSpaceAlbumAsset]
    case .SharedSpaceAlbumFolderV1, .SharedSpaceAlbumFolderBackfillV1: [.sharedSpaceAlbumFolder]
    case .SharedSpaceAlbumHiddenV1, .SharedSpaceAlbumHiddenBackfillV1: [.sharedSpaceAlbumHidden]
    case .SharedSpaceAlbumLinkV1, .SharedSpaceAlbumLinkBackfillV1: [.sharedSpaceAlbumLink]
    case .SharedSpaceToAssetV1, .SharedSpaceToAssetBackfillV1: [.sharedSpaceAsset]
    case .SharedSpaceLibraryV1, .SharedSpaceLibraryBackfillV1: [.sharedSpaceLibrary]
    case .SharedSpaceMemberV1, .SharedSpaceMemberBackfillV1: [.sharedSpaceMember]
    case .StackV1, .PartnerStackV1, .PartnerStackBackfillV1, .SharedSpaceStackV1, .SharedSpaceStackBackfillV1,
         .SharedSpaceStackAlbumBackfillV1, .SharedSpaceStackLibraryBackfillV1:
      [.stack]
    case .UserV1: [.user]
    case .UserMetadataV1: [.userMetadata]
    case .UserDeleteV1, .PartnerDeleteV1, .AssetDeleteV1, .AssetEditDeleteV1, .AssetMetadataDeleteV1, .AssetOcrDeleteV1,
         .AssetFavoriteV1, .AssetFavoriteDeleteV1, .PartnerAssetDeleteV1, .StackDeleteV1, .PartnerStackDeleteV1,
         .AlbumDeleteV1, .AlbumUserDeleteV1, .AlbumToAssetDeleteV1, .MemoryDeleteV1, .MemoryToAssetDeleteV1,
         .PersonDeleteV1, .AssetFaceDeleteV1, .UserMetadataDeleteV1, .SharedSpaceDeleteV1, .SharedSpaceMemberDeleteV1,
         .SharedSpaceToAssetDeleteV1, .SharedSpaceStackDeleteV1, .LibraryDeleteV1, .LibraryAssetDeleteV1,
         .SharedSpaceLibraryDeleteV1, .SharedSpaceAlbumDeleteV1, .SharedSpaceAlbumLinkDeleteV1,
         .SharedSpaceAlbumFolderDeleteV1, .SharedSpaceAlbumHiddenDeleteV1, .SharedSpaceAlbumToAssetDeleteV1,
         .SharedSpacePersonDeleteV1, .SharedSpacePersonFaceDeleteV1, .SharedSpacePersonAliasDeleteV1,
         .FaceIdentityFavoriteDeleteV1, .PersonIdentityDeleteV1, .SyncAckV1,
         .SyncPendingResetV1, .SyncResetV1, .SyncCompleteV1:
      []
    }
  }

  /// Is about the viewer's own photos: which there are, with which bytes, where, in the trash or not. Their details decide
  /// nothing.
  fileprivate var decidesBackup: Bool {
    switch self {
    case .AssetV1, .AssetV2, .AssetDeleteV1, .SyncPendingResetV1: true
    default: false
    }
  }
}

/// What says something about a row of a table, and nothing without it.
private let about: [RemoteTable: Set<RemoteTable>] = [
  .remoteAsset: [
    .remoteExif, .remoteAssetCloudId, .assetEdit, .assetOcr, .assetFace, .stack, .remoteAlbumAsset, .memoryAsset,
    .sharedSpaceAsset, .sharedSpaceAlbumAsset,
  ],
  .remoteAlbum: [.remoteAlbumAsset, .remoteAlbumUser],
  .memory: [.memoryAsset],
  .library: [.sharedSpaceLibrary],
  .sharedSpace: [
    .sharedSpaceMember, .sharedSpaceAsset, .sharedSpaceLibrary, .sharedSpaceAlbumLink, .sharedSpaceAlbumFolder,
    .sharedSpaceAlbumHidden, .sharedSpacePerson, .sharedSpacePersonFace,
  ],
  .sharedSpacePerson: [.sharedSpacePersonFace, .sharedSpacePersonAlias],
  .sharedSpaceAlbum: [.sharedSpaceAlbumAsset, .sharedSpaceAlbumLink, .sharedSpaceAlbumHidden],
]

/// A type of a later server decides when it is the next form of one that does, or of the protocol itself.
private func decidesBackup(_ type: String) -> Bool {
  if let known = SyncEntity(rawValue: type) { return known.decidesBackup }
  return type.hasPrefix("Sync") || type.wholeMatch(of: /Asset(Delete)?V[0-9]+/) != nil
}

/// What follows from `types` being held back: an unknown one may have brought anything.
func heldBack(_ types: Set<String>) -> HeldBack {
  let brought = types.reduce(into: Set<RemoteTable>()) { all, type in
    all.formUnion(SyncEntity(rawValue: type)?.brings ?? Set(RemoteTable.allCases))
  }
  return HeldBack(
    types: Dictionary(uniqueKeysWithValues: types.map { ($0, decidesBackup($0)) }),
    keep: brought.reduce(into: brought) { $0.formUnion(about[$1] ?? []) }
  )
}
