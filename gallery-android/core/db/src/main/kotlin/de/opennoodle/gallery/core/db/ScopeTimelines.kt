package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.GeoBounds
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.coroutineContext

/**
 * The timelines that are one query, with the rules of mobile/lib/infrastructure/repositories/shared_space_timeline.repository.dart.
 *
 * Nothing here shows a locked photo but [TimelineScope.Locked], which [DatabaseTimelines] opens only with the locked folder, and
 * nothing else shows there. Where the Flutter query asks for no visibility, which are the trash and albums,
 * this one takes what its server shows there: the timeline and the archive. The order is day, instant, row key, as everywhere;
 * Flutter orders some of these by the instant alone and then counts them into days.
 */
internal fun indexQuery(scope: TimelineScope, account: AccountKey?, zone: ZoneId, now: () -> Long = System::currentTimeMillis): IndexQuery? {
  if (scope is TimelineScope.Main) return MainTimeline(account, scope.view)
  if (scope is TimelineScope.DeviceAlbum) return DeviceAlbumTimeline(account, scope)
  if (account == null) return null
  return when (scope) {
    TimelineScope.Favorites -> Listed(FAVORITES, account, isPatchable = false)
    TimelineScope.Archive -> Listed(ARCHIVE, account)
    // The owner chose the day it went there, which is when it leaves too (2026-12): Flutter orders it by the day it was taken.
    TimelineScope.Trash -> ByMoment(TRASH, TimelineOrder.LastTrashedFirst, account, zone)
    TimelineScope.Locked -> Listed(LOCKED, account)
    // A row that changes its kind is only retiled.
    TimelineScope.Videos -> Listed(VIDEOS, account, isPatchable = false, showsTimelineOnly = true)
    TimelineScope.RecentlyTaken -> Listed(OWNED, account, account.userId, showsTimelineOnly = true)
    is TimelineScope.Partner -> Listed(OWNED, account, scope.user, showsTimelineOnly = true)
    is TimelineScope.Album -> Listed(ALBUM, account, scope.album, orderedBy = ALBUM_ORDER)
    is TimelineScope.SpaceAlbum -> Listed(SPACE_ALBUM, account, scope.album)
    is TimelineScope.Space -> Listed(SPACE, account, scope.space)
    is TimelineScope.Person -> Listed(PERSON, account, scope.person, showsTimelineOnly = true)
    is TimelineScope.Place -> Listed(PLACE, account, scope.city, showsTimelineOnly = true)
    is TimelineScope.Map -> MapTimeline(account, scope, now)
    is TimelineScope.RemoteAssets -> Listed(
      NAMED, account, scope.assets.joinToString("\",\"", "[\"", "\"]") { it.toString().replace("-", "") },
      order = if (scope.oldestFirst) TimelineOrder.OldestFirst else TimelineOrder.NewestFirst,
    )
    TimelineScope.RecentlyAdded -> ByMoment(RECENTLY_ADDED, TimelineOrder.LastAddedFirst, account, zone)
    is TimelineScope.Main, is TimelineScope.DeviceAlbum, is TimelineScope.Other -> null
  }
}

/** Row key, tile and whether the phone has a copy, in the order of the timeline. */
private class Listed(
  private val sql: String,
  private val account: AccountKey,
  private val argument: Any? = null,
  override val isPatchable: Boolean = true,
  override val showsTimelineOnly: Boolean = false,
  /** Says whether the list is there at all, and 'asc' or 'desc'. */
  private val orderedBy: String? = null,
  /** The order where the page decides it, not [orderedBy]. */
  private val order: TimelineOrder = TimelineOrder.NewestFirst,
) : IndexQuery {
  override val statements: List<String> get() = listOfNotNull(sql.replace(DIRECTION, "DESC"), orderedBy)

  override suspend fun snapshot(sql: Sql, version: Long): IndexSnapshot {
    val out = IndexBuilder(version, 1024)
    val order = if (orderedBy == null) order else when (sql.single(orderedBy, argument) { it.text(0) }) {
      null -> return out.build()
      "asc" -> TimelineOrder.OldestFirst
      else -> TimelineOrder.NewestFirst
    }
    val query = this.sql.replace(DIRECTION, if (order == TimelineOrder.OldestFirst) "ASC" else "DESC")
    sql.use(query, if ("?2" in query) arrayOf(account.userId, argument) else arrayOf<Any?>(account.userId)) {
      var row = 0
      while (step()) {
        if (row++ and 0xfff == 0) coroutineContext.ensureActive()
        out.add(getLong(0), getLong(1))
      }
    }
    return out.build(order)
  }
}

/** What lies within the map, as `_watchMapBucket` and `inBounds` have it. */
private class MapTimeline(private val account: AccountKey, private val scope: TimelineScope.Map, private val now: () -> Long) : IndexQuery {
  override val statements get() = listOf(MAP_BY_PLACE)

  // A favorite decides whether a photo is here at all.
  override val isPatchable get() = !scope.filter.onlyFavorites
  override val showsTimelineOnly get() = !scope.filter.archived

  override suspend fun snapshot(sql: Sql, version: Long): IndexSnapshot {
    val out = IndexBuilder(version, 1024)
    val within = scope.bounds
    val arguments = mapArguments(account, scope.filter, now()) + listOf(within.south, within.north, within.west, within.east, scope.places?.let(::jsonOf))
    // A search by place is for few of them.
    val query = if (scope.places == null && sql.isMapFull(scope.filter, within)) MAP_BY_PHOTO else MAP_BY_PLACE
    sql.use(query, arguments.toTypedArray()) {
      var row = 0
      while (step()) {
        if (row++ and 0xfff == 0) coroutineContext.ensureActive()
        out.add(getLong(0), getLong(1))
      }
    }
    return out.build()
  }
}

/**
 * By the day of a moment that is not when it was taken, the upload or the trashing, as the phone's clock has it. [sql] gives it as its
 * third column, latest first. Those the server has no time for are left out.
 */
private class ByMoment(private val sql: String, private val order: TimelineOrder, private val account: AccountKey, private val zone: ZoneId) : IndexQuery {
  override val statements get() = listOf(sql)

  // The moment is not part of a tile.
  override val isPatchable get() = false

  override suspend fun snapshot(sql: Sql, version: Long): IndexSnapshot {
    val out = IndexBuilder(version, 1024)
    var day = 0L
    // Nearly every photo is of the same day as the one before, and none of a later one.
    var from = Long.MAX_VALUE
    sql.use(this.sql, arrayOf(account.userId)) {
      var row = 0
      while (step()) {
        if (row++ and 0xfff == 0) coroutineContext.ensureActive()
        val at = getLong(2)
        if (at < from) {
          val date = Instant.ofEpochMilli(clampTime(at)).atZone(zone).toLocalDate()
          day = date.toEpochDay()
          from = date.atStartOfDay(zone).toInstant().toEpochMilli()
        }
        out.add(getLong(0), (day shl 32) or (getLong(1) and 0xffffffffL))
      }
    }
    return out.build(order)
  }
}

/** What the media store has in one bucket, every file on its own. Whether the server has it is a match of the viewer's own. */
private class DeviceAlbumTimeline(private val account: AccountKey?, private val scope: TimelineScope.DeviceAlbum) : IndexQuery {
  override val statements get() = listOf(DEVICE_ALBUM)
  override val isPatchable get() = false

  override suspend fun snapshot(sql: Sql, version: Long): IndexSnapshot {
    val out = IndexBuilder(version, 1024)
    sql.use(DEVICE_ALBUM, arrayOf(account?.userId ?: MainTimeline.NOBODY, scope.volume, scope.bucketId)) {
      while (step()) out.add(getLong(0), getLong(1))
    }
    return out.build()
  }
}

private const val DIRECTION = "/*direction*/"
internal const val SHOWN = "r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')"
internal const val IN_TIMELINE = "r.deleted_at IS NULL AND r.visibility = 'timeline'"

// A tile's bits are fixed (TileFlags), so the copy on this phone is one more of them.
private const val COLUMNS = "r.row_key, r.tile | (EXISTS (SELECT 1 FROM device_asset d WHERE d.checksum = r.checksum) * ${TileFlags.ON_DEVICE})"
private const val ORDER = "ORDER BY r.group_day $DIRECTION, r.created_at $DIRECTION, r.row_key $DIRECTION"

/** Partners in the viewer's timeline. */
private const val OWNERS = MainTimeline.OWNERS

private const val ALL_PARTNERS = "(SELECT shared_by_id FROM partner WHERE shared_with_id = ?1)"

// Favorites ignore that a space is hidden from the timeline, and respect that the viewer hid an album of it.
private const val IN_ANY_SPACE = """(
  EXISTS (
    SELECT 1 FROM shared_space_asset sa JOIN shared_space_member m ON m.space_id = sa.space_id AND m.user_id = ?1
    WHERE sa.asset_id = r.id
  ) OR EXISTS (
    SELECT 1 FROM shared_space_library sl JOIN shared_space_member m ON m.space_id = sl.space_id AND m.user_id = ?1
    WHERE sl.library_id = r.library_id
  ) OR EXISTS (
    SELECT 1 FROM shared_space_album_asset aa
    JOIN shared_space_album_link l ON l.album_id = aa.album_id
    JOIN shared_space_member m ON m.space_id = l.space_id AND m.user_id = ?1
    WHERE aa.asset_id = r.id AND NOT EXISTS (
      SELECT 1 FROM shared_space_album_hidden h WHERE h.space_id = l.space_id AND h.album_id = l.album_id AND h.user_id = ?1
    )
  )
)"""

// `viewer_visibility.dart`: here it is the album's own flag that counts, not the viewer's hide, as in the server's search.
private const val THROUGH_SPACE = """(
  EXISTS (
    SELECT 1 FROM shared_space_asset sa
    JOIN shared_space_member m ON m.space_id = sa.space_id AND m.user_id = ?1 AND m.show_in_timeline = 1
    WHERE sa.asset_id = r.id
  ) OR EXISTS (
    SELECT 1 FROM shared_space_library sl
    JOIN shared_space_member m ON m.space_id = sl.space_id AND m.user_id = ?1 AND m.show_in_timeline = 1
    WHERE sl.library_id = r.library_id
  ) OR EXISTS (
    SELECT 1 FROM shared_space_album_asset aa
    JOIN shared_space_album_link l ON l.album_id = aa.album_id AND l.show_in_timeline = 1
    JOIN shared_space_member m ON m.space_id = l.space_id AND m.user_id = ?1 AND m.show_in_timeline = 1
    WHERE aa.asset_id = r.id
  )
)"""

internal const val VISIBLE_TO_VIEWER = "(r.owner_id = ?1 OR r.owner_id IN $OWNERS OR $THROUGH_SPACE)"

/** What a map shows (`map.repository.dart`), with [mapArguments] from the second parameter on. */
internal const val ON_MAP = """
r.deleted_at IS NULL AND (r.visibility = 'timeline' OR ?2 AND r.visibility = 'archive')
AND (NOT ?3 OR r.is_favorite = 1)
AND (?5 IS NULL OR r.created_at >= ?5) AND (?6 IS NULL OR r.created_at <= ?6)
AND (r.owner_id = ?1 OR ?4 AND r.owner_id IN $OWNERS OR $THROUGH_SPACE)"""

/** From the places: each photo is looked up, all over the table. What there is to do is as much as there are places. */
internal const val PHOTOS_BY_PLACE = "FROM remote_exif e CROSS JOIN remote_asset r ON r.id = e.asset_id"

/**
 * From the timeline's index, which has only what is in the timeline: both tables are read nearly as they lie, and no photo of another time
 * is looked up, but every photo of the library is passed, however few have a place.
 */
internal const val PLACES_BY_PHOTO =
  "FROM remote_asset r INDEXED BY remote_asset_timeline CROSS JOIN remote_exif e ON e.asset_id = r.id AND r.visibility = 'timeline' AND r.deleted_at IS NULL"

/** With one photo in so many on the map, reading by place and by photo take as long; with more, by photo is faster. */
private const val FULL = 2

// Row keys count up, so the last is at least how many there are. Nothing but the index of places is read, and no more of it than decides.
private const val IS_MAP_FULL = """
SELECT (SELECT count(*) FROM (
  SELECT 1 FROM remote_exif e WHERE e.latitude BETWEEN ?1 AND ?2
  AND CASE WHEN ?3 <= ?4 THEN e.longitude BETWEEN ?3 AND ?4 ELSE e.longitude >= ?3 OR e.longitude <= ?4 END
  LIMIT (SELECT max(row_key) / $FULL FROM remote_asset)
)) >= (SELECT max(row_key) / $FULL FROM remote_asset)"""

/** Whether so many photos are [within] the map that it is read by photo ([PLACES_BY_PHOTO]), which finds none of the archive. */
internal fun Sql.isMapFull(filter: MapFilter, within: GeoBounds): Boolean =
  !filter.archived && long(IS_MAP_FULL, within.south, within.north, within.west, within.east) == 1L

/** [names] as one parameter, read with `json_each`. A server may name a place anything. */
private fun jsonOf(names: Set<String>): String = JsonArray(names.map { JsonPrimitive(it) }).toString()

internal fun mapArguments(account: AccountKey, filter: MapFilter, now: Long): List<Any?> =
  listOf(account.userId, filter.archived, filter.onlyFavorites, filter.partners, filter.since(now), filter.until)

/**
 * Of the viewer's own stacks an album shows one photo: the cover if the album has it, else the earliest the album has. Other
 * people's stay apart (`album_stack_collapse.dart`).
 */
private fun ownStacks(members: String) = """(
  r.stack_id IS NULL OR NOT EXISTS (
    SELECT 1 FROM remote_asset ahead JOIN stack s ON s.id = ahead.stack_id
    WHERE ahead.stack_id = r.stack_id AND ahead.id <> r.id AND s.owner_id = ?1
    AND ahead.deleted_at IS NULL AND ahead.visibility IN ('timeline', 'archive')
    AND EXISTS (SELECT 1 FROM $members member WHERE member.album_id = ?2 AND member.asset_id = ahead.id)
    AND (
      ahead.id = s.primary_asset_id OR (
        r.id <> s.primary_asset_id AND (ahead.created_at < r.created_at OR (ahead.created_at = r.created_at AND ahead.id < r.id))
      )
    )
  )
)"""

private const val FAVORITES = """
SELECT $COLUMNS FROM remote_asset r
WHERE r.is_favorite = 1 AND $SHOWN
AND (r.owner_id = ?1 OR (r.visibility = 'timeline' AND r.owner_id IN $OWNERS) OR $IN_ANY_SPACE)
$ORDER"""

private const val ARCHIVE = """
SELECT $COLUMNS FROM remote_asset r
WHERE r.deleted_at IS NULL AND r.visibility = 'archive' AND r.owner_id = ?1
$ORDER"""

// Trashed together, they keep the order in which they were taken.
private const val TRASH = """
SELECT $COLUMNS, r.deleted_at FROM remote_asset r
WHERE r.deleted_at IS NOT NULL AND r.visibility IN ('timeline', 'archive') AND r.owner_id = ?1
ORDER BY r.deleted_at DESC, r.created_at DESC, r.row_key DESC"""

private const val LOCKED = """
SELECT $COLUMNS FROM remote_asset r
WHERE r.deleted_at IS NULL AND r.visibility = 'locked' AND r.owner_id = ?1
$ORDER"""

private const val VIDEOS = """
SELECT $COLUMNS FROM remote_asset r
WHERE r.type = 'video' AND $IN_TIMELINE AND $VISIBLE_TO_VIEWER
$ORDER"""

private const val OWNED = """
SELECT $COLUMNS FROM remote_asset r
WHERE $IN_TIMELINE AND r.owner_id = ?2 AND ?1 IS NOT NULL
$ORDER"""

private const val RECENTLY_ADDED = """
SELECT $COLUMNS, r.uploaded_at FROM remote_asset r
WHERE r.uploaded_at IS NOT NULL AND $SHOWN AND r.owner_id = ?1
ORDER BY r.uploaded_at DESC, r.row_key DESC"""

private const val ALBUM_ORDER = "SELECT asset_order FROM remote_album WHERE id = ?1"

private val ALBUM = """
SELECT $COLUMNS FROM remote_album_asset a CROSS JOIN remote_asset r ON r.id = a.asset_id
WHERE a.album_id = ?2 AND $SHOWN AND ${ownStacks("remote_album_asset")}
$ORDER"""

private val SPACE_ALBUM = """
SELECT $COLUMNS FROM shared_space_album_asset a CROSS JOIN remote_asset r ON r.id = a.asset_id
WHERE a.album_id = ?2 AND $SHOWN AND ${ownStacks("shared_space_album_asset")}
$ORDER"""

// Everyone's stacks collapse to their cover, or lie flat when the cover did not come along.
internal const val SPACE_PATH = """path (row_key) AS (
  SELECT r.row_key FROM shared_space_asset sa CROSS JOIN remote_asset r ON r.id = sa.asset_id WHERE sa.space_id = ?2
  UNION
  SELECT r.row_key FROM shared_space_library sl CROSS JOIN remote_asset r ON r.library_id = sl.library_id WHERE sl.space_id = ?2
  UNION
  SELECT r.row_key FROM shared_space_album_link l
  CROSS JOIN shared_space_album_asset aa ON aa.album_id = l.album_id
  CROSS JOIN remote_asset r ON r.id = aa.asset_id
  WHERE l.space_id = ?2 AND l.show_in_timeline = 1
)"""

internal const val SPACE_SHOWN = """FROM path CROSS JOIN remote_asset r ON r.row_key = path.row_key LEFT JOIN stack s ON s.id = r.stack_id
WHERE ?1 IS NOT NULL AND $SHOWN AND (
  r.stack_id IS NULL OR r.id = s.primary_asset_id
  OR NOT EXISTS (SELECT 1 FROM remote_asset cover WHERE cover.id = s.primary_asset_id)
)"""

private const val SPACE = """
WITH $SPACE_PATH
SELECT $COLUMNS $SPACE_SHOWN
$ORDER"""

// As far as faces are synced: the viewer's own photos and those of every partner, in the timeline or not (immich-32675).
private const val PERSON = """
SELECT $COLUMNS FROM remote_asset r
WHERE r.id IN (SELECT f.asset_id FROM asset_face f WHERE f.person_id = ?2 AND f.is_visible = 1 AND f.deleted_at IS NULL)
AND $IN_TIMELINE AND (r.owner_id = ?1 OR r.owner_id IN $ALL_PARTNERS)
$ORDER"""

private const val PLACE = """
SELECT $COLUMNS FROM remote_exif e CROSS JOIN remote_asset r ON r.id = e.asset_id
WHERE e.city = ?2 AND $IN_TIMELINE AND $VISIBLE_TO_VIEWER
$ORDER"""

private const val ON_THE_MAP = """
WHERE e.latitude BETWEEN ?7 AND ?8 AND (
  CASE WHEN ?9 <= ?10 THEN e.longitude BETWEEN ?9 AND ?10 ELSE e.longitude >= ?9 OR e.longitude <= ?10 END
) AND (
  ?11 IS NULL OR e.city IN (SELECT value FROM json_each(?11)) OR e.country IN (SELECT value FROM json_each(?11))
) AND $ON_MAP
ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC"""

internal const val MAP_BY_PLACE = "SELECT $COLUMNS $PHOTOS_BY_PLACE $ON_THE_MAP"

/** In the index's own order, so nothing is sorted. */
internal const val MAP_BY_PHOTO = "SELECT $COLUMNS $PLACES_BY_PHOTO $ON_THE_MAP"

private const val NAMED = """
SELECT $COLUMNS FROM remote_asset r
WHERE r.id IN (SELECT unhex(value) FROM json_each(?2)) AND $SHOWN AND ?1 IS NOT NULL
$ORDER"""

private const val DEVICE_ALBUM = """
SELECT d.row_key, d.tile | (EXISTS (
  SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1
) * ${TileFlags.ON_SERVER})
FROM device_asset d JOIN device_album a ON a.album_key = d.album_key
WHERE a.volume = ?2 AND a.bucket_id = ?3
ORDER BY d.group_day DESC, d.created_at DESC, d.row_key DESC"""
