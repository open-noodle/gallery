package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.grid.WidgetSize
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest

/**
 * What a pin with a widget of its own draws at its size (#1425; iOS `PinContent`). A tile, strip or small pin is its cover, with its
 * name (and, but on a tile, its count) over it. A medium or large one is a mosaic of its page's first photos: medium one large photo
 * and up to four small beside it, large up to three by three. Fewer photos share the card ([FittedRows]), so no place is left empty.
 * Without photos (an empty album), before they are read, and without the server, it is its cover: the widget is a cell of the grid, so
 * its size never changes in between.
 */
sealed interface PinContent {
  data object Cover : PinContent

  /** How many of the first photos it shows. */
  data class Mosaic(val shown: Int) : PinContent

  companion object {
    /** How many photos the mosaic of [size] shows at most; none for the sizes that are a cover. */
    fun most(size: WidgetSize): Int = when (size) {
      WidgetSize.Medium -> 5
      WidgetSize.Large -> 9
      else -> 0
    }

    /** [photos]: how many the page has, null while they are read. */
    fun of(size: WidgetSize, photos: Int?, isOffline: Boolean): PinContent {
      val most = most(size)
      if (most == 0 || isOffline || photos == null || photos <= 0) return Cover
      return Mosaic(minOf(photos, most))
    }

    /** A tile is too small for a count under its name. */
    fun showsCount(size: WidgetSize): Boolean = size != WidgetSize.Tile

    /** How many small photos stand beside the large one in a medium mosaic of [count]; with none, the large one fills it. */
    fun mediumBeside(count: Int): Int = maxOf(0, minOf(count, most(WidgetSize.Medium)) - 1)
  }
}

/** The page a pin opens, as the viewer and a mosaic read it: null where none is read here (a space's person). */
fun Pins.scopeOf(route: Route): TimelineScope? = when (route) {
  is Route.Photos -> route.list.scope
  is Route.Album -> TimelineScope.Album(route.id)
  is Route.Space -> TimelineScope.Space(route.id)
  is Route.Person -> if (route.space == null) TimelineScope.Person(route.id) else null
  is Route.Partner -> TimelineScope.Partner(route.user)
  is Route.DeviceAlbum -> TimelineScope.DeviceAlbum(route.volume, route.bucketId)
  else -> null
}

/** A pinned page's first photos ([rows], read as [photos]) and how many it has: what its mosaic shows, and where a photo opens. */
class PinPhotos(val scope: TimelineScope, val count: Int, val rows: List<RowKey>, val photos: List<AssetDetails>) {
  override fun equals(other: Any?) = other is PinPhotos && other.scope == scope && other.count == count && other.rows == rows &&
    other.photos.map { it.ref to it.contentVersion } == photos.map { it.ref to it.contentVersion }

  override fun hashCode() = (scope.hashCode() * 31 + count) * 31 + rows.hashCode()
}

/**
 * Of one pinned page, while somebody collects it: its first [most] photos, from where the page reads them (the database, as the page
 * does). Nothing while it is read; an index that cannot be read, or nothing that shows [scope], is said as empty.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun TimelinePort.pinPhotosOf(scope: TimelineScope, most: Int): Flow<PinPhotos> = flow {
  val empty = PinPhotos(scope, 0, emptyList(), emptyList())
  val source = open(scope) ?: return@flow emit(empty)
  try {
    source.state.transformLatest { state ->
      when (state) {
        TimelineState.Loading -> Unit
        is TimelineState.Failed -> emit(empty)
        is TimelineState.Ready -> {
          val snapshot = state.snapshot
          val rows = (0 until minOf(snapshot.size, most)).map { snapshot.key(it) }
          emit(PinPhotos(scope, snapshot.size, rows, if (rows.isEmpty()) emptyList() else source.details(rows)))
        }
      }
    }.distinctUntilChanged().collect { emit(it) }
  } finally {
    source.close()
  }
}
