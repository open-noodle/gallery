package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.model.ServerKind

/** Every request type this app may send, with the entity types it brings. Named as on the wire. */
internal enum class SyncRequest(vararg val brings: SyncEntity) {
  AuthUsersV1(SyncEntity.AuthUserV1),
  AuthUsersV2(SyncEntity.AuthUserV2),
  UsersV1(SyncEntity.UserV1, SyncEntity.UserDeleteV1),
  AssetsV1(SyncEntity.AssetV1, SyncEntity.AssetDeleteV1),
  AssetsV2(SyncEntity.AssetV2, SyncEntity.AssetDeleteV1),
  AssetExifsV1(SyncEntity.AssetExifV1),
  AssetEditsV1(SyncEntity.AssetEditV1, SyncEntity.AssetEditDeleteV1),
  AssetMetadataV1(SyncEntity.AssetMetadataV1, SyncEntity.AssetMetadataDeleteV1),
  PartnersV1(SyncEntity.PartnerV1, SyncEntity.PartnerDeleteV1),
  PartnerAssetsV1(SyncEntity.PartnerAssetV1, SyncEntity.PartnerAssetBackfillV1, SyncEntity.PartnerAssetDeleteV1),
  PartnerAssetsV2(SyncEntity.PartnerAssetV2, SyncEntity.PartnerAssetBackfillV2, SyncEntity.PartnerAssetDeleteV1),
  PartnerAssetExifsV1(SyncEntity.PartnerAssetExifV1, SyncEntity.PartnerAssetExifBackfillV1),
  AlbumsV1(SyncEntity.AlbumV1, SyncEntity.AlbumDeleteV1),
  AlbumsV2(SyncEntity.AlbumV2, SyncEntity.AlbumDeleteV1),
  AlbumsV3(SyncEntity.AlbumV3, SyncEntity.AlbumDeleteV1),
  AlbumUsersV1(SyncEntity.AlbumUserV1, SyncEntity.AlbumUserBackfillV1, SyncEntity.AlbumUserDeleteV1),
  AlbumAssetsV1(SyncEntity.AlbumAssetCreateV1, SyncEntity.AlbumAssetUpdateV1, SyncEntity.AlbumAssetBackfillV1),
  AlbumAssetsV2(SyncEntity.AlbumAssetCreateV2, SyncEntity.AlbumAssetUpdateV2, SyncEntity.AlbumAssetBackfillV2),
  AlbumAssetExifsV1(SyncEntity.AlbumAssetExifCreateV1, SyncEntity.AlbumAssetExifUpdateV1, SyncEntity.AlbumAssetExifBackfillV1),
  AlbumToAssetsV1(SyncEntity.AlbumToAssetV1, SyncEntity.AlbumToAssetBackfillV1, SyncEntity.AlbumToAssetDeleteV1),
  MemoriesV1(SyncEntity.MemoryV1, SyncEntity.MemoryDeleteV1),
  MemoriesV2(SyncEntity.MemoryV2, SyncEntity.MemoryDeleteV1),
  MemoryToAssetsV1(SyncEntity.MemoryToAssetV1, SyncEntity.MemoryToAssetDeleteV1),
  MemoryToAssetsV2(SyncEntity.MemoryToAssetV2, SyncEntity.MemoryToAssetDeleteV1),
  StacksV1(SyncEntity.StackV1, SyncEntity.StackDeleteV1),
  PartnerStacksV1(SyncEntity.PartnerStackV1, SyncEntity.PartnerStackBackfillV1, SyncEntity.PartnerStackDeleteV1),
  UserMetadataV1(SyncEntity.UserMetadataV1, SyncEntity.UserMetadataDeleteV1),
  PeopleV1(SyncEntity.PersonV1, SyncEntity.PersonDeleteV1),
  AssetFacesV1(SyncEntity.AssetFaceV1, SyncEntity.AssetFaceDeleteV1),
  AssetFacesV2(SyncEntity.AssetFaceV2, SyncEntity.AssetFaceDeleteV1),
  AssetFacesV3(SyncEntity.AssetFaceV3, SyncEntity.AssetFaceDeleteV1),
  AssetOcrV1(SyncEntity.AssetOcrV1, SyncEntity.AssetOcrDeleteV1),
  PendingResetV1(SyncEntity.SyncPendingResetV1),

  SharedSpacesV1(SyncEntity.SharedSpaceV1, SyncEntity.SharedSpaceDeleteV1),
  SharedSpaceMembersV1(SyncEntity.SharedSpaceMemberV1, SyncEntity.SharedSpaceMemberBackfillV1, SyncEntity.SharedSpaceMemberDeleteV1),
  SharedSpaceAssetsV1(SyncEntity.SharedSpaceAssetCreateV1, SyncEntity.SharedSpaceAssetUpdateV1, SyncEntity.SharedSpaceAssetBackfillV1),
  SharedSpaceAssetExifsV1(
    SyncEntity.SharedSpaceAssetExifCreateV1, SyncEntity.SharedSpaceAssetExifUpdateV1, SyncEntity.SharedSpaceAssetExifBackfillV1,
  ),
  SharedSpaceToAssetsV1(SyncEntity.SharedSpaceToAssetV1, SyncEntity.SharedSpaceToAssetBackfillV1, SyncEntity.SharedSpaceToAssetDeleteV1),
  SharedSpaceStacksV1(
    SyncEntity.SharedSpaceStackV1, SyncEntity.SharedSpaceStackBackfillV1, SyncEntity.SharedSpaceStackAlbumBackfillV1,
    SyncEntity.SharedSpaceStackLibraryBackfillV1, SyncEntity.SharedSpaceStackDeleteV1,
  ),
  LibrariesV1(SyncEntity.LibraryV1, SyncEntity.LibraryDeleteV1),
  LibraryAssetsV1(SyncEntity.LibraryAssetCreateV1, SyncEntity.LibraryAssetBackfillV1, SyncEntity.LibraryAssetDeleteV1),
  LibraryAssetExifsV1(SyncEntity.LibraryAssetExifCreateV1, SyncEntity.LibraryAssetExifBackfillV1),
  SharedSpaceLibrariesV1(
    SyncEntity.SharedSpaceLibraryV1, SyncEntity.SharedSpaceLibraryBackfillV1, SyncEntity.SharedSpaceLibraryDeleteV1,
  ),
  SharedSpaceAlbumsV1(SyncEntity.SharedSpaceAlbumV1, SyncEntity.SharedSpaceAlbumBackfillV1, SyncEntity.SharedSpaceAlbumDeleteV1),
  SharedSpaceAlbumLinksV1(
    SyncEntity.SharedSpaceAlbumLinkV1, SyncEntity.SharedSpaceAlbumLinkBackfillV1, SyncEntity.SharedSpaceAlbumLinkDeleteV1,
  ),
  SharedSpaceAlbumFoldersV1(
    SyncEntity.SharedSpaceAlbumFolderV1, SyncEntity.SharedSpaceAlbumFolderBackfillV1, SyncEntity.SharedSpaceAlbumFolderDeleteV1,
  ),
  SharedSpaceAlbumToAssetsV1(
    SyncEntity.SharedSpaceAlbumToAssetV1, SyncEntity.SharedSpaceAlbumToAssetBackfillV1, SyncEntity.SharedSpaceAlbumToAssetDeleteV1,
  ),
  SharedSpaceAlbumAssetsV1(
    SyncEntity.SharedSpaceAlbumAssetCreateV1, SyncEntity.SharedSpaceAlbumAssetUpdateV1, SyncEntity.SharedSpaceAlbumAssetBackfillV1,
  ),
  SharedSpaceAlbumAssetExifsV1(
    SyncEntity.SharedSpaceAlbumAssetExifCreateV1, SyncEntity.SharedSpaceAlbumAssetExifUpdateV1,
    SyncEntity.SharedSpaceAlbumAssetExifBackfillV1,
  ),
  SharedSpaceAlbumHiddensV1(
    SyncEntity.SharedSpaceAlbumHiddenV1, SyncEntity.SharedSpaceAlbumHiddenBackfillV1, SyncEntity.SharedSpaceAlbumHiddenDeleteV1,
  ),
  AssetFavoritesV1(SyncEntity.AssetFavoriteV1, SyncEntity.AssetFavoriteDeleteV1),
  SharedSpacePeopleV1(SyncEntity.SharedSpacePersonV1, SyncEntity.SharedSpacePersonBackfillV1, SyncEntity.SharedSpacePersonDeleteV1),
  SharedSpaceAssetFacesV1(
    SyncEntity.SharedSpaceAssetFaceCreateV1, SyncEntity.SharedSpaceAssetFaceUpdateV1, SyncEntity.SharedSpaceAssetFaceBackfillV1,
  ),
  SharedSpacePersonFacesV1(
    SyncEntity.SharedSpacePersonFaceV1, SyncEntity.SharedSpacePersonFaceBackfillV1, SyncEntity.SharedSpacePersonFaceDeleteV1,
  ),
  SharedSpacePersonAliasesV1(SyncEntity.SharedSpacePersonAliasV1, SyncEntity.SharedSpacePersonAliasDeleteV1),
  SpacePersonFavoritesV1(
    SyncEntity.FaceIdentityFavoriteV1, SyncEntity.FaceIdentityFavoriteDeleteV1, SyncEntity.PersonIdentityV1, SyncEntity.PersonIdentityDeleteV1,
  ),
}

/** What decides the request. [declared] is null where the server declares nothing, which is not an empty list. */
internal data class SyncServerFacts(
  val major: Int, val minor: Int, val patch: Int, val featureLevel: Int, val declared: Set<String>?, val kind: ServerKind,
) {
  fun atLeast(major: Int, minor: Int) = this.major > major || (this.major == major && this.minor >= minor)

  /** 5.0.0 itself has none to sync. */
  val hasSpaces get() = kind == ServerKind.Gallery && (major > 5 || (major == 5 && (minor > 0 || patch > 0)))
}

private val SPACES = listOf(
  SyncRequest.SharedSpacesV1, SyncRequest.SharedSpaceMembersV1, SyncRequest.SharedSpaceAssetsV1, SyncRequest.SharedSpaceAssetExifsV1,
  SyncRequest.SharedSpaceToAssetsV1, SyncRequest.LibrariesV1, SyncRequest.LibraryAssetsV1, SyncRequest.LibraryAssetExifsV1,
  SyncRequest.SharedSpaceLibrariesV1,
)

private val SPACE_ALBUMS = listOf(
  SyncRequest.SharedSpaceAlbumsV1, SyncRequest.SharedSpaceAlbumLinksV1, SyncRequest.SharedSpaceAlbumToAssetsV1,
  SyncRequest.SharedSpaceAlbumAssetsV1, SyncRequest.SharedSpaceAlbumAssetExifsV1,
)

private val FORK = SPACES + SPACE_ALBUMS + SyncRequest.SharedSpaceAlbumHiddensV1

/** Younger than the declaration, so never sent without one. Space people came with 5.12 (specs/2026-12-04-space-people-sync-design.md). */
private val DECLARED_ONLY = listOf(
  SyncRequest.SharedSpaceAlbumFoldersV1, SyncRequest.AssetFavoritesV1, SyncRequest.SharedSpaceStacksV1, SyncRequest.SharedSpacePeopleV1,
  SyncRequest.SharedSpaceAssetFacesV1, SyncRequest.SharedSpacePersonFacesV1, SyncRequest.SharedSpacePersonAliasesV1,
  SyncRequest.SpacePersonFavoritesV1,
)

private val SPACE_PEOPLE = listOf(
  SyncRequest.SharedSpacePeopleV1, SyncRequest.SharedSpaceAssetFacesV1, SyncRequest.SharedSpacePersonFacesV1,
  SyncRequest.SharedSpacePersonAliasesV1, SyncRequest.SpacePersonFavoritesV1,
)

/** A stream of [types] that held back [held] brought the people of spaces in full, so that their lists can be built here. */
internal fun spacePeopleSynced(types: List<SyncRequest>, held: Set<String>): Boolean =
  types.containsAll(SPACE_PEOPLE) && SPACE_PEOPLE.none { request -> request.brings.any { it.name in held } }

/**
 * The types to ask [server] for. One it does not know fails the whole stream on every server before 5.8, so a declaration
 * decides alone where there is one, and the version otherwise: space albums came with 5.2.0, hidden ones with 5.6.0, and
 * declarations with 5.2.3. (The Flutter app asks for both from 5.0.1 on, which 5.1.0 to 5.2.2 answer with 400.) A server whose
 * features were never read is asked for what every server has: one more type would end the whole stream of a stock Immich, and a
 * Gallery is asked for its own at the next sync. So Immich 5, which is to drop the older faces, fails until its features were read once.
 */
internal fun requestTypes(server: SyncServerFacts): List<SyncRequest> {
  fun declares(type: SyncRequest) = server.declared?.contains(type.name) ?: false
  // Immich declares nothing and has had these since 3.3.0, as its own app asks. Its version 5 is to drop the older faces.
  val immich33 = server.kind == ServerKind.Stock && server.atLeast(3, 3)
  fun newest(newer: SyncRequest, older: SyncRequest, known: Boolean = declares(newer) || immich33) = if (known) newer else older
  val v2 = server.atLeast(3, 0)
  return buildList {
    add(newest(SyncRequest.AuthUsersV2, SyncRequest.AuthUsersV1))
    add(SyncRequest.UsersV1)
    add(newest(SyncRequest.AssetsV2, SyncRequest.AssetsV1, v2))
    add(SyncRequest.AssetExifsV1)
    if (server.atLeast(2, 6)) add(SyncRequest.AssetEditsV1)
    add(SyncRequest.AssetMetadataV1)
    add(SyncRequest.PartnersV1)
    add(newest(SyncRequest.PartnerAssetsV2, SyncRequest.PartnerAssetsV1, v2))
    add(SyncRequest.PartnerAssetExifsV1)
    add(if (server.featureLevel >= ALBUM_PINNING) SyncRequest.AlbumsV3 else newest(SyncRequest.AlbumsV2, SyncRequest.AlbumsV1, v2))
    add(SyncRequest.AlbumUsersV1)
    add(newest(SyncRequest.AlbumAssetsV2, SyncRequest.AlbumAssetsV1, v2))
    add(SyncRequest.AlbumAssetExifsV1)
    add(SyncRequest.AlbumToAssetsV1)
    add(newest(SyncRequest.MemoriesV2, SyncRequest.MemoriesV1))
    add(newest(SyncRequest.MemoryToAssetsV2, SyncRequest.MemoryToAssetsV1))
    add(SyncRequest.StacksV1)
    add(SyncRequest.PartnerStacksV1)
    add(SyncRequest.UserMetadataV1)
    add(SyncRequest.PeopleV1)
    add(newest(SyncRequest.AssetFacesV3, newest(SyncRequest.AssetFacesV2, SyncRequest.AssetFacesV1, server.atLeast(2, 6))))
    if (v2) add(SyncRequest.AssetOcrV1)
    if (server.featureLevel >= PENDING_RESET) add(SyncRequest.PendingResetV1)
    if (server.declared != null) {
      addAll((FORK + DECLARED_ONLY).filter(::declares))
    } else if (server.hasSpaces) {
      addAll(SPACES)
      if (server.atLeast(5, 2)) addAll(SPACE_ALBUMS)
      if (server.atLeast(5, 6)) add(SyncRequest.SharedSpaceAlbumHiddensV1)
    }
  }
}

/**
 * Immich 4's feature levels for `PendingResetV1` and `AlbumsV3`. Like the Flutter app (`ServerVersion.supportsSyncPendingReset`,
 * `supportsAlbumPinning`) these go by the level alone, not by a declaration: a Gallery server's level is Immich's, so it does not
 * lie as its version does, and fixtures/sync records a server that declares both at level 1 being asked for neither.
 */
private const val PENDING_RESET = 3
private const val ALBUM_PINNING = 4
