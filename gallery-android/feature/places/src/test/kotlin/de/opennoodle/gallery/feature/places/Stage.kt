package de.opennoodle.gallery.feature.places

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.Image
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DarkMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AddResult
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumDetails
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.HidePreview
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.MapMarkers
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.PendingUpload
import de.opennoodle.gallery.core.api.PeopleCollection
import de.opennoodle.gallery.core.api.Place
import de.opennoodle.gallery.core.api.PlacesCollection
import de.opennoodle.gallery.core.api.RemovableSpace
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceAlbums
import de.opennoodle.gallery.core.api.SpaceRemoval
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.map.Ground
import de.opennoodle.gallery.ui.map.MapContent
import de.opennoodle.gallery.ui.map.MapEngine
import de.opennoodle.gallery.ui.map.MapListener
import de.opennoodle.gallery.ui.map.MapLook
import de.opennoodle.gallery.ui.map.MapPosition
import de.opennoodle.gallery.ui.map.MapState
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.timeline.LocalGridInSheet
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import java.util.UUID

val Phone = DpSize(412.dp, 915.dp)
val PhoneLying = DpSize(915.dp, 412.dp)
val Tablet = DpSize(1280.dp, 800.dp)

/** A window, as a person may have set it up. */
@Composable
fun Window(size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", content: @Composable () -> Unit) {
  DeviceConfigurationOverride(
    DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then DeviceConfigurationOverride.DarkMode(dark) then
      DeviceConfigurationOverride.Locales(LocaleList(language)) then
      DeviceConfigurationOverride.LayoutDirection(if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr),
  ) {
    ProvideStrings(rememberStringsLoader()) {
      CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy.Reduced, LocalHaptics provides Haptics(LocalView.current)) {
        GalleryTheme { Box(Modifier.testTag("window")) { content() } }
      }
    }
  }
}

fun id(name: String): RemoteId = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!

fun details(row: Long, name: String = "photo $row") = AssetDetails(
  AssetRef(RowKey(0, row), id(name)), id("me"), AssetKind.Image, "$name.jpg", 0, 0, 4000, 3000, null, isFavorite = false, isEdited = false, motionVideo = null, isMotion = false,
  isAnimated = false, visibility = AssetVisibility.Timeline, deletedAt = null, uploadedAt = 0, stack = null, library = null, thumbHash = null, deviceVersion = null, orientation = 0,
)

fun place(city: String, photos: Int = 12, at: GeoPoint? = GeoPoint(52.5, 13.4), row: Long = city.hashCode().toLong(), country: String? = null) =
  Place(city, photos, details(row, city), at, country)

/** The newest is today, three a day; the rows count up from the one after [first]. */
fun snapshot(size: Int, first: Long = 0) = IndexSnapshot(
  1, size, null, LongArray(size) { first + size - it }, IntArray(size) { 20_000 - it / 3 * 9 }, IntArray(size) { 0xFF000000.toInt() or (it * 7919 and 0xFFFFFF) }, IntArray(size) { 32 },
  IntArray((size + 2) / 3) { it * 3 },
)

fun shown(size: Int, scope: TimelineScope = TimelineScope.Place("Berlin"), first: Long = 0): PhotosState =
  PhotosState.Shown(ShownPhotos(scope, snapshot(size, first), FakeTimelines.Source(scope)))

fun markers(vararg points: GeoPoint) = MapMarkers(
  points.size, LongArray(points.size) { it + 1L }, DoubleArray(points.size) { points[it].latitude }, DoubleArray(points.size) { points[it].longitude }, BooleanArray(points.size) { true },
)

/** Where, and what the server names it: city and country. */
fun named(vararg photos: Triple<GeoPoint, String?, String?>) = MapMarkers(
  photos.size, LongArray(photos.size) { it + 1L }, DoubleArray(photos.size) { photos[it].first.latitude }, DoubleArray(photos.size) { photos[it].first.longitude },
  BooleanArray(photos.size) { true }, Array(photos.size) { photos[it].second }, Array(photos.size) { photos[it].third },
)

val pictures = PlacePictures { of, side ->
  Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF000000.toInt() or (of.ref.row.low.toInt() * 40503 and 0xFFFFFF)) }
}

/** Squares in place of the timeline's grid. Null [onOpen]: there is no viewer. */
class PlainPhotos(private val onOpen: OpenPhoto? = null) : PhotosHost {
  override var selection: Selection? = null

  var isInSheet = false
    private set

  @Composable
  override fun Photos(photos: ShownPhotos, grouping: OverviewState, bottom: Dp, modifier: Modifier) {
    isInSheet = LocalGridInSheet.current
    LazyVerticalGrid(
      GridCells.Adaptive(96.dp), modifier.fillMaxSize().testTag("photos"), contentPadding = PaddingValues(bottom = bottom), horizontalArrangement = Arrangement.spacedBy(2.5.dp),
      verticalArrangement = Arrangement.spacedBy(2.5.dp),
    ) {
      items(photos.snapshot.size) { i ->
        val photo = details(photos.snapshot.key(i).low)
        val open = if (onOpen != null) Modifier.clickable { onOpen.open(photo.ref, photos.scope) } else Modifier
        Box(Modifier.aspectRatio(1f).clip(MaterialTheme.shapes.small).testTag("photo").then(open)) { Photo(photo, photos.snapshot.colors[i], pictures, Modifier.fillMaxSize()) }
      }
    }
  }
}

/** A map of one color, with its markers in a row that can be tapped. A tap beside them is Greenwich. */
class FakeEngine(private val bounds: GeoBounds = GeoBounds(40.0, 0.0, 60.0, 20.0), private val zoom: Double = 5.0, private val isMissing: Boolean = false) : MapEngine {
  var look: MapLook? = null
  var content = MapContent()
  var room = PaddingValues()
  var isActive = true
  var state: MapState? = null
  var listener: MapListener? = null
  val pictured = ArrayList<Pair<MapLook, MapPosition>>()
  var picture: ImageBitmap? = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFB7D3C6.toInt()) }.asImageBitmap()

  @Composable
  override fun Map(state: MapState, look: MapLook, content: MapContent, listener: MapListener, modifier: Modifier, room: PaddingValues, isActive: Boolean) {
    this.look = look
    this.content = content
    this.room = room
    this.isActive = isActive
    this.state = state
    this.listener = listener
    SideEffect { if (state.visible == null) state.settle(state.position ?: MapPosition(GeoPoint(50.0, 10.0), zoom), bounds, if (isMissing) Ground.Missing else Ground.Shown) }
    Box(modifier.background(Color(look.ground)).clickable { listener.onTap(GeoPoint(51.4779, 0.0)) }) {
      content.markers.forEachIndexed { i, marker ->
        Image(
          marker.picture.asImageBitmap(), null,
          Modifier.align(BiasAlignment((marker.at.longitude / 10 - 1).toFloat().coerceIn(-1f, 1f), (-(marker.at.latitude - 50) / 10).toFloat().coerceIn(-1f, 1f))).size(68.dp).testTag("marker:$i")
            .clickable { listener.onMarker(marker.id) },
        )
      }
      content.pin?.let { Box(Modifier.align(BiasAlignment(0f, 0f)).size(24.dp).background(Color.Red).testTag("pin")) }
      content.here?.let { Box(Modifier.align(BiasAlignment(0f, .2f)).size(16.dp).background(Color.Blue).testTag("here")) }
      Box(Modifier.fillMaxSize())
    }
  }

  override suspend fun picture(look: MapLook, position: MapPosition, width: Int, height: Int, density: Float): ImageBitmap? {
    pictured += look to position
    return picture
  }

  override suspend fun clear() = Unit
}

class FakeWhereabouts(override var isOn: Boolean = true, override var isAllowed: Boolean = true, var at: GeoPoint? = GeoPoint(47.0, 8.0)) : Whereabouts {
  override suspend fun now(): GeoPoint? = at
}

class FakePlaces : PlacesCollection {
  override val list = MutableStateFlow<List<Place>>(emptyList())
  val marked = MutableStateFlow<MapMarkers?>(null)
  val filters = ArrayList<MapFilter>()
  val known = HashMap<RemoteId, GeoPoint>()
  override fun markers(filter: MapFilter): Flow<MapMarkers> {
    filters += filter
    return marked.filterNotNull()
  }

  override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = rows.map { details(it.low) }
  override suspend fun locationOf(asset: RemoteId): GeoPoint? = known[asset]
}

class FakeSettings : AppSettingsPort {
  override val state = MutableStateFlow(AppSettings())
  override fun change(edit: (AppSettings) -> AppSettings) {
    state.value = edit(state.value)
  }
}

class FakeMutations : AssetMutationsPort {
  val asked = ArrayList<Mutation>()
  var answer: CompletableDeferred<MutationResult>? = null
  override fun start(mutation: Mutation): Deferred<MutationResult> {
    asked += mutation
    return answer ?: CompletableDeferred(MutationResult(mutation.assets))
  }

  override suspend fun setProfilePicture(png: ByteArray): AppError? = error("")
}

class FakeCollections(override val places: FakePlaces = FakePlaces()) : CollectionsPort {
  override val people: PeopleCollection get() = error("")
  override val spaces: Flow<List<Space>> = emptyFlow()
  override fun start(change: CollectionChange): Deferred<CollectionResult> = error("")
  override val albums: Flow<List<Album>> = emptyFlow()
  override val partners: Flow<Partners> = emptyFlow()
  override val lists: CollectionLists get() = error("")
  override fun album(id: RemoteId): Flow<AlbumDetails?> = emptyFlow()
  override suspend fun rowsOf(album: RemoteId): Set<RowKey> = error("")
  override suspend fun albumsWith(asset: RemoteId): List<Album> = error("")
  override fun space(id: RemoteId): Flow<Space?> = flowOf(null)
  override fun spaceAlbums(space: RemoteId): Flow<SpaceAlbums> = emptyFlow()
  override suspend fun removableSpaces(assets: Collection<RemoteId>): List<RemovableSpace> = error("")
  override suspend fun spaceOf(asset: RemoteId): RemoteId? = error("")
  override fun add(target: CollectionTarget, photos: List<AssetRef>): Deferred<AddResult> = error("")
  override suspend fun addToSpace(space: RemoteId, assets: List<RemoteId>): MutationResult = error("")
  override suspend fun removeFromSpace(space: RemoteId, assets: List<RemoteId>): SpaceRemoval = error("")
  override suspend fun hidePreview(space: RemoteId, album: RemoteId?): HidePreview? = error("")
  override fun pendingUploads(target: CollectionTarget): Flow<List<PendingUpload>> = emptyFlow()
}

class FakeTimelines : TimelinePort {
  class Source(override val scope: TimelineScope) : TimelineSource {
    override val capabilities = emptySet<TimelineCapability>()
    override val state = MutableStateFlow<TimelineState>(TimelineState.Loading)
    override val changes: Flow<RowChange> = emptyFlow()
    var isClosed = false
    var refreshes = 0
    var photos: List<AssetDetails> = emptyList()
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = photos.filter { it.ref.row in rows }
    override fun refresh() {
      refreshes++
    }
    override fun close() {
      isClosed = true
    }
  }

  val opened = ArrayList<Source>()
  override fun open(scope: TimelineScope) = Source(scope).also { opened += it }
  override suspend fun rowOf(asset: RemoteId): RowKey? = null
}
