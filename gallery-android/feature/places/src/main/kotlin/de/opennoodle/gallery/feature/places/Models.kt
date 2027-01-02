package de.opennoodle.gallery.feature.places

import androidx.compose.runtime.Immutable
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.MapMarkers
import de.opennoodle.gallery.core.api.MapSettings
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.Place
import de.opennoodle.gallery.core.api.ThemeChoice
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.search.mapPlacesMatching
import de.opennoodle.gallery.core.rest.search.markersIn
import de.opennoodle.gallery.ui.map.MapCluster
import de.opennoodle.gallery.ui.map.MapLook
import de.opennoodle.gallery.ui.map.MarkerIndex
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import java.text.Collator
import java.util.Locale

/** What the server says of maps. [isOff]: it has them turned off, which is not the same as not being known. */
@Immutable
data class MapServer(val light: String? = null, val dark: String? = null, val isOff: Boolean = false, val isOnline: Boolean = true) {
  fun look(isDark: Boolean): MapLook = MapLook((if (isDark) dark else light)?.takeIf { it.startsWith("https://") || it.startsWith("http://") }, isDark, if (isDark) DARK else LIGHT)

  companion object {
    private const val LIGHT = 0xFFE4E9EC.toInt()
    private const val DARK = 0xFF1B2025.toInt()
  }
}

/** Whether a map is dark: as the device is, unless it was said otherwise for maps alone (`map_theme_override.dart`). */
fun MapSettings.isDark(device: Boolean): Boolean = when (theme) {
  ThemeChoice.System -> device
  ThemeChoice.Light -> false
  ThemeChoice.Dark -> true
}

@Immutable
class PlacesState(
  /** By name, as the language has it. Null before they were read. */
  val places: List<Place>? = null,
  /** Where most of the viewer's own photos were taken. */
  val home: GeoPoint? = null,
  val server: MapServer = MapServer(),
)

/** The list of places, and the card of the map. Reads nothing while nobody collects [state]. */
class PlacesModel(scope: CoroutineScope, collections: CollectionsPort, server: Flow<MapServer>, worker: CoroutineDispatcher = Dispatchers.Default) {
  private val places: Flow<List<Place>?> = collections.places.list.map { list ->
    val names = Collator.getInstance().apply { strength = Collator.SECONDARY }
    list.sortedWith(compareBy(names) { it.city })
  }.flowOn(worker)
  private val home: Flow<GeoPoint?> = collections.places.markers(MapFilter()).conflate().map { MarkerIndex(it).home() }.flowOn(worker).distinctUntilChanged()

  val state: StateFlow<PlacesState> = combine(places.onStart { emit(null) }, home.onStart { emit(null) }, server, ::PlacesState)
    .stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), PlacesState())
}

/** Photos that are shown. Of an earlier [scope] while those of the next are read. */
@Immutable
class ShownPhotos(val scope: TimelineScope, val snapshot: IndexSnapshot)

sealed interface PhotosState {
  data object Loading : PhotosState
  /** [retry] reads them again, where there is a list to read again. */
  class Failed(val retry: (() -> Unit)? = null) : PhotosState
  data class Shown(val photos: ShownPhotos) : PhotosState
}

/** Opens [scope] for as long as it is collected. [onOpen] is told the timeline before its first photos. */
internal fun TimelinePort.photos(scope: TimelineScope, onOpen: (TimelineSource) -> Unit = {}): Flow<PhotosState> = flow {
  val source = open(scope) ?: return@flow emit(PhotosState.Failed())
  onOpen(source)
  source.use {
    source.state.collect { state ->
      emit(
        when (state) {
          TimelineState.Loading -> PhotosState.Loading
          is TimelineState.Failed -> PhotosState.Failed(source::refresh)
          is TimelineState.Ready -> PhotosState.Shown(ShownPhotos(scope, state.snapshot))
        },
      )
    }
  }
}

@Immutable
class PlaceState(val city: String, val photos: PhotosState = PhotosState.Loading, val at: GeoPoint? = null, val server: MapServer = MapServer())

/** One place: its photos, whoever took them. */
class PlaceModel(scope: CoroutineScope, collections: CollectionsPort, timelines: TimelinePort, server: Flow<MapServer>, city: String) {
  private val at = collections.places.list.map { list -> list.firstOrNull { it.city == city }?.at }.onStart { emit(null) }

  /** The timeline whose photos [state] has. */
  @Volatile private var source: TimelineSource? = null

  val state: StateFlow<PlaceState> = combine(timelines.photos(TimelineScope.Place(city)) { source = it }, at, server) { photos, at, server -> PlaceState(city, photos, at, server) }
    .stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), PlaceState(city))

  /** From the timeline itself, not the phone's list: a search shown on the page has rows of its own. */
  suspend fun details(rows: List<RowKey>): List<AssetDetails> = source?.details(rows).orEmpty()
}

@Immutable
class MapPageState(
  val settings: MapSettings = MapSettings(),
  val server: MapServer = MapServer(),
  /** Null before they were read. */
  val index: MarkerIndex? = null,
  val clusters: List<MapCluster> = emptyList(),
  val photos: PhotosState = PhotosState.Loading,
  /** The cities and countries the map's search found, which all of the above are of; null while nothing is typed. */
  val places: Set<String>? = null,
)

/**
 * The map of all photos. [shows] is told where it rests; what lies there is marked, and listed a moment later. While another page lies
 * over it ([cover]) nothing is read and nothing changes: an open viewer keeps the list it was opened from (`map.widget.dart`). Its
 * [search] narrows the photos to the places that match.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MapModel(
  scope: CoroutineScope,
  private val collections: CollectionsPort,
  private val timelines: TimelinePort,
  private val settings: AppSettingsPort,
  server: Flow<MapServer>,
  worker: CoroutineDispatcher = Dispatchers.Default,
) {
  private data class View(val bounds: GeoBounds, val zoom: Double)

  /** [all] the photos as read, and those of them at [places] by where they are. */
  private class Found(val all: MapMarkers, val places: Set<String>?, val index: MarkerIndex)

  private val view = MutableStateFlow<View?>(null)
  private val covered = MutableStateFlow(false)
  private data class Typed(val text: String, val locale: Locale)

  private val typed = MutableStateFlow(Typed("", Locale.ENGLISH))

  /** What [found] found last, which the list is read by. */
  private val places = MutableStateFlow<Set<String>?>(null)
  private val chosen: Flow<MapSettings> = settings.state.map { it.map }.distinctUntilChanged()
  private val filter: Flow<MapFilter> = chosen.map { it.filter }.distinctUntilChanged()

  private val found: Flow<Found> = flow {
    val read = filter.flatMapLatest { collections.places.markers(it) }.distinctUntilChanged { a, b -> a === b }
    var last: Found? = null
    combine(read, typed, ::Pair).conflate().collect { (all, typed) ->
      val places = mapPlacesMatching(all, typed.text, typed.locale)
      // Letters that name the same places change nothing.
      if (last?.all === all && last?.places == places) return@collect
      emit(Found(all, places, MarkerIndex(markersIn(all, places))).also { last = it })
    }
  }.flowOn(worker).onEach { places.value = it.places }

  private val marked: Flow<Pair<Found?, List<MapCluster>>> = combine(found, view, ::Pair).conflate()
    .map { (found, view) -> found to view?.let { found.index.clusters(it.bounds, it.zoom) }.orEmpty() }.flowOn(worker)

  private val photos: Flow<PhotosState> = combine(view.filterNotNull(), filter, places) { view, filter, places -> TimelineScope.Map(view.bounds, filter, places) }.distinctUntilChanged()
    .flatMapLatest { scope ->
      flow {
        // While it is moved from one place to the next, those between are not read.
        delay(REST_MS)
        emit(scope)
      }.flatMapLatest { timelines.photos(it) }
    }

  private val live: Flow<MapPageState> = combine(chosen, server, marked.onStart { emit(null to emptyList()) }, photos.onStart { emit(PhotosState.Loading) }) { chosen, server, (found, clusters), photos ->
    MapPageState(chosen, server, found?.index, clusters, photos, found?.places)
  }

  private var last = MapPageState()

  val state: StateFlow<MapPageState> = covered.flatMapLatest { if (it) emptyFlow() else live }.map { now ->
    // What is read anew replaces what was there when it has come, and not before.
    MapPageState(
      now.settings, now.server, now.index ?: last.index, if (now.index == null) last.clusters else now.clusters,
      if (now.photos == PhotosState.Loading && last.photos is PhotosState.Shown) last.photos else now.photos,
      if (now.index == null) last.places else now.places,
    ).also { last = it }
  }.stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), last)

  fun shows(bounds: GeoBounds, zoom: Double) {
    if (!covered.value) view.value = View(bounds, zoom)
  }

  /** What the map's search holds; null or blank: every photo. A country is found by its name in [locale] too. */
  fun search(text: String?, locale: Locale = Locale.ENGLISH) {
    typed.value = Typed(text.orEmpty(), locale)
  }

  /** Another page lies over this one. */
  fun cover(on: Boolean) {
    covered.value = on
  }

  fun choose(edit: (MapSettings) -> MapSettings) = settings.change { it.copy(map = edit(it.map)) }

  suspend fun details(rows: List<RowKey>): List<AssetDetails> = collections.places.details(rows)
}

/** Where photos were taken is changed (`edit_location.action.dart`). It goes on when the screen that began it is left. */
class LocationEdits(private val collections: CollectionsPort, private val mutations: AssetMutationsPort) {
  /** What is known of one photo; of several nothing is. */
  suspend fun known(assets: List<RemoteId>): GeoPoint? = assets.singleOrNull()?.let { collections.places.locationOf(it) }

  suspend fun save(assets: List<RemoteId>, at: GeoPoint): MutationResult = mutations.start(Mutation.SetLocation(assets, at.latitude, at.longitude)).await()
}

private const val KEPT_MS = 5_000L
private const val REST_MS = 200L
