package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.Serializable

/** A city of the viewer's own photos. [photos] counts what its page shows, which are also those of partners and spaces. */
class Place(
  val city: String,
  val photos: Int,
  /** The newest of the viewer's own. */
  val cover: AssetDetails,
  /** Where the cover was taken, when that is known. */
  val at: GeoPoint?,
  /** The country of the city, as the photos say it; null where none does. List search finds a city by it. */
  val country: String? = null,
)

/** Which photos a map shows. Photos of spaces in the viewer's timeline always are among them (`viewer_visibility.dart`). */
@Serializable
data class MapFilter(
  val onlyFavorites: Boolean = false,
  val archived: Boolean = false,
  /** Those of partners who are in the viewer's timeline. */
  val partners: Boolean = false,
  /** Not older than so many days, 0 for any. Means nothing beside [from] or [to]. */
  val days: Int = 0,
  /** Instants, in epoch milliseconds. Both belong to it. */
  val from: Long? = null,
  val to: Long? = null,
) {
  val isRange: Boolean get() = from != null || to != null

  /** The oldest instant that shows, at [now]. */
  fun since(now: Long): Long? = if (isRange) from else if (days > 0) now - days * DAY else null

  /** The newest. */
  val until: Long? get() = to

  private companion object {
    const val DAY = 24L * 60 * 60 * 1000
  }
}

/** What the user chose for maps. A theme of its own: the map is as dark as the device unless somebody says otherwise. */
@Serializable
data class MapSettings(val theme: ThemeChoice = ThemeChoice.System, val filter: MapFilter = MapFilter())

/** Every photo a map shows that knows where it was taken, the newest first, as parallel arrays: never changed once published. */
class MapMarkers(
  val size: Int,
  private val rows: LongArray,
  private val latitudes: DoubleArray,
  private val longitudes: DoubleArray,
  private val own: BooleanArray,
  private val cities: Array<String?>? = null,
  private val countries: Array<String?>? = null,
) {
  fun row(at: Int) = RowKey(0, rows[at])
  fun latitude(at: Int) = latitudes[at]
  fun longitude(at: Int) = longitudes[at]
  fun point(at: Int) = GeoPoint(latitudes[at], longitudes[at])

  /** The viewer's own photo. */
  fun isOwn(at: Int) = own[at]

  /** Where it was taken, as the server names it; null where it named nothing. */
  fun city(at: Int): String? = cities?.get(at)
  fun country(at: Int): String? = countries?.get(at)

  /** Those [keep] says, in the same order. */
  fun only(keep: (Int) -> Boolean): MapMarkers {
    val kept = (0 until size).filter(keep).toIntArray()
    return MapMarkers(
      kept.size, LongArray(kept.size) { rows[kept[it]] }, DoubleArray(kept.size) { latitudes[kept[it]] }, DoubleArray(kept.size) { longitudes[kept[it]] },
      BooleanArray(kept.size) { own[kept[it]] }, cities?.let { all -> Array(kept.size) { all[kept[it]] } }, countries?.let { all -> Array(kept.size) { all[kept[it]] } },
    )
  }

  companion object {
    val None = MapMarkers(0, LongArray(0), DoubleArray(0), DoubleArray(0), BooleanArray(0))
  }
}

/** Where photos were taken, as far as it was synced: all of it is here without the server. */
interface PlacesCollection {
  /** By name. Opened again it begins with what it was last. */
  val list: Flow<List<Place>>

  /** All of them, however many, and anew when one changes. What [MapFilter.days] means is decided when it is read. */
  fun markers(filter: MapFilter): Flow<MapMarkers>

  /** For the pictures of markers. Never a locked photo. */
  suspend fun details(rows: Collection<RowKey>): List<AssetDetails>

  /** Where [asset] was taken. Null where nobody knows. */
  suspend fun locationOf(asset: RemoteId): GeoPoint?
}

/** Nothing was taken anywhere. */
object NoPlaces : PlacesCollection {
  override val list: Flow<List<Place>> = flowOf(emptyList())
  override fun markers(filter: MapFilter): Flow<MapMarkers> = flowOf(MapMarkers.None)
  override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = emptyList()
  override suspend fun locationOf(asset: RemoteId): GeoPoint? = null
}
