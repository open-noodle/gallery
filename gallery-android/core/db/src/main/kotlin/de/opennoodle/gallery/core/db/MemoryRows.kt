package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.KnownPhotos
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryPhoto
import de.opennoodle.gallery.core.api.SyncedMemory
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.ServerText
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The viewer's own memories. [at] is midnight UTC of the day: those to be shown on it, or without [lasting] those that were shown by then.
 * One none of whose photos is in the timeline is none.
 */
internal fun Sql.memories(account: AccountKey, at: Long, lasting: Boolean, saved: Boolean): List<SyncedMemory> =
  gathered(query(MEMORIES, account.userId, at, lasting, saved) { it.line() })

internal fun Sql.memory(account: AccountKey, id: RemoteId): SyncedMemory? = gathered(query(MEMORY, account.userId, id) { it.line() }).singleOrNull()

/** What can be shown of [ids], and what not any more. The others are not here: they may be somebody else's, or not synced yet. */
internal fun Sql.memoryPhotos(account: AccountKey, ids: Collection<RemoteId>): KnownPhotos {
  val gone = HashSet<RemoteId>()
  val rows = LinkedHashMap<RowKey, Pair<RemoteId, String?>>()
  query(PHOTOS, DatabaseCollections.idList(ids)) { row ->
    if (row.boolean(2)) rows[RowKey(0, row.long(1))] = row.id(0) to row.textOrNull(3)?.let { ServerText.line(it) }?.ifEmpty { null } else gone += row.id(0)
  }
  val shown = assetDetails(rows.keys, account).mapNotNull { details -> rows[details.ref.row]?.let { (id, city) -> id to MemoryPhoto(details, city) } }
  return KnownPhotos(shown.toMap(), gone)
}

internal val MEMORY_STATEMENTS get() = listOf(MEMORIES)
internal val MEMORY_PHOTO_STATEMENTS get() = listOf(PHOTOS, SERVER_PHOTOS)
internal val MEMORY_TABLES = setOf("memory", "memory_asset")

private class Line(val memory: SyncedMemory, val photo: RemoteId)

private fun Row.line() = Line(SyncedMemory(id(0), MemoryFacts.of(text(1), data(text(2))), boolean(3), long(4), emptyList(), longOrNull(6), boolean(7)), id(5))

private fun data(text: String): JsonObject = try {
  Json.parseToJsonElement(text) as? JsonObject
} catch (_: SerializationException) {
  null
} ?: JsonObject(emptyMap())

private fun gathered(lines: List<Line>): List<SyncedMemory> = lines.groupBy { it.memory.id }.values.map { of ->
  of.first().memory.let { SyncedMemory(it.id, it.facts, it.isSaved, it.memoryAt, of.map { line -> line.photo }, it.showAt, it.isSeen) }
}

private const val COLUMNS = """SELECT m.id, m.type, m.data, m.is_saved, m.memory_at, r.id, m.show_at, m.seen_at IS NOT NULL
FROM memory m JOIN memory_asset l ON l.memory_id = m.id
JOIN remote_asset r ON r.id = l.asset_id AND r.deleted_at IS NULL AND r.visibility = 'timeline'
WHERE m.owner_id = ?1 AND m.deleted_at IS NULL"""

// Birthdays first, on the day (v4.0); then as the server orders them.
private const val MEMORIES = """$COLUMNS
  AND (m.show_at IS NULL OR m.show_at <= ?2) AND (NOT ?3 OR m.hide_at IS NULL OR m.hide_at >= ?2) AND (NOT ?4 OR m.is_saved)
ORDER BY ?3 AND m.type = 'birthday' DESC, m.show_at IS NULL, m.show_at DESC, m.memory_at DESC, m.id, r.created_at, r.row_key"""

private const val MEMORY = """$COLUMNS AND m.id = ?2 ORDER BY r.created_at, r.row_key"""

private const val PHOTOS = """
SELECT r.id, r.row_key, r.deleted_at IS NULL AND r.visibility = 'timeline', e.city
FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value) LEFT JOIN remote_exif e ON e.asset_id = r.id"""

/** The tables that details are made of. */
private const val SERVER_PHOTOS = "SELECT 1 FROM remote_asset r LEFT JOIN device_asset d ON d.checksum = r.checksum"
