package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.db.HeldBack
import de.opennoodle.gallery.core.db.RemoteTable

/** The tables a line of this type can put a row into. Deletes and flags bring none. `SyncHeldTest` holds it against the readers. */
internal val SyncEntity.brings: Set<RemoteTable>
  get() = when (this) {
    SyncEntity.AssetEditV1 -> setOf(RemoteTable.AssetEdit)
    SyncEntity.AssetFaceV1, SyncEntity.AssetFaceV2, SyncEntity.AssetFaceV3, SyncEntity.SharedSpaceAssetFaceCreateV1,
    SyncEntity.SharedSpaceAssetFaceUpdateV1, SyncEntity.SharedSpaceAssetFaceBackfillV1
    -> setOf(RemoteTable.AssetFace)
    SyncEntity.SharedSpacePersonV1, SyncEntity.SharedSpacePersonBackfillV1 -> setOf(RemoteTable.SharedSpacePerson)
    SyncEntity.SharedSpacePersonFaceV1, SyncEntity.SharedSpacePersonFaceBackfillV1 -> setOf(RemoteTable.SharedSpacePersonFace)
    SyncEntity.SharedSpacePersonAliasV1 -> setOf(RemoteTable.SharedSpacePersonAlias)
    SyncEntity.FaceIdentityFavoriteV1 -> setOf(RemoteTable.FaceIdentityFavorite)
    SyncEntity.PersonIdentityV1 -> setOf(RemoteTable.PersonIdentity)
    SyncEntity.AssetOcrV1 -> setOf(RemoteTable.AssetOcr)
    SyncEntity.AuthUserV1, SyncEntity.AuthUserV2 -> setOf(RemoteTable.AuthUser)
    SyncEntity.LibraryV1 -> setOf(RemoteTable.Library)
    SyncEntity.MemoryV1, SyncEntity.MemoryV2 -> setOf(RemoteTable.Memory)
    SyncEntity.MemoryToAssetV1, SyncEntity.MemoryToAssetV2 -> setOf(RemoteTable.MemoryAsset)
    SyncEntity.PartnerV1 -> setOf(RemoteTable.Partner)
    SyncEntity.PersonV1 -> setOf(RemoteTable.Person)
    SyncEntity.AlbumV2, SyncEntity.AlbumV3 -> setOf(RemoteTable.RemoteAlbum)
    SyncEntity.AlbumV1 -> setOf(RemoteTable.RemoteAlbum, RemoteTable.RemoteAlbumUser)
    SyncEntity.AlbumToAssetV1, SyncEntity.AlbumToAssetBackfillV1 -> setOf(RemoteTable.RemoteAlbumAsset)
    SyncEntity.AlbumUserV1, SyncEntity.AlbumUserBackfillV1 -> setOf(RemoteTable.RemoteAlbumUser)
    SyncEntity.AssetV1, SyncEntity.AssetV2, SyncEntity.PartnerAssetV1, SyncEntity.PartnerAssetV2,
    SyncEntity.PartnerAssetBackfillV1, SyncEntity.PartnerAssetBackfillV2, SyncEntity.AlbumAssetCreateV1,
    SyncEntity.AlbumAssetCreateV2, SyncEntity.AlbumAssetUpdateV1, SyncEntity.AlbumAssetUpdateV2,
    SyncEntity.AlbumAssetBackfillV1, SyncEntity.AlbumAssetBackfillV2, SyncEntity.SharedSpaceAssetCreateV1,
    SyncEntity.SharedSpaceAssetUpdateV1, SyncEntity.SharedSpaceAssetBackfillV1, SyncEntity.LibraryAssetCreateV1,
    SyncEntity.LibraryAssetBackfillV1, SyncEntity.SharedSpaceAlbumAssetCreateV1, SyncEntity.SharedSpaceAlbumAssetUpdateV1,
    SyncEntity.SharedSpaceAlbumAssetBackfillV1
    -> setOf(RemoteTable.RemoteAsset)
    SyncEntity.AssetMetadataV1 -> setOf(RemoteTable.RemoteAssetCloudId)
    SyncEntity.AssetExifV1, SyncEntity.PartnerAssetExifV1, SyncEntity.PartnerAssetExifBackfillV1,
    SyncEntity.AlbumAssetExifCreateV1, SyncEntity.AlbumAssetExifUpdateV1, SyncEntity.AlbumAssetExifBackfillV1,
    SyncEntity.SharedSpaceAssetExifCreateV1, SyncEntity.SharedSpaceAssetExifUpdateV1,
    SyncEntity.SharedSpaceAssetExifBackfillV1, SyncEntity.LibraryAssetExifCreateV1, SyncEntity.LibraryAssetExifBackfillV1,
    SyncEntity.SharedSpaceAlbumAssetExifCreateV1, SyncEntity.SharedSpaceAlbumAssetExifUpdateV1,
    SyncEntity.SharedSpaceAlbumAssetExifBackfillV1
    -> setOf(RemoteTable.RemoteExif)
    SyncEntity.SharedSpaceV1 -> setOf(RemoteTable.SharedSpace)
    SyncEntity.SharedSpaceAlbumV1, SyncEntity.SharedSpaceAlbumBackfillV1 -> setOf(RemoteTable.SharedSpaceAlbum)
    SyncEntity.SharedSpaceAlbumToAssetV1, SyncEntity.SharedSpaceAlbumToAssetBackfillV1
    -> setOf(RemoteTable.SharedSpaceAlbumAsset)
    SyncEntity.SharedSpaceAlbumFolderV1, SyncEntity.SharedSpaceAlbumFolderBackfillV1
    -> setOf(RemoteTable.SharedSpaceAlbumFolder)
    SyncEntity.SharedSpaceAlbumHiddenV1, SyncEntity.SharedSpaceAlbumHiddenBackfillV1
    -> setOf(RemoteTable.SharedSpaceAlbumHidden)
    SyncEntity.SharedSpaceAlbumLinkV1, SyncEntity.SharedSpaceAlbumLinkBackfillV1
    -> setOf(RemoteTable.SharedSpaceAlbumLink)
    SyncEntity.SharedSpaceToAssetV1, SyncEntity.SharedSpaceToAssetBackfillV1 -> setOf(RemoteTable.SharedSpaceAsset)
    SyncEntity.SharedSpaceLibraryV1, SyncEntity.SharedSpaceLibraryBackfillV1 -> setOf(RemoteTable.SharedSpaceLibrary)
    SyncEntity.SharedSpaceMemberV1, SyncEntity.SharedSpaceMemberBackfillV1 -> setOf(RemoteTable.SharedSpaceMember)
    SyncEntity.StackV1, SyncEntity.PartnerStackV1, SyncEntity.PartnerStackBackfillV1, SyncEntity.SharedSpaceStackV1,
    SyncEntity.SharedSpaceStackBackfillV1, SyncEntity.SharedSpaceStackAlbumBackfillV1,
    SyncEntity.SharedSpaceStackLibraryBackfillV1
    -> setOf(RemoteTable.Stack)
    SyncEntity.UserV1 -> setOf(RemoteTable.User)
    SyncEntity.UserMetadataV1 -> setOf(RemoteTable.UserMetadata)
    SyncEntity.UserDeleteV1, SyncEntity.PartnerDeleteV1, SyncEntity.AssetDeleteV1, SyncEntity.AssetEditDeleteV1,
    SyncEntity.AssetMetadataDeleteV1, SyncEntity.AssetOcrDeleteV1, SyncEntity.AssetFavoriteV1,
    SyncEntity.AssetFavoriteDeleteV1, SyncEntity.PartnerAssetDeleteV1, SyncEntity.StackDeleteV1,
    SyncEntity.PartnerStackDeleteV1, SyncEntity.AlbumDeleteV1, SyncEntity.AlbumUserDeleteV1,
    SyncEntity.AlbumToAssetDeleteV1, SyncEntity.MemoryDeleteV1, SyncEntity.MemoryToAssetDeleteV1,
    SyncEntity.PersonDeleteV1, SyncEntity.AssetFaceDeleteV1, SyncEntity.UserMetadataDeleteV1,
    SyncEntity.SharedSpaceDeleteV1, SyncEntity.SharedSpaceMemberDeleteV1, SyncEntity.SharedSpaceToAssetDeleteV1,
    SyncEntity.SharedSpaceStackDeleteV1, SyncEntity.LibraryDeleteV1, SyncEntity.LibraryAssetDeleteV1,
    SyncEntity.SharedSpaceLibraryDeleteV1, SyncEntity.SharedSpaceAlbumDeleteV1, SyncEntity.SharedSpaceAlbumLinkDeleteV1,
    SyncEntity.SharedSpaceAlbumFolderDeleteV1, SyncEntity.SharedSpaceAlbumHiddenDeleteV1,
    SyncEntity.SharedSpaceAlbumToAssetDeleteV1, SyncEntity.SharedSpacePersonDeleteV1, SyncEntity.SharedSpacePersonFaceDeleteV1,
    SyncEntity.SharedSpacePersonAliasDeleteV1, SyncEntity.FaceIdentityFavoriteDeleteV1, SyncEntity.PersonIdentityDeleteV1, SyncEntity.SyncAckV1, SyncEntity.SyncPendingResetV1,
    SyncEntity.SyncResetV1, SyncEntity.SyncCompleteV1
    -> emptySet()
  }

/** What says something about a row of a table, and nothing without it. */
private val about: Map<RemoteTable, Set<RemoteTable>> = mapOf(
  RemoteTable.RemoteAsset to setOf(
    RemoteTable.RemoteExif, RemoteTable.RemoteAssetCloudId, RemoteTable.AssetEdit, RemoteTable.AssetOcr, RemoteTable.AssetFace,
    RemoteTable.Stack, RemoteTable.RemoteAlbumAsset, RemoteTable.MemoryAsset, RemoteTable.SharedSpaceAsset,
    RemoteTable.SharedSpaceAlbumAsset,
  ),
  RemoteTable.RemoteAlbum to setOf(RemoteTable.RemoteAlbumAsset, RemoteTable.RemoteAlbumUser),
  RemoteTable.Memory to setOf(RemoteTable.MemoryAsset),
  RemoteTable.Library to setOf(RemoteTable.SharedSpaceLibrary),
  RemoteTable.SharedSpace to setOf(
    RemoteTable.SharedSpaceMember, RemoteTable.SharedSpaceAsset, RemoteTable.SharedSpaceLibrary, RemoteTable.SharedSpaceAlbumLink,
    RemoteTable.SharedSpaceAlbumFolder, RemoteTable.SharedSpaceAlbumHidden, RemoteTable.SharedSpacePerson,
    RemoteTable.SharedSpacePersonFace,
  ),
  RemoteTable.SharedSpacePerson to setOf(RemoteTable.SharedSpacePersonFace, RemoteTable.SharedSpacePersonAlias),
  RemoteTable.SharedSpaceAlbum to setOf(
    RemoteTable.SharedSpaceAlbumAsset, RemoteTable.SharedSpaceAlbumLink, RemoteTable.SharedSpaceAlbumHidden,
  ),
)

/** The viewer's own photos: which there are, with which bytes, where, in the trash or not. Their details decide nothing. */
private val OWN_PHOTOS = setOf(SyncEntity.AssetV1, SyncEntity.AssetV2, SyncEntity.AssetDeleteV1, SyncEntity.SyncPendingResetV1)

/** Of a later server: the next form of one of those, or of the protocol itself. */
private val LATER_OWN_PHOTOS = Regex("Asset(Delete)?V\\d+|Sync.*")

private fun decidesBackup(type: String) = SyncEntity.of(type)?.let { it in OWN_PHOTOS } ?: LATER_OWN_PHOTOS.matches(type)

/** What follows from [types] being held back: an unknown one may have brought anything. */
internal fun heldBack(types: Set<String>): HeldBack {
  val brought = types.flatMapTo(HashSet()) { SyncEntity.of(it)?.brings ?: RemoteTable.entries.toSet() }
  return HeldBack(types.associateWith(::decidesBackup), brought + brought.flatMap { about[it].orEmpty() })
}
