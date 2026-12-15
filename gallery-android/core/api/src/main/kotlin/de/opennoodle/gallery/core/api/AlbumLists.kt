package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.collections.SortOrder
import de.opennoodle.gallery.core.model.collections.SpaceAlbumItem
import de.opennoodle.gallery.core.model.collections.SpaceAlbumSortMode
import de.opennoodle.gallery.core.model.collections.SpaceItem
import de.opennoodle.gallery.core.model.collections.SpaceSortMode
import de.opennoodle.gallery.core.model.collections.filterAndSortSpaceAlbums
import de.opennoodle.gallery.core.model.collections.filterAndSortSpaces
import java.time.Instant

/** Declaration order is menu order. [storeIndex] is what a setting stores and never changes; [label] is a translation key. */
enum class AlbumSortMode(val storeIndex: Int, val label: String, val defaultOrder: SortOrder) {
  Title(1, "sort_title", SortOrder.Asc),
  PhotoCount(4, "sort_items", SortOrder.Desc),
  LastModified(3, "sort_modified", SortOrder.Desc),
  Created(0, "sort_created", SortOrder.Desc),
  MostRecent(2, "sort_recent", SortOrder.Desc),
  Oldest(5, "sort_oldest", SortOrder.Asc);

  fun effectiveOrder(reverse: Boolean): SortOrder = if (reverse) defaultOrder.reversed() else defaultOrder
}

enum class AlbumFilter { All, Mine, SharedWithMe }

/** Albums whose name or description holds [query], and that are whose [filter] says. */
fun filterAlbums(albums: List<Album>, query: String, filter: AlbumFilter, viewer: RemoteId?): List<Album> {
  val words = query.trim().lowercase()
  return albums.filter { album ->
    (words in album.name.lowercase() || words in album.description.lowercase()) && (viewer == null || when (filter) {
      AlbumFilter.All -> true
      AlbumFilter.Mine -> album.owner?.id == viewer
      AlbumFilter.SharedWithMe -> album.owner?.id != viewer
    })
  }
}

/**
 * Ties by name; an album without photos is last when ordered by those, whichever way. Then the pinned ones first, each part in that
 * order (`RemoteAlbumService.sortAlbums`, fixtures/album_sort).
 */
fun sortAlbums(albums: List<Album>, mode: AlbumSortMode, reverse: Boolean = false): List<Album> {
  val sign = if (mode.effectiveOrder(reverse) == SortOrder.Asc) 1 else -1
  fun byDate(date: (Album) -> Long?) = Comparator<Album> { a, b ->
    val first = date(a)
    val second = date(b)
    when {
      first == null || second == null -> (first == null).compareTo(second == null)
      else -> sign * first.compareTo(second)
    }
  }
  val byName = compareBy<Album> { it.name.lowercase() }
  val by: Comparator<Album> = when (mode) {
    AlbumSortMode.Title -> Comparator { a, b -> sign * byName.compare(a, b) }
    AlbumSortMode.PhotoCount -> Comparator { a, b -> sign * a.photos.compareTo(b.photos) }
    AlbumSortMode.LastModified -> Comparator { a, b -> sign * a.updatedAt.compareTo(b.updatedAt) }
    AlbumSortMode.Created -> Comparator { a, b -> sign * a.createdAt.compareTo(b.createdAt) }
    AlbumSortMode.MostRecent -> byDate { it.lastAt }
    AlbumSortMode.Oldest -> byDate { it.firstAt }
  }
  return pinnedFirst(albums.sortedWith(by.then(byName).thenBy { it.id.toString() }))
}

/** The pinned albums first, each part in the order given: the list's last step, and the whole of the picker's (`album_selector.widget.dart`). */
fun pinnedFirst(albums: List<Album>): List<Album> = albums.sortedBy { !it.isPinned }

/** As `collection_sort.dart` does, which the fixtures hold it to. */
fun sortSpaces(spaces: List<Space>, query: String, mode: SpaceSortMode, reverse: Boolean = false): List<Space> {
  val byId = spaces.associateBy { it.id.toString() }
  val items = spaces.map {
    SpaceItem(
      it.id.toString(), it.name, Instant.ofEpochMilli(it.createdAt), Instant.ofEpochMilli(it.updatedAt),
      it.lastActivityAt?.let(Instant::ofEpochMilli), it.members.size, it.photos,
    )
  }
  return filterAndSortSpaces(items, query, mode, reverse).map { byId.getValue(it.id) }
}

fun sortSpaceAlbums(albums: List<SpaceAlbum>, query: String, mode: SpaceAlbumSortMode, reverse: Boolean = false): List<SpaceAlbum> {
  val byId = albums.associateBy { it.id.toString() }
  val items = albums.map {
    SpaceAlbumItem(
      it.id.toString(), it.name, it.description, it.photos, Instant.ofEpochMilli(it.linkedAt), Instant.ofEpochMilli(it.updatedAt),
      Instant.ofEpochMilli(it.createdAt), it.firstDay?.let(Instant::ofEpochMilli), it.lastDay?.let(Instant::ofEpochMilli),
    )
  }
  return filterAndSortSpaceAlbums(items, query, mode, reverse).map { byId.getValue(it.id) }
}
