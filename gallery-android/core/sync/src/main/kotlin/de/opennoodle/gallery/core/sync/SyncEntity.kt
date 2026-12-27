package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.db.RemoteAssetRow
import de.opennoodle.gallery.core.db.RemoteTable
import de.opennoodle.gallery.core.db.Transaction
import de.opennoodle.gallery.core.db.clearOcr
import de.opennoodle.gallery.core.db.delete
import de.opennoodle.gallery.core.db.deleteAlbum
import de.opennoodle.gallery.core.db.deleteAssets
import de.opennoodle.gallery.core.db.deleteLibrary
import de.opennoodle.gallery.core.db.deleteMemory
import de.opennoodle.gallery.core.db.deleteOcr
import de.opennoodle.gallery.core.db.deleteSpace
import de.opennoodle.gallery.core.db.deleteSpaceAlbum
import de.opennoodle.gallery.core.db.deleteSpacePerson
import de.opennoodle.gallery.core.db.deleteUser
import de.opennoodle.gallery.core.db.replaceEdits
import de.opennoodle.gallery.core.db.setFavorite
import de.opennoodle.gallery.core.db.toBytes
import de.opennoodle.gallery.core.db.upsert
import de.opennoodle.gallery.core.db.upsertAssets
import de.opennoodle.gallery.core.db.upsertExif
import de.opennoodle.gallery.core.model.RemoteId
import java.time.ZoneId

/** What a write needs to know besides the line. */
internal class Viewer(val id: RemoteId, val now: Long, val zone: ZoneId)

/** One decoded line. */
internal sealed interface Change {
  /** Written together, see [Transaction.upsertAssets]. */
  class Asset(val row: RemoteAssetRow) : Change

  class Write(val block: Transaction.(Viewer) -> Unit) : Change

  /** Nothing to store: an acknowledgement, or a value of a kind this version does not know. */
  data object None : Change
}

/** A run of changes in order. */
internal fun Transaction.write(changes: List<Change>, viewer: Viewer) {
  val assets = ArrayList<RemoteAssetRow>()
  fun flush() {
    upsertAssets(assets, viewer.id, viewer.now, viewer.zone)
    assets.clear()
  }
  for (change in changes) {
    when (change) {
      is Change.Asset -> assets += change.row
      is Change.Write -> {
        flush()
        change.block(this, viewer)
      }
      Change.None -> Unit
    }
  }
  flush()
}

/**
 * Every entity type this app can receive, named as on the wire, with how its line is read. A type has no second place to be
 * forgotten in: without a reader it does not compile.
 */
internal enum class SyncEntity(val read: (Payload) -> Change) {
  AuthUserV1(::authUser),
  AuthUserV2(::authUser),
  UserV1(::user),
  UserDeleteV1(remove("userId") { id, _ -> deleteUser(id) }),
  PartnerV1({ put(RemoteTable.Partner, it.id("sharedById"), it.id("sharedWithId"), it.bool("inTimeline")) }),
  PartnerDeleteV1(remove(RemoteTable.Partner, "sharedById", "sharedWithId")),

  AssetV1(::assetV1),
  AssetV2(::assetV2),
  // The user's own: remembered where this phone has the bytes, for the offer to delete them here too.
  AssetDeleteV1({ p -> p.id("assetId").let { id -> Change.Write { deleteAssets(listOf(id), gone = true) } } }),
  AssetExifV1(::exif),
  AssetEditV1(::edit),
  AssetEditDeleteV1(remove(RemoteTable.AssetEdit, "editId")),
  AssetMetadataV1(::metadata),
  AssetMetadataDeleteV1({ p ->
    val asset = p.id("assetId")
    if (p.text("key") == MOBILE_METADATA) drop(RemoteTable.RemoteAssetCloudId, asset) else Change.None
  }),
  AssetOcrV1(::ocr),
  AssetOcrDeleteV1(remove("assetId") { id, _ -> deleteOcr(id) }),
  AssetFavoriteV1({ favorite(it, true) }),
  AssetFavoriteDeleteV1({ favorite(it, false) }),
  PartnerAssetV1(::assetV1),
  PartnerAssetV2(::assetV2),
  PartnerAssetBackfillV1(::assetV1),
  PartnerAssetBackfillV2(::assetV2),
  PartnerAssetDeleteV1(::deleteAsset),
  PartnerAssetExifV1(::exif),
  PartnerAssetExifBackfillV1(::exif),
  StackV1(::stack),
  StackDeleteV1(remove(RemoteTable.Stack, "stackId")),
  PartnerStackV1(::stack),
  PartnerStackBackfillV1(::stack),
  PartnerStackDeleteV1(remove(RemoteTable.Stack, "stackId")),

  AlbumV1(::album),
  AlbumV2(::album),
  AlbumV3(::album),
  AlbumDeleteV1(remove("albumId") { id, _ -> deleteAlbum(id) }),
  AlbumUserV1(::albumUser),
  AlbumUserBackfillV1(::albumUser),
  AlbumUserDeleteV1(remove(RemoteTable.RemoteAlbumUser, "albumId", "userId")),
  AlbumAssetCreateV1(::assetV1),
  AlbumAssetCreateV2(::assetV2),
  AlbumAssetUpdateV1(::assetV1),
  AlbumAssetUpdateV2(::assetV2),
  AlbumAssetBackfillV1(::assetV1),
  AlbumAssetBackfillV2(::assetV2),
  AlbumAssetExifCreateV1(::exif),
  AlbumAssetExifUpdateV1(::exif),
  AlbumAssetExifBackfillV1(::exif),
  AlbumToAssetV1(link(RemoteTable.RemoteAlbumAsset, "albumId", "assetId")),
  AlbumToAssetBackfillV1(link(RemoteTable.RemoteAlbumAsset, "albumId", "assetId")),
  AlbumToAssetDeleteV1(remove(RemoteTable.RemoteAlbumAsset, "albumId", "assetId")),

  MemoryV1(::memory),
  MemoryV2(::memory),
  MemoryDeleteV1(remove("memoryId") { id, _ -> deleteMemory(id) }),
  MemoryToAssetV1(link(RemoteTable.MemoryAsset, "memoryId", "assetId")),
  MemoryToAssetV2(link(RemoteTable.MemoryAsset, "memoryId", "assetId")),
  MemoryToAssetDeleteV1(remove(RemoteTable.MemoryAsset, "memoryId", "assetId")),
  PersonV1(::person),
  PersonDeleteV1(remove(RemoteTable.Person, "personId")),
  AssetFaceV1(::face),
  AssetFaceV2(::face),
  AssetFaceV3(::face),
  AssetFaceDeleteV1(remove(RemoteTable.AssetFace, "assetFaceId")),
  UserMetadataV1({ put(RemoteTable.UserMetadata, it.id("userId"), it.text("key"), it.jsonText("value")) }),
  UserMetadataDeleteV1({ drop(RemoteTable.UserMetadata, it.id("userId"), it.text("key")) }),

  SharedSpaceV1(::space),
  SharedSpaceDeleteV1(remove("spaceId") { id, _ -> deleteSpace(id) }),
  SharedSpaceMemberV1(::member),
  SharedSpaceMemberBackfillV1(::member),
  SharedSpaceMemberDeleteV1(remove(RemoteTable.SharedSpaceMember, "spaceId", "userId")),
  SharedSpaceAssetCreateV1(::assetV1),
  SharedSpaceAssetUpdateV1(::assetV1),
  SharedSpaceAssetBackfillV1(::assetV1),
  SharedSpaceAssetExifCreateV1(::exif),
  SharedSpaceAssetExifUpdateV1(::exif),
  SharedSpaceAssetExifBackfillV1(::exif),
  SharedSpaceToAssetV1(link(RemoteTable.SharedSpaceAsset, "spaceId", "assetId")),
  SharedSpaceToAssetBackfillV1(link(RemoteTable.SharedSpaceAsset, "spaceId", "assetId")),
  SharedSpaceToAssetDeleteV1(remove(RemoteTable.SharedSpaceAsset, "spaceId", "assetId")),
  SharedSpaceStackV1(::stack),
  SharedSpaceStackBackfillV1(::stack),
  SharedSpaceStackAlbumBackfillV1(::stack),
  SharedSpaceStackLibraryBackfillV1(::stack),
  SharedSpaceStackDeleteV1(remove(RemoteTable.Stack, "stackId")),

  LibraryV1({ put(RemoteTable.Library, it.id("id"), it.text("name"), it.id("ownerId"), it.time("createdAt"), it.time("updatedAt")) }),
  LibraryDeleteV1(remove("libraryId") { id, viewer -> deleteLibrary(id, viewer.id) }),
  LibraryAssetCreateV1(::assetV1),
  LibraryAssetBackfillV1(::assetV1),
  LibraryAssetDeleteV1(::deleteAsset),
  LibraryAssetExifCreateV1(::exif),
  LibraryAssetExifBackfillV1(::exif),
  SharedSpaceLibraryV1(::spaceLibrary),
  SharedSpaceLibraryBackfillV1(::spaceLibrary),
  SharedSpaceLibraryDeleteV1(remove(RemoteTable.SharedSpaceLibrary, "spaceId", "libraryId")),

  SharedSpaceAlbumV1(::spaceAlbum),
  SharedSpaceAlbumBackfillV1(::spaceAlbum),
  SharedSpaceAlbumDeleteV1(remove("albumId") { id, _ -> deleteSpaceAlbum(id) }),
  SharedSpaceAlbumLinkV1(::spaceAlbumLink),
  SharedSpaceAlbumLinkBackfillV1(::spaceAlbumLink),
  SharedSpaceAlbumLinkDeleteV1(remove(RemoteTable.SharedSpaceAlbumLink, "spaceId", "albumId")),
  SharedSpaceAlbumFolderV1(::spaceAlbumFolder),
  SharedSpaceAlbumFolderBackfillV1(::spaceAlbumFolder),
  SharedSpaceAlbumFolderDeleteV1(remove(RemoteTable.SharedSpaceAlbumFolder, "folderId")),
  SharedSpaceAlbumHiddenV1(link(RemoteTable.SharedSpaceAlbumHidden, "spaceId", "albumId", "userId")),
  SharedSpaceAlbumHiddenBackfillV1(link(RemoteTable.SharedSpaceAlbumHidden, "spaceId", "albumId", "userId")),
  SharedSpaceAlbumHiddenDeleteV1(remove(RemoteTable.SharedSpaceAlbumHidden, "spaceId", "albumId", "userId")),
  SharedSpaceAlbumToAssetV1(link(RemoteTable.SharedSpaceAlbumAsset, "albumId", "assetId")),
  SharedSpaceAlbumToAssetBackfillV1(link(RemoteTable.SharedSpaceAlbumAsset, "albumId", "assetId")),
  SharedSpaceAlbumToAssetDeleteV1(remove(RemoteTable.SharedSpaceAlbumAsset, "albumId", "assetId")),
  SharedSpaceAlbumAssetCreateV1(::assetV2),
  SharedSpaceAlbumAssetUpdateV1(::assetV2),
  SharedSpaceAlbumAssetBackfillV1(::assetV2),
  SharedSpaceAlbumAssetExifCreateV1(::exif),
  SharedSpaceAlbumAssetExifUpdateV1(::exif),
  SharedSpaceAlbumAssetExifBackfillV1(::exif),

  // Space people (specs/2026-12-04-space-people-sync-design.md): their faces are rows of asset_face like the viewer's own.
  SharedSpacePersonV1(::spacePerson),
  SharedSpacePersonBackfillV1(::spacePerson),
  SharedSpacePersonDeleteV1(remove("personId") { id, _ -> deleteSpacePerson(id) }),
  SharedSpaceAssetFaceCreateV1(::face),
  SharedSpaceAssetFaceUpdateV1(::face),
  SharedSpaceAssetFaceBackfillV1(::face),
  SharedSpacePersonFaceV1(::spacePersonFace),
  SharedSpacePersonFaceBackfillV1(::spacePersonFace),
  SharedSpacePersonFaceDeleteV1(remove(RemoteTable.SharedSpacePersonFace, "personId", "assetFaceId")),
  SharedSpacePersonAliasV1({ put(RemoteTable.SharedSpacePersonAlias, it.id("personId"), it.id("userId"), it.text("alias")) }),
  SharedSpacePersonAliasDeleteV1(remove(RemoteTable.SharedSpacePersonAlias, "personId")),
  FaceIdentityFavoriteV1(link(RemoteTable.FaceIdentityFavorite, "identityId")),
  FaceIdentityFavoriteDeleteV1(remove(RemoteTable.FaceIdentityFavorite, "identityId")),
  PersonIdentityV1(link(RemoteTable.PersonIdentity, "personId", "identityId")),
  PersonIdentityDeleteV1(remove(RemoteTable.PersonIdentity, "personId", "identityId")),

  /** A checkpoint after a backfill; there is nothing to store. Its ack names the type it is about. */
  SyncAckV1({ Change.None }),
  /** Immich 4: this session's rows of one request type are sent again from the start. */
  SyncPendingResetV1(::pendingReset),
  SyncResetV1({ Change.None }),
  SyncCompleteV1({ Change.None });

  companion object {
    private val byName = entries.associateBy { it.name }

    fun of(wire: String): SyncEntity? = byName[wire]
  }
}

private const val MOBILE_METADATA = "mobile-app"

private fun put(table: RemoteTable, vararg values: Any?) = Change.Write { upsert(table, *values) }

private fun drop(table: RemoteTable, vararg key: Any) = Change.Write { delete(table, *key) }

private fun link(table: RemoteTable, vararg ids: String): (Payload) -> Change = { p -> put(table, *Array(ids.size) { p.id(ids[it]) }) }

private fun remove(table: RemoteTable, vararg ids: String): (Payload) -> Change = { p -> drop(table, *Array(ids.size) { p.id(ids[it]) }) }

private fun remove(id: String, block: Transaction.(RemoteId, Viewer) -> Unit): (Payload) -> Change = { p ->
  val value = p.id(id)
  Change.Write { block(value, it) }
}

private val COLORS = setOf("primary", "pink", "red", "yellow", "blue", "green", "purple", "orange", "gray", "amber")

private fun color(p: Payload) = p.text("avatarColor").takeIf { it in COLORS } ?: "primary"

private fun authUser(p: Payload) = put(
  RemoteTable.AuthUser, p.id("id"), p.text("name"), p.text("email"), p.bool("isAdmin"), p.bool("hasProfileImage"),
  p.time("profileChangedAt"), color(p), p.int("quotaSizeInBytes"), p.int("quotaUsageInBytes"), p.textOrNull("pinCode"),
)

private fun user(p: Payload) = put(
  RemoteTable.User, p.id("id"), p.text("name"), p.text("email"), p.bool("hasProfileImage"), p.time("profileChangedAt"), color(p),
)

private fun assetV1(p: Payload) = asset(p, p.textOrNull("duration")?.let(::parseDuration) ?: 0)

private fun assetV2(p: Payload) = asset(p, p.intOrNull("duration"))

private fun asset(p: Payload, durationMs: Long?): Change {
  val id = p.id("id")
  return Change.Asset(
    RemoteAssetRow(
      id = id,
      ownerId = p.id("ownerId"),
      // Always there; without it the asset still shows, and is nobody's duplicate.
      checksum = p.bytesOrNull("checksum") ?: id.toBytes(),
      name = p.text("originalFileName"),
      type = when (p.text("type")) {
        "IMAGE" -> "image"
        "VIDEO" -> "video"
        "AUDIO" -> "audio"
        else -> "other"
      },
      // One this version does not know may well be a private one.
      visibility = p.text("visibility", "timeline").takeIf { it in setOf("timeline", "archive", "locked") } ?: "hidden",
      createdAt = p.timeOrNull("fileCreatedAt"),
      updatedAt = p.timeOrNull("fileModifiedAt"),
      uploadedAt = p.timeOrNull("createdAt"),
      localDateTime = p.timeOrNull("localDateTime"),
      deletedAt = p.timeOrNull("deletedAt"),
      width = p.intOrNull("width")?.toInt(),
      height = p.intOrNull("height")?.toInt(),
      durationMs = durationMs,
      isFavorite = p.bool("isFavorite"),
      isEdited = p.bool("isEdited"),
      livePhotoVideoId = p.idOrNull("livePhotoVideoId"),
      stackId = p.idOrNull("stackId"),
      libraryId = p.idOrNull("libraryId"),
      thumbHash = p.bytesOrNull("thumbhash"),
      isAiStarred = p.boolOrNull("isAiStarred"),
    ),
  )
}

private fun deleteAsset(p: Payload): Change {
  val id = p.id("assetId")
  return Change.Write { deleteAssets(listOf(id)) }
}

private fun favorite(p: Payload, favorite: Boolean): Change {
  val id = p.id("assetId")
  return Change.Write { setFavorite(id, favorite) }
}

private fun exif(p: Payload): Change {
  val values = arrayOf<Any?>(
    p.id("assetId"), p.textOrNull("city"), p.textOrNull("state"), p.textOrNull("country"), p.timeOrNull("dateTimeOriginal"),
    p.textOrNull("description"), p.intOrNull("exifImageHeight"), p.intOrNull("exifImageWidth"), p.textOrNull("exposureTime"),
    p.realOrNull("fNumber"), p.intOrNull("fileSizeInByte"), p.realOrNull("focalLength"), p.realOrNull("latitude"),
    p.realOrNull("longitude"), p.intOrNull("iso"), p.textOrNull("make"), p.textOrNull("model"), p.textOrNull("lensModel"),
    p.textOrNull("orientation"), p.textOrNull("timeZone"), p.intOrNull("rating"), p.textOrNull("projectionType"),
  )
  return Change.Write { upsertExif(*values) }
}

/** An action this version does not know, such as a trim of a Gallery before 5.8, is nothing it could show or undo. */
private fun edit(p: Payload): Change = editRow(p)?.let { put(RemoteTable.AssetEdit, *it) } ?: Change.None

private fun editRow(p: Payload): Array<Any?>? {
  val id = p.id("id")
  val asset = p.id("assetId")
  val action = p.text("action").takeIf { it in setOf("crop", "rotate", "mirror") } ?: return null
  return arrayOf(id, asset, action, p.jsonText("parameters"), p.int("sequence"))
}

/** All edits of [asset], as an event brings them. */
internal fun edits(asset: RemoteId, edits: List<Payload>): Change {
  val rows = edits.mapNotNull(::editRow)
  return Change.Write { replaceEdits(asset, rows) }
}

private fun metadata(p: Payload): Change {
  val asset = p.id("assetId")
  if (p.text("key") != MOBILE_METADATA) return Change.None
  val value = p.objectOrNull("value")?.let(::Payload) ?: return Change.None
  return put(
    RemoteTable.RemoteAssetCloudId, asset, value.textOrNull("iCloudId"), value.timeOrNull("createdAt"),
    value.timeOrNull("adjustmentTime"), value.textOrNull("latitude")?.toDoubleOrNull(), value.textOrNull("longitude")?.toDoubleOrNull(),
  )
}

private fun ocr(p: Payload) = put(
  RemoteTable.AssetOcr, p.id("id"), p.id("assetId"), p.real("x1"), p.real("y1"), p.real("x2"), p.real("y2"), p.real("x3"),
  p.real("y3"), p.real("x4"), p.real("y4"), p.real("boxScore"), p.real("textScore"), p.text("text"), p.bool("isVisible", true),
)

private fun stack(p: Payload) = put(
  RemoteTable.Stack, p.id("id"), p.time("createdAt"), p.time("updatedAt"), p.id("ownerId"), p.id("primaryAssetId"),
)

private fun order(p: Payload) = if (p.text("order") == "asc") "asc" else "desc"

/** The first version names the owner here, the second among the album's users. Only the third says whether it is pinned. */
private fun album(p: Payload): Change {
  val id = p.id("id")
  val owner = p.idOrNull("ownerId")
  val values = arrayOf<Any?>(
    id, p.text("name"), p.text("description"), p.time("createdAt"), p.time("updatedAt"), p.idOrNull("thumbnailAssetId"),
    p.bool("isActivityEnabled", true), p.bool("isPinned", false), order(p),
  )
  return Change.Write {
    upsert(RemoteTable.RemoteAlbum, *values)
    if (owner != null) upsert(RemoteTable.RemoteAlbumUser, id, owner, "owner")
  }
}

private fun albumUser(p: Payload) = put(
  RemoteTable.RemoteAlbumUser, p.id("albumId"), p.id("userId"),
  p.text("role").takeIf { it in setOf("owner", "editor") } ?: "viewer",
)

private fun memory(p: Payload) = put(
  RemoteTable.Memory, p.id("id"), p.time("createdAt"), p.timeOrNull("deletedAt"), p.id("ownerId"),
  when (p.text("type")) {
    "on_this_day" -> "onThisDay"
    "birthday" -> "birthday"
    "rule" -> "rule"
    else -> "unknown"
  },
  p.jsonText("data"), p.bool("isSaved"), p.time("memoryAt"), p.timeOrNull("seenAt"), p.timeOrNull("showAt"), p.timeOrNull("hideAt"),
)

private fun person(p: Payload) = put(
  RemoteTable.Person, p.id("id"), p.time("createdAt"), p.time("updatedAt"), p.id("ownerId"), p.text("name"),
  p.idOrNull("faceAssetId"), p.bool("isFavorite"), p.bool("isHidden"), p.textOrNull("color"), p.timeOrNull("birthDate"),
)

private fun face(p: Payload) = put(
  RemoteTable.AssetFace, p.id("id"), p.id("assetId"), p.idOrNull("personId"), p.int("imageWidth"), p.int("imageHeight"),
  p.int("boundingBoxX1"), p.int("boundingBoxY1"), p.int("boundingBoxX2"), p.int("boundingBoxY2"), p.text("sourceType"),
  p.bool("isVisible", true), p.timeOrNull("deletedAt"),
)

private fun space(p: Payload) = put(
  RemoteTable.SharedSpace, p.id("id"), p.text("name"), p.textOrNull("description"), p.textOrNull("color"), p.id("createdById"),
  p.idOrNull("thumbnailAssetId"), p.intOrNull("thumbnailCropY"), p.bool("faceRecognitionEnabled", true), p.bool("petsEnabled", true),
  p.timeOrNull("lastActivityAt"), p.time("createdAt"), p.time("updatedAt"),
)

/** A role this version does not know is kept as it is, and grants nothing (`SpaceRole.of`). */
private fun member(p: Payload) = put(
  RemoteTable.SharedSpaceMember, p.id("spaceId"), p.id("userId"), p.text("role", "viewer"), p.time("joinedAt"),
  p.bool("showInTimeline", true),
)

/** A type this version does not know is a person: it shows in the list as people do. */
private fun spacePerson(p: Payload) = put(
  RemoteTable.SharedSpacePerson, p.id("id"), p.id("spaceId"), p.text("name"), p.timeOrNull("birthDate"), p.bool("isHidden"),
  if (p.text("type") == "pet") "pet" else "person", p.idOrNull("identityId"), p.idOrNull("representativeFaceId"), p.int("faceCount"),
  p.int("assetCount"), p.time("createdAt"), p.time("updatedAt"),
)

private fun spacePersonFace(p: Payload) = put(RemoteTable.SharedSpacePersonFace, p.id("personId"), p.id("assetFaceId"), p.id("spaceId"))

private fun spaceLibrary(p: Payload) = put(
  RemoteTable.SharedSpaceLibrary, p.id("spaceId"), p.id("libraryId"), p.idOrNull("addedById"), p.time("createdAt"),
)

private fun spaceAlbum(p: Payload) = put(
  RemoteTable.SharedSpaceAlbum, p.id("id"), p.text("name"), p.textOrNull("description"), p.idOrNull("thumbnailAssetId"),
  p.time("createdAt"), p.time("updatedAt"), p.bool("isActivityEnabled", true), order(p),
)

private fun spaceAlbumLink(p: Payload) = put(
  RemoteTable.SharedSpaceAlbumLink, p.id("spaceId"), p.id("albumId"), p.bool("showInTimeline", true), p.idOrNull("folderId"),
  p.idOrNull("addedById"), p.time("createdAt"), p.time("updatedAt"),
)

private fun spaceAlbumFolder(p: Payload) = put(
  RemoteTable.SharedSpaceAlbumFolder, p.id("id"), p.id("spaceId"), p.idOrNull("parentId"), p.text("name"), p.time("createdAt"),
  p.time("updatedAt"),
)

/** The only one there is so far; another would have to be refused, or its rows would stay beside the new ones. */
private fun pendingReset(p: Payload): Change =
  if (p.text("type") == "AssetOcrV1") Change.Write { clearOcr() } else throw Undecodable("a reset of ${p.text("type")}")
