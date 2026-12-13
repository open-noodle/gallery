package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId

// What the user changed, written when the server has confirmed it. A stream under way may still bring what was before, so each
// change is remembered with the number of that stream: its lines leave the field alone (schema/4.sql). What they said is held, for
// the server may send it only once; it counts when the next whole stream says nothing more about it.

/** The server is about to be asked for what changed. */
fun Transaction.beginStream() = execute("UPDATE sync_state SET stream = stream + 1")

/** Whether the remote tables are [account]'s. */
fun Transaction.belongsTo(account: AccountKey): Boolean = long(
  "SELECT count(*) FROM sync_state s JOIN account a ON a.id = s.account WHERE a.user_id = ?1 AND a.local = ?2", account.userId, account.local,
) == 1L

fun Transaction.patchFavorites(assets: Collection<RemoteId>, favorite: Boolean, at: Long) {
  for (id in assets) if (patched(ASSET, id, at, "is_favorite")) {
    val row = single("SELECT row_key FROM remote_asset WHERE id = ?1 AND is_favorite <> ?2", id, favorite) { it.long(0) } ?: continue
    run("UPDATE remote_asset SET is_favorite = ?2 WHERE row_key = ?1", row, favorite)
    retile(row)
  }
}

/** [visibility] as the column has it. */
fun Transaction.patchVisibility(assets: Collection<RemoteId>, visibility: String, at: Long) {
  for (id in assets) if (patched(ASSET, id, at, "visibility")) {
    moving(id) { row -> run("UPDATE remote_asset SET visibility = ?2 WHERE row_key = ?1 AND visibility <> ?2", row, visibility) }
  }
}

fun Transaction.patchTrashed(assets: Collection<RemoteId>, at: Long) {
  for (id in assets) if (patched(ASSET, id, at, "deleted_at")) {
    moving(id) { row -> run("UPDATE remote_asset SET deleted_at = ?2 WHERE row_key = ?1 AND deleted_at IS NULL", row, at) }
  }
}

fun Transaction.patchRestored(assets: Collection<RemoteId>, at: Long) {
  for (id in assets) if (patched(ASSET, id, at, "deleted_at")) {
    moving(id) { row -> run("UPDATE remote_asset SET deleted_at = NULL WHERE row_key = ?1", row) }
  }
}

/** All that [owner] has in the trash. Returns them. */
fun Transaction.trashOf(owner: RemoteId): List<RemoteId> =
  query("SELECT id FROM remote_asset WHERE owner_id = ?1 AND deleted_at IS NOT NULL", owner) { it.id(0) }

/**
 * Gone for good. The server deletes a little later than it says so, and lists them as trash until then: here they stay hidden
 * until it is done, or for [DELETION_TAKES] at most.
 */
fun Transaction.patchDeleted(assets: Collection<RemoteId>, at: Long) {
  val here = assets.filter { long("SELECT count(*) FROM remote_asset WHERE id = ?1", it) == 1L }
  deleteAssets(here, gone = true)
  for (id in here) remember(ASSET, id.toBytes(), DELETED, at)
}

/** [localDateTime] is the wall clock, as if it were UTC. [zone] as the server writes it. */
fun Transaction.patchDateTime(assets: Collection<RemoteId>, createdAt: Long, localDateTime: Long, zone: String, at: Long) {
  val instant = clampTime(createdAt)
  val wall = clampTime(localDateTime)
  for (id in assets) {
    if (patched(ASSET, id, at, "created_at", "local_date_time")) {
      execute("UPDATE remote_asset SET created_at = ?2, local_date_time = ?3, group_day = ?4 WHERE id = ?1", id, instant, wall, wallDay(wall))
    }
    if (patched(EXIF, id, at, "date_time_original", "time_zone")) {
      execute("UPDATE remote_exif SET date_time_original = ?2, time_zone = ?3 WHERE asset_id = ?1", id, instant, zone)
    }
  }
}

/** The names of the place come with the next sync. */
fun Transaction.patchLocation(assets: Collection<RemoteId>, latitude: Double, longitude: Double, at: Long) {
  for (id in assets) if (patched(EXIF, id, at, "latitude", "longitude")) {
    execute("UPDATE remote_exif SET latitude = ?2, longitude = ?3 WHERE asset_id = ?1", id, latitude, longitude)
  }
}

fun Transaction.patchDescription(asset: RemoteId, text: String, at: Long) {
  if (patched(EXIF, asset, at, "description")) execute("UPDATE remote_exif SET description = ?2 WHERE asset_id = ?1", asset, text)
}

fun Transaction.patchRating(asset: RemoteId, rating: Int?, at: Long) {
  if (patched(EXIF, asset, at, "rating")) execute("UPDATE remote_exif SET rating = ?2 WHERE asset_id = ?1", asset, rating)
}

/** Stacks that went into this one are no more. */
fun Transaction.patchStacked(stack: RemoteId, owner: RemoteId, cover: RemoteId, members: Collection<RemoteId>, at: Long) {
  for (id in members) {
    val before = single("SELECT stack_id FROM remote_asset WHERE id = ?1", id) { it.idOrNull(0) }
    if (before != null && before != stack) delete(RemoteTable.Stack, before)
  }
  upsert(RemoteTable.Stack, stack, at, at, owner, cover)
  for (id in members) if (patched(ASSET, id, at, "stack_id")) execute("UPDATE remote_asset SET stack_id = ?2 WHERE id = ?1", id, stack)
}

fun Transaction.patchUnstacked(stacks: Collection<RemoteId>, at: Long) {
  for (stack in stacks) {
    delete(RemoteTable.Stack, stack)
    for (id in query("SELECT id FROM remote_asset WHERE stack_id = ?1", stack) { it.id(0) }) {
      if (patched(ASSET, id, at, "stack_id")) execute("UPDATE remote_asset SET stack_id = NULL WHERE id = ?1", id)
    }
  }
}

fun Transaction.patchStackCover(stack: RemoteId, cover: RemoteId, at: Long) {
  if (patched(STACK, stack, at, "primary_asset_id")) execute("UPDATE stack SET primary_asset_id = ?2 WHERE id = ?1", stack, cover)
}

fun Transaction.patchAlbumCover(album: RemoteId, cover: RemoteId, at: Long) {
  if (patched(ALBUM, album, at, "thumbnail_asset_id")) execute("UPDATE remote_album SET thumbnail_asset_id = ?2 WHERE id = ?1", album, cover)
}

/** Also where it is an album of a space. */
fun Transaction.patchRemovedFromAlbum(album: RemoteId, assets: Collection<RemoteId>, at: Long) {
  for (id in assets) {
    patchGone(RemoteTable.RemoteAlbumAsset, at, album, id)
    patchGone(RemoteTable.SharedSpaceAlbumAsset, at, album, id)
  }
}

fun Transaction.patchProfilePicture(user: RemoteId, changedAt: Long) {
  for (table in listOf("auth_user", "user")) {
    execute("UPDATE $table SET has_profile_image = 1, profile_changed_at = ?2 WHERE id = ?1", user, clampTime(changedAt))
  }
}

/** What [change] does to a row decides whether it shows at all. */
private fun Transaction.moving(asset: RemoteId, change: (Long) -> Unit) {
  fun state() = single("SELECT row_key, visibility = 'timeline' AND deleted_at IS NULL, visibility, deleted_at FROM remote_asset WHERE id = ?1", asset) {
    Moving(it.long(0), it.boolean(1), it.text(2), it.longOrNull(3))
  }
  val before = state() ?: return
  change(before.row)
  val after = state()
  when {
    after == before -> Unit
    after?.inTimeline == false -> leave(before.row)
    else -> rearranged()
  }
}

private data class Moving(val row: Long, val inTimeline: Boolean, val visibility: String, val deletedAt: Long?)

/** Remembers that [fields] of a row were changed. False when there is no such row, and so nothing to change. */
private fun Transaction.patched(entity: String, id: RemoteId, at: Long, vararg fields: String): Boolean {
  val bytes = id.toBytes()
  if (long("SELECT count(*) FROM $entity WHERE ${tableOf(entity).byKey}", bytes) == 0L) return false
  for (field in fields) remember(entity, bytes, field, at)
  return true
}

internal fun Transaction.remember(entity: String, id: ByteArray, field: String, at: Long) {
  execute(
    "INSERT INTO patch VALUES (?1, ?2, ?3, (SELECT stream FROM sync_state), ?4, 0, NULL) ON CONFLICT (entity, id, field) " +
      "DO UPDATE SET stream = excluded.stream, at = excluded.at, held = 0, value = NULL",
    entity, id, field, at,
  )
  patchesChanged()
}

// What a stream says about a patched row

private class Patch(val entity: String, val id: ByteArray, val field: String, val stream: Long, val at: Long, val held: Boolean, val value: Any?)

private fun Transaction.patchesOf(entity: String, id: ByteArray): List<Patch> =
  query("SELECT entity, id, field, stream, at, held, value FROM patch WHERE entity = ?1 AND id = ?2", entity, id, row = ::patch)

private fun patch(row: Row) = Patch(row.text(0), row.blob(1), row.text(2), row.long(3), row.long(4), row.boolean(5), row.value(6))

private fun Transaction.hold(patch: Patch, value: Any?) =
  execute("UPDATE patch SET held = 1, value = ?4 WHERE entity = ?1 AND id = ?2 AND field = ?3", patch.entity, patch.id, patch.field, value)

private fun Transaction.release(patch: Patch) =
  execute("UPDATE patch SET held = 0, value = NULL WHERE entity = ?1 AND id = ?2 AND field = ?3", patch.entity, patch.id, patch.field)

private fun Transaction.drop(patch: Patch) =
  execute("DELETE FROM patch WHERE entity = ?1 AND id = ?2 AND field = ?3", patch.entity, patch.id, patch.field)

/** [line] with what is here, where it may be from before a change. */
internal fun Transaction.afterPatches(line: RemoteAssetRow): RemoteAssetRow {
  if (!hasPatches) return line
  val id = line.id.toBytes()
  var row = line
  for (patch in patchesOf(ASSET, id)) {
    val isNewer = stream > patch.stream
    if (patch.field == DELETED) {
      // Until it is gone the server has it in its trash. One that is not there was taken back.
      if (isNewer && line.deletedAt == null) drop(patch) else {
        hold(patch, line.visibility)
        row = row.copy(visibility = "hidden")
      }
      continue
    }
    val here = if (isNewer) null else single("SELECT ${patch.field} FROM remote_asset WHERE id = ?1", id) { it.value(0) to Unit }
    if (here == null) {
      drop(patch)
      continue
    }
    val value = here.first
    when (patch.field) {
      "is_favorite" -> {
        hold(patch, line.isFavorite)
        row = row.copy(isFavorite = value == 1L)
      }
      "visibility" -> {
        hold(patch, line.visibility)
        row = row.copy(visibility = value as String)
      }
      "deleted_at" -> {
        hold(patch, line.deletedAt)
        row = row.copy(deletedAt = value as Long?)
      }
      "created_at" -> {
        hold(patch, line.createdAt ?: value)
        row = row.copy(createdAt = value as Long)
      }
      "local_date_time" -> {
        hold(patch, line.localDateTime)
        row = row.copy(localDateTime = value as Long?)
      }
      "stack_id" -> {
        hold(patch, line.stackId)
        row = row.copy(stackId = (value as ByteArray?)?.let(::remoteId))
      }
      else -> error("a patch of ${patch.field}")
    }
  }
  return row
}

/** Whether the favorite the stream brings may be written. */
internal fun Transaction.mayFavorite(asset: RemoteId, favorite: Boolean): Boolean {
  if (!hasPatches) return true
  val patch = patchesOf(ASSET, asset.toBytes()).firstOrNull { it.field == "is_favorite" } ?: return true
  if (stream > patch.stream) drop(patch) else hold(patch, favorite)
  return stream > patch.stream
}

/** [values] with what is here, where they may be from before a change; null when the row is to stay away. */
internal fun Transaction.afterPatches(table: RemoteTable, values: Array<Any?>): Array<Any?>? {
  if (!hasPatches || !table.isPatched) return values
  val id = table.key.map { name -> (values[table.columns.indexOfFirst { it.name == name }] as RemoteId).toBytes() }.reduce(ByteArray::plus)
  var out = values
  for (patch in patchesOf(table.table, id)) {
    val isNewer = stream > patch.stream
    if (patch.field == LINK) {
      if (isNewer) drop(patch) else {
        hold(patch, heldRow(out))
        return null
      }
      continue
    }
    if (patch.field == ADDED) {
      // It is there for the server too: a removal that comes after this is one.
      if (isNewer) drop(patch) else if (patch.held) release(patch)
      continue
    }
    val here = if (isNewer) null else single("SELECT ${patch.field} FROM ${patch.entity} WHERE ${table.byKey}", *parts(id)) { it.value(0) to Unit }
    if (here == null) {
      drop(patch)
      continue
    }
    val column = table.columns.indexOfFirst { it.name == patch.field }
    hold(patch, values[column])
    out = out.copyOf().also { it[column] = here.first }
  }
  return out
}

/** Whether a stream's removal of a row may be from before the user added it. */
internal fun Transaction.holdsRemoval(table: RemoteTable, id: ByteArray): Boolean {
  if (!table.isPatched) return false
  val added = patchesOf(table.table, id).firstOrNull { it.field == ADDED } ?: return false
  if (stream > added.stream) return false
  hold(added, null)
  return true
}

/** The row is gone, and what was changed about it. */
internal fun Transaction.forgetPatches(id: ByteArray, vararg entities: String) {
  if (hasPatches) for (entity in entities) execute("DELETE FROM patch WHERE entity = ?1 AND id = ?2", entity, id)
}

/**
 * A whole stream has come. What began before it, it has settled; what only an earlier stream said, and this one did not say
 * anew, is how it is.
 */
internal fun Transaction.settlePatches(now: Long) {
  if (!hasPatches) return
  val settled = query("SELECT entity, id, field, stream, at, held, value FROM patch WHERE stream < ?1", stream, row = ::patch)
  for (patch in settled) {
    if (patch.field == DELETED && now - patch.at < DELETION_TAKES) continue
    if (patch.held) apply(patch)
    drop(patch)
  }
}

private fun Transaction.apply(patch: Patch) {
  when (patch.field) {
    LINK -> {
      // Forgotten first, or it would hold itself back.
      drop(patch)
      upsert(tableOf(patch.entity), *rowHeld(patch.value as String))
    }
    ADDED -> {
      drop(patch)
      delete(tableOf(patch.entity), *parts(patch.id))
    }
    DELETED -> execute("UPDATE remote_asset SET visibility = ?2 WHERE id = ?1", patch.id, patch.value)
    else -> {
      val table = tableOf(patch.entity)
      val parts = parts(patch.id)
      execute("UPDATE ${patch.entity} SET ${patch.field} = ?${parts.size + 1} WHERE ${table.byKey}", *parts, patch.value)
    }
  }
  if (patch.field == "local_date_time" && patch.value is Long) {
    execute("UPDATE remote_asset SET group_day = ?2 WHERE id = ?1", patch.id, wallDay(patch.value))
  }
}

private const val ASSET = "remote_asset"
private const val EXIF = "remote_exif"
private const val STACK = "stack"
private const val ALBUM = "remote_album"
private const val DELETED = "deleted"

/** The row was removed: what a stream says of it waits, in [Patch.value]. */
internal const val LINK = ""

/** The row was added: a stream's removal of it waits. */
internal const val ADDED = "+"

/** How long the server may take to delete what it said it would. */
const val DELETION_TAKES = 10 * 60_000L
