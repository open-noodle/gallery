package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.model.RemoteId
import java.util.Base64

// What the user changed about albums and spaces, written when the server has confirmed it. The rules are those of Patches.kt:
// a stream that was under way can take none of it back. Only what is not here yet comes with the next one.

/** The columns of [fields] in the row with [key]. Does nothing without one. */
internal fun Transaction.patchFields(table: RemoteTable, at: Long, key: List<RemoteId>, vararg fields: Pair<String, Any?>) {
  val bytes = key.map { it.toBytes() }
  if (long("SELECT count(*) FROM ${table.table} WHERE ${table.byKey}", *bytes.toTypedArray()) == 0L) return
  for ((field, value) in fields) {
    execute("UPDATE ${table.table} SET $field = ?${key.size + 1} WHERE ${table.byKey}", *bytes.toTypedArray(), value)
    remember(table.table, bytes.reduce(ByteArray::plus), field, at)
  }
}

/** The row with [key] is not there any more. */
internal fun Transaction.patchGone(table: RemoteTable, at: Long, vararg key: RemoteId) {
  val id = key.map { it.toBytes() }.reduce(ByteArray::plus)
  execute(table.delete, *key)
  forgetPatches(id, table.table)
  remember(table.table, id, LINK, at)
}

/** A row in the order of [RemoteTable.columns], which the server does not know as anything else. One that is here stays. */
internal fun Transaction.patchAdded(table: RemoteTable, at: Long, vararg values: Any?) {
  val key = table.key.map { name -> values[table.columns.indexOfFirst { it.name == name }] as RemoteId }
  val id = key.map { it.toBytes() }.reduce(ByteArray::plus)
  if (long("SELECT count(*) FROM ${table.table} WHERE ${table.byKey}", *key.toTypedArray()) != 0L) return
  forgetPatches(id, table.table)
  upsert(table, *values)
  remember(table.table, id, ADDED, at)
}

// Albums

/** [thumbnail] is the first of the assets, where the server chose one. */
class NewAlbum(
  val id: RemoteId, val name: String, val description: String, val createdAt: Long, val updatedAt: Long, val thumbnail: RemoteId?, val isActivityEnabled: Boolean,
  val order: String,
)

fun Transaction.patchAlbumCreated(album: NewAlbum, owner: RemoteId, assets: Collection<RemoteId>, at: Long) {
  upsert(
    RemoteTable.RemoteAlbum, album.id, album.name, album.description, album.createdAt, album.updatedAt, album.thumbnail ?: assets.firstOrNull(),
    album.isActivityEnabled, false, album.order,
  )
  patchAdded(RemoteTable.RemoteAlbumUser, at, album.id, owner, "owner")
  for (asset in assets) patchAdded(RemoteTable.RemoteAlbumAsset, at, album.id, asset)
}

/** Also where it is an album of a space, which is pinned by nobody. Null leaves a thing as it is. */
fun Transaction.patchAlbum(
  album: RemoteId, name: String?, description: String?, createdAt: Long?, order: String?, isActivityEnabled: Boolean?, cover: RemoteId?, at: Long,
  isPinned: Boolean? = null,
) {
  val fields = listOfNotNull(
    name?.let { "name" to it }, description?.let { "description" to it }, createdAt?.let { "created_at" to clampTime(it) }, order?.let { "asset_order" to it },
    isActivityEnabled?.let { "is_activity_enabled" to it }, cover?.let { "thumbnail_asset_id" to it },
  ).toTypedArray()
  patchFields(RemoteTable.RemoteAlbum, at, listOf(album), *fields, *listOfNotNull(isPinned?.let { "is_pinned" to it }).toTypedArray())
  patchFields(RemoteTable.SharedSpaceAlbum, at, listOf(album), *fields)
}

/** Out of every space too. */
fun Transaction.patchAlbumDeleted(album: RemoteId, at: Long) {
  for (space in query("SELECT space_id FROM shared_space_album_link WHERE album_id = ?1", album) { it.id(0) }) patchUnlinked(space, album, at)
  deleteSpaceAlbum(album)
  patchGone(RemoteTable.SharedSpaceAlbum, at, album)
  patchAlbumLeft(album, at)
}

/** It stays in the spaces it is in. */
fun Transaction.patchAlbumLeft(album: RemoteId, at: Long) {
  deleteAlbum(album)
  patchGone(RemoteTable.RemoteAlbum, at, album)
}

fun Transaction.patchAlbumUsersAdded(album: RemoteId, users: Collection<RemoteId>, role: String, at: Long) {
  for (user in users) patchAdded(RemoteTable.RemoteAlbumUser, at, album, user, role)
}

fun Transaction.patchAlbumUserRemoved(album: RemoteId, user: RemoteId, at: Long) = patchGone(RemoteTable.RemoteAlbumUser, at, album, user)

/** Where the album is here: as the viewer's, a space's, or both. One without a cover takes the first. */
fun Transaction.patchAddedToAlbum(album: RemoteId, assets: Collection<RemoteId>, at: Long) {
  for ((table, links) in listOf(
    RemoteTable.RemoteAlbum to RemoteTable.RemoteAlbumAsset, RemoteTable.SharedSpaceAlbum to RemoteTable.SharedSpaceAlbumAsset,
  )) {
    if (long("SELECT count(*) FROM ${table.table} WHERE id = ?1", album) == 0L) continue
    for (asset in assets) patchAdded(links, at, album, asset)
    val first = assets.firstOrNull() ?: continue
    if (long("SELECT count(*) FROM ${table.table} WHERE id = ?1 AND thumbnail_asset_id IS NULL", album) == 1L) {
      patchFields(table, at, listOf(album), "thumbnail_asset_id" to first)
    }
  }
}

// Spaces

class NewSpace(
  val id: RemoteId, val name: String, val description: String?, val color: String?, val faceRecognition: Boolean, val pets: Boolean,
  val lastActivityAt: Long?, val createdAt: Long, val updatedAt: Long,
)

fun Transaction.patchSpaceCreated(space: NewSpace, owner: RemoteId, at: Long) {
  upsert(
    RemoteTable.SharedSpace, space.id, space.name, space.description, space.color, owner, null, null, space.faceRecognition, space.pets,
    space.lastActivityAt, space.createdAt, space.updatedAt,
  )
  patchAdded(RemoteTable.SharedSpaceMember, at, space.id, owner, "owner", space.createdAt, true)
}

/** A new [cover] is shown uncropped, as the server keeps it. */
fun Transaction.patchSpace(space: RemoteId, name: String?, description: String?, color: String?, at: Long, cover: RemoteId? = null) = patchFields(
  RemoteTable.SharedSpace, at, listOf(space),
  *listOfNotNull(
    name?.let { "name" to it }, description?.let { "description" to it }, color?.let { "color" to it }, cover?.let { "thumbnail_asset_id" to it },
    cover?.let { "thumbnail_crop_y" to null },
  ).toTypedArray(),
)

/** Deleted, or left by [viewer]. Its photos go with the next sync, unless they are there for another reason. */
fun Transaction.patchSpaceGone(space: RemoteId, viewer: RemoteId, at: Long) {
  deleteSpace(space)
  patchGone(RemoteTable.SharedSpace, at, space)
  // Without it nothing of the space shows, whatever else a stream brings of it.
  patchGone(RemoteTable.SharedSpaceMember, at, space, viewer)
}

fun Transaction.patchShownInTimeline(space: RemoteId, viewer: RemoteId, shown: Boolean, at: Long) =
  patchFields(RemoteTable.SharedSpaceMember, at, listOf(space, viewer), "show_in_timeline" to shown)

fun Transaction.patchMemberAdded(space: RemoteId, user: RemoteId, role: String, joinedAt: Long, at: Long) =
  patchAdded(RemoteTable.SharedSpaceMember, at, space, user, role, joinedAt, true)

fun Transaction.patchMemberRemoved(space: RemoteId, user: RemoteId, at: Long) = patchGone(RemoteTable.SharedSpaceMember, at, space, user)

fun Transaction.patchMemberRole(space: RemoteId, user: RemoteId, role: String, at: Long) =
  patchFields(RemoteTable.SharedSpaceMember, at, listOf(space, user), "role" to role)

fun Transaction.patchAddedToSpace(space: RemoteId, assets: Collection<RemoteId>, at: Long) {
  if (long("SELECT count(*) FROM shared_space WHERE id = ?1", space) == 0L) return
  for (asset in assets) patchAdded(RemoteTable.SharedSpaceAsset, at, space, asset)
}

fun Transaction.patchRemovedFromSpace(space: RemoteId, assets: Collection<RemoteId>, at: Long) {
  for (asset in assets) patchGone(RemoteTable.SharedSpaceAsset, at, space, asset)
}

// Albums of spaces

/** What of the album is here as the viewer's becomes the space's. The rest comes with the next sync. */
fun Transaction.patchLinked(space: RemoteId, album: RemoteId, folder: RemoteId?, by: RemoteId, at: Long) {
  if (long("SELECT count(*) FROM shared_space_album_link WHERE space_id = ?1 AND album_id = ?2", space, album) != 0L) {
    if (folder != null) patchFields(RemoteTable.SharedSpaceAlbumLink, at, listOf(space, album), "folder_id" to folder)
    return
  }
  patchAdded(RemoteTable.SharedSpaceAlbumLink, at, space, album, true, folder, by, at, at)
  val known = long("SELECT count(*) FROM shared_space_album WHERE id = ?1", album) != 0L
  if (known) return
  val row = single(
    "SELECT name, description, thumbnail_asset_id, created_at, updated_at, is_activity_enabled, asset_order FROM remote_album WHERE id = ?1", album,
  ) { arrayOf(it.text(0), it.text(1), it.idOrNull(2), it.long(3), it.long(4), it.boolean(5), it.text(6)) } ?: return
  upsert(RemoteTable.SharedSpaceAlbum, album, *row)
  for (asset in query("SELECT asset_id FROM remote_album_asset WHERE album_id = ?1", album) { it.id(0) }) {
    patchAdded(RemoteTable.SharedSpaceAlbumAsset, at, album, asset)
  }
}

fun Transaction.patchUnlinked(space: RemoteId, album: RemoteId, at: Long) = patchGone(RemoteTable.SharedSpaceAlbumLink, at, space, album)

/** Among the photos of the space, for everybody. */
fun Transaction.patchShownInSpace(space: RemoteId, album: RemoteId, shown: Boolean, at: Long) =
  patchFields(RemoteTable.SharedSpaceAlbumLink, at, listOf(space, album), "show_in_timeline" to shown)

fun Transaction.patchHiddenFromTimeline(space: RemoteId, album: RemoteId, viewer: RemoteId, hidden: Boolean, at: Long) =
  if (hidden) patchAdded(RemoteTable.SharedSpaceAlbumHidden, at, space, album, viewer) else patchGone(RemoteTable.SharedSpaceAlbumHidden, at, space, album, viewer)

fun Transaction.patchAlbumMoved(space: RemoteId, album: RemoteId, folder: RemoteId?, at: Long) =
  patchFields(RemoteTable.SharedSpaceAlbumLink, at, listOf(space, album), "folder_id" to folder)

fun Transaction.patchFolderCreated(space: RemoteId, folder: RemoteId, name: String, parent: RemoteId?, at: Long) =
  patchAdded(RemoteTable.SharedSpaceAlbumFolder, at, folder, space, parent, name, at, at)

fun Transaction.patchFolderRenamed(folder: RemoteId, name: String, at: Long) = patchFields(RemoteTable.SharedSpaceAlbumFolder, at, listOf(folder), "name" to name)

fun Transaction.patchFolderMoved(folder: RemoteId, parent: RemoteId?, at: Long) =
  patchFields(RemoteTable.SharedSpaceAlbumFolder, at, listOf(folder), "parent_id" to parent)

/** What is directly in it goes one level up, as the server does it. */
fun Transaction.patchFolderDeleted(space: RemoteId, folder: RemoteId, at: Long) {
  val parent = single("SELECT parent_id FROM shared_space_album_folder WHERE id = ?1", folder) { it.idOrNull(0) }
  for (child in query("SELECT id FROM shared_space_album_folder WHERE parent_id = ?1 AND id <> ?1", folder) { it.id(0) }) patchFolderMoved(child, parent, at)
  for (album in query("SELECT album_id FROM shared_space_album_link WHERE space_id = ?1 AND folder_id = ?2", space, folder) { it.id(0) }) {
    patchAlbumMoved(space, album, parent, at)
  }
  patchGone(RemoteTable.SharedSpaceAlbumFolder, at, folder)
}

// Partners

/** They see [viewer]'s photos; whether among their own is theirs to say, and off until they do. */
fun Transaction.patchPartnerAdded(user: RemoteId, viewer: RemoteId, at: Long) = patchAdded(RemoteTable.Partner, at, viewer, user, false)

fun Transaction.patchPartnerRemoved(user: RemoteId, viewer: RemoteId, at: Long) = patchGone(RemoteTable.Partner, at, viewer, user)

fun Transaction.patchPartnerShown(user: RemoteId, viewer: RemoteId, shown: Boolean, at: Long) =
  patchFields(RemoteTable.Partner, at, listOf(user, viewer), "in_timeline" to shown)

// A row that waits, as text

internal fun parts(id: ByteArray): Array<RemoteId> = Array(id.size / 16) { remoteId(id.copyOfRange(it * 16, it * 16 + 16)) }

/** [values] as a patch keeps them. */
internal fun heldRow(values: Array<Any?>): String = values.joinToString(" ") { value ->
  when (value) {
    null -> "n"
    is RemoteId -> "i$value"
    is Boolean -> "z$value"
    is Int -> "l$value"
    is Long -> "l$value"
    is String -> "t" + Base64.getEncoder().encodeToString(value.toByteArray())
    is ByteArray -> "b" + Base64.getEncoder().encodeToString(value)
    is Double -> "d$value"
    else -> error("cannot hold a ${value::class}")
  }
}

internal fun rowHeld(text: String): Array<Any?> = text.split(' ').map { part ->
  val value = part.drop(1)
  when (part[0]) {
    'n' -> null
    'i' -> RemoteId.parse(value)
    'z' -> value.toBoolean()
    'l' -> value.toLong()
    't' -> String(Base64.getDecoder().decode(value))
    'b' -> Base64.getDecoder().decode(value)
    'd' -> value.toDouble()
    else -> error("no value: ${part[0]}")
  }
}.toTypedArray()

// People

/** [birthDate] is midnight UTC of the day. */
fun Transaction.patchPerson(person: RemoteId, name: String?, birthDate: Long?, at: Long) = patchFields(
  RemoteTable.Person, at, listOf(person),
  *listOfNotNull(name?.let { "name" to it }, birthDate?.let { "birth_date" to clampTime(it) }).toTypedArray(),
)
