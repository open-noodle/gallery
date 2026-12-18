package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/** How many photos a list has, and its newest for a cover. [cover] is null for an empty one; [color] is its colour, 0 when not known. */
class ListSummary(val count: Int, val cover: AssetDetails?, val color: Int = 0) {
  val isEmpty: Boolean get() = count == 0

  override fun equals(other: Any?) = other is ListSummary && other.count == count && other.cover?.ref == cover?.ref &&
    other.cover?.contentVersion == cover?.contentVersion && other.color == color

  override fun hashCode() = count * 31 + (cover?.ref?.hashCode() ?: 0)

  companion object {
    val Empty = ListSummary(0, null)
  }
}

/**
 * Of one timeline, while somebody collects it: what the database says, so without the server too. Nothing while it is read; an
 * index that cannot be read is said as empty, the page says why. [TimelinePort] opens what is not shown yet as null: empty too.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun TimelinePort.summaryOf(scope: TimelineScope): Flow<ListSummary> = flow {
  val source = open(scope) ?: return@flow emit(ListSummary.Empty)
  try {
    source.state.transformLatest { state ->
      when (state) {
        TimelineState.Loading -> Unit
        is TimelineState.Failed -> emit(ListSummary.Empty)
        is TimelineState.Ready -> {
          val snapshot = state.snapshot
          if (snapshot.size == 0) emit(ListSummary.Empty)
          else emit(ListSummary(snapshot.size, source.details(listOf(snapshot.key(0))).firstOrNull(), snapshot.colors[0]))
        }
      }
    }.distinctUntilChanged().collect { emit(it) }
  } finally {
    source.close()
  }
}

/** What the Library page knows besides its slots. [isOnline]: the server answers. [trashDays]: null when the server has not said. */
data class LibraryFacts(val capabilities: Capabilities = Capabilities.Unknown, val isOnline: Boolean = false, val trashDays: Int? = null)

/**
 * The Library's own lists, the phone's albums and the pinned row. Each summary is read while somebody looks at it, and stays a few
 * seconds after, so that a page that comes back shows what it showed.
 */
class LibraryModel(
  private val scope: CoroutineScope,
  private val timelines: TimelinePort,
  private val settings: AppSettingsPort,
  facts: Flow<LibraryFacts>,
  /** The phone's albums with photos; null until they are known. */
  deviceAlbums: Flow<List<DeviceAlbum>?> = emptyFlow(),
  partners: Flow<Partners> = emptyFlow(),
  /** Who is signed in, for whose the pins are. */
  owner: Flow<String?> = flowOf(null),
) {
  private val ownerNow: StateFlow<String?> = owner.stateIn(scope, SharingStarted.Eagerly, null)

  val facts: StateFlow<LibraryFacts> = facts.stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), LibraryFacts())

  val pins: StateFlow<List<Route>> = combine(settings.state, ownerNow) { now, owner -> Pins.read(ownPins(now, owner)) }.distinctUntilChanged()
    .stateIn(scope, SharingStarted.Eagerly, Pins.read(ownPins(settings.state.value, ownerNow.value)))

  /** Those with photos, the camera first, then by name. */
  val deviceAlbums: StateFlow<List<DeviceAlbum>?> = deviceAlbums.map { albums ->
    albums?.filter { it.count > 0 }?.sortedWith(compareBy<DeviceAlbum>({ !it.isCamera }, { it.name?.lowercase() ?: "\uffff" }, { it.id.bucketId }))
  }.distinctUntilChanged().stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), null)

  val partners: StateFlow<Partners?> = partners.stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), null)

  private val summaries = HashMap<TimelineScope, StateFlow<ListSummary?>>()

  /** Main thread. */
  fun summary(of: TimelineScope): StateFlow<ListSummary?> =
    summaries.getOrPut(of) { timelines.summaryOf(of).stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), null) }

  fun summary(of: PhotoList) = summary(of.scope)

  fun pin(route: Route) = edit { Pins.add(it, route) }

  fun unpin(route: Route) = edit { Pins.remove(it, route) }

  fun move(route: Route, by: Int) = edit { Pins.move(it, route, by) }

  private fun edit(change: (List<Route>) -> List<Route>) {
    val owner = ownerNow.value
    settings.change { it.copy(libraryPins = Pins.write(change(Pins.read(ownPins(it, owner)))), libraryPinsOf = owner) }
  }

  /** What another account pinned is not shown, nor built on. */
  private fun ownPins(settings: AppSettings, owner: String?): List<String>? =
    settings.libraryPins.takeIf { settings.libraryPinsOf == null || settings.libraryPinsOf == owner }

  private companion object {
    const val KEPT_MS = 5_000L
  }
}
