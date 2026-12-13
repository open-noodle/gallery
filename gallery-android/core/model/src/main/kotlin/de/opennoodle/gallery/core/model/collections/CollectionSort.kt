package de.opennoodle.gallery.core.model.collections

import java.time.Instant

/*
 * Filtering and ordering of the Spaces grid and a space's linked albums. Same rules as the Flutter app's
 * `collection_sort.dart`, which `fixtures/collection_sort` records and the Kotlin tests replay.
 */

enum class SortOrder {
  Asc, Desc;

  fun reversed(): SortOrder = if (this == Asc) Desc else Asc
}

/**
 * Declaration order is menu order. `storeIndex` and the Dart names (`photoCount`) are what a setting stores, so neither
 * changes once shipped; `label` is a translation key.
 */
enum class SpaceAlbumSortMode(val storeIndex: Int, val label: String, val defaultOrder: SortOrder) {
  Name(0, "sort_title", SortOrder.Asc),
  PhotoCount(1, "sort_items", SortOrder.Desc),
  RecentlyUpdated(3, "sort_modified", SortOrder.Desc),
  DateCreated(4, "sort_created", SortOrder.Desc),
  MostRecentPhoto(5, "sort_recent", SortOrder.Desc),
  OldestPhoto(6, "sort_oldest", SortOrder.Desc),
  RecentlyLinked(2, "sort_recently_linked", SortOrder.Desc);

  fun effectiveOrder(reverse: Boolean): SortOrder = if (reverse) defaultOrder.reversed() else defaultOrder
}

enum class SpaceSortMode(val storeIndex: Int, val label: String, val defaultOrder: SortOrder) {
  Name(0, "name", SortOrder.Asc),
  RecentActivity(1, "sort_recent_activity", SortOrder.Desc),
  DateCreated(2, "sort_date_created", SortOrder.Desc),
  Members(3, "sort_members", SortOrder.Desc),
  Photos(4, "sort_photos", SortOrder.Desc);

  fun effectiveOrder(reverse: Boolean): SortOrder = if (reverse) defaultOrder.reversed() else defaultOrder
}

data class SpaceAlbumItem(
  val id: String,
  val name: String,
  val description: String?,
  val assetCount: Int,
  val linkedAt: Instant,
  val updatedAt: Instant,
  val createdAt: Instant,
  val startDate: Instant?,
  val endDate: Instant?,
)

/** A server field that is absent and one that is null both arrive as null. [updatedAt] is null when the server sent none. */
data class SpaceItem(
  val id: String,
  val name: String,
  val createdAt: Instant,
  val updatedAt: Instant?,
  val lastActivityAt: Instant?,
  val memberCount: Int?,
  val assetCount: Int?,
)

// Dart's String.trim: Unicode White_Space plus the byte order mark. Kotlin's isWhitespace misses U+0085 and U+FEFF.
private fun isDartWhitespace(c: Char) = c.code in 0x09..0x0D || c.code == 0x20 || c.code == 0x85 || c.code == 0xA0 ||
  c.code == 0x1680 || c.code in 0x2000..0x200A || c.code == 0x2028 || c.code == 0x2029 || c.code == 0x202F ||
  c.code == 0x205F || c.code == 0x3000 || c.code == 0xFEFF

/** Case-insensitive, trimmed, literal substring; no regex and no diacritic folding. An absent field never matches. */
private fun matches(fields: List<String?>, query: String): Boolean {
  val q = query.trim(::isDartWhitespace).lowercase()
  if (q.isEmpty()) return true
  return fields.any { it != null && it.lowercase().contains(q) }
}

// UTF-16 order, like Dart's String.compareTo.
private fun byName(a: String, b: String) = a.lowercase().compareTo(b.lowercase())

/**
 * Albums with no photo dates sort last in both directions. Null defers to the caller: both missing is a tie, both present
 * is a real comparison. Each photo-date mode checks its own field.
 */
private fun unknownDateLast(a: Instant?, b: Instant?): Int? = when {
  a == null && b == null -> null
  a == null -> 1
  b == null -> -1
  else -> null
}

fun filterAndSortSpaceAlbums(
  items: List<SpaceAlbumItem>,
  query: String,
  mode: SpaceAlbumSortMode,
  reverse: Boolean,
): List<SpaceAlbumItem> {
  val sign = if (mode.effectiveOrder(reverse) == SortOrder.Asc) 1 else -1
  val comparator = Comparator<SpaceAlbumItem> { a, b ->
    val unknown = when (mode) {
      SpaceAlbumSortMode.MostRecentPhoto -> unknownDateLast(a.endDate, b.endDate)
      SpaceAlbumSortMode.OldestPhoto -> unknownDateLast(a.startDate, b.startDate)
      else -> null
    }
    if (unknown != null) return@Comparator unknown
    val c = when (mode) {
      SpaceAlbumSortMode.Name -> byName(a.name, b.name)
      SpaceAlbumSortMode.PhotoCount -> a.assetCount.compareTo(b.assetCount)
      SpaceAlbumSortMode.RecentlyLinked -> a.linkedAt.compareTo(b.linkedAt)
      SpaceAlbumSortMode.RecentlyUpdated -> a.updatedAt.compareTo(b.updatedAt)
      SpaceAlbumSortMode.DateCreated -> a.createdAt.compareTo(b.createdAt)
      SpaceAlbumSortMode.MostRecentPhoto -> if (a.endDate == null) 0 else a.endDate.compareTo(b.endDate!!)
      SpaceAlbumSortMode.OldestPhoto -> if (a.startDate == null) 0 else a.startDate.compareTo(b.startDate!!)
    }
    if (c != 0) return@Comparator sign * c
    val n = byName(a.name, b.name)
    if (n != 0) n else a.id.compareTo(b.id)
  }
  return items.filter { matches(listOf(it.name, it.description), query) }.sortedWith(comparator)
}

private fun SpaceItem.activity(): Instant = lastActivityAt ?: updatedAt ?: createdAt

fun filterAndSortSpaces(items: List<SpaceItem>, query: String, mode: SpaceSortMode, reverse: Boolean): List<SpaceItem> {
  val sign = if (mode.effectiveOrder(reverse) == SortOrder.Asc) 1 else -1
  val comparator = Comparator<SpaceItem> { a, b ->
    val c = when (mode) {
      SpaceSortMode.Name -> byName(a.name, b.name)
      SpaceSortMode.RecentActivity -> a.activity().compareTo(b.activity())
      SpaceSortMode.DateCreated -> a.createdAt.compareTo(b.createdAt)
      SpaceSortMode.Members -> (a.memberCount ?: 0).compareTo(b.memberCount ?: 0)
      SpaceSortMode.Photos -> (a.assetCount ?: 0).compareTo(b.assetCount ?: 0)
    }
    if (c != 0) return@Comparator sign * c
    val n = byName(a.name, b.name)
    if (n != 0) n else a.id.compareTo(b.id)
  }
  return items.filter { matches(listOf(it.name), query) }.sortedWith(comparator)
}
