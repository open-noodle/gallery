package de.opennoodle.gallery.feature.places

import androidx.compose.foundation.Image
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import de.opennoodle.gallery.ui.design.components.QuietButton
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.Place
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.map.MapEngine
import de.opennoodle.gallery.ui.map.MapMarker
import de.opennoodle.gallery.ui.map.MapPosition
import de.opennoodle.gallery.ui.map.MarkerIndex
import de.opennoodle.gallery.ui.map.MarkerPictures
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.tan

// Places as a widget of the Collections page (#1425; iOS `PlacesMapWidget`, owner's design of 2026-12-15). Small: the Map page's
// photo clusters (by its options) on a still map framed around all the photos; a tap opens the Map page. Large and extra large: a
// grid of the places' photo cards, the most recent first, scrolling sideways; a tap on a card opens its place's photos.

/** Every photo with a place, by the Map page's options: what the map of the widget shows. Reads nothing while nobody collects it. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlacesGlance(scope: CoroutineScope, private val collections: CollectionsPort, settings: AppSettingsPort, worker: CoroutineDispatcher = Dispatchers.Default) {
  val index: StateFlow<MarkerIndex?> = settings.state.map { it.map.filter }.distinctUntilChanged()
    .flatMapLatest { collections.places.markers(it) }.conflate().map(::MarkerIndex).flowOn(worker)
    .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

  suspend fun details(rows: List<de.opennoodle.gallery.core.model.RowKey>) = collections.places.details(rows)
}

/** Where a still map [width] × [height] dp stands to show all of [bounds] with [edge] around them (web Mercator, 256 dp tiles). */
@Immutable
data class Framing(val position: MapPosition, val width: Int, val height: Int) {
  /** Where [point] lies on the still map, in dp from its top start. */
  fun place(point: GeoPoint): Pair<Float, Float> {
    val scale = 256.0 * Math.pow(2.0, position.zoom)
    val x = (worldX(point.longitude) - worldX(position.at.longitude)) * scale + width / 2.0
    val y = (worldY(point.latitude) - worldY(position.at.latitude)) * scale + height / 2.0
    return x.toFloat() to y.toFloat()
  }

  companion object {
    /** Nearer than a street never: one photo, or photos at one spot, show the town around them. */
    private const val NEAREST = 12.0

    fun of(bounds: GeoBounds, width: Int, height: Int, edge: Int): Framing {
      val east = if (bounds.crossesDateLine) bounds.east + 360 else bounds.east
      val dx = (worldX(east) - worldX(bounds.west)).coerceAtLeast(1e-9)
      val dy = (worldY(bounds.south) - worldY(bounds.north)).coerceAtLeast(1e-9)
      val zoom = minOf(log2((width - 2.0 * edge).coerceAtLeast(1.0) / 256 / dx), log2((height - 2.0 * edge).coerceAtLeast(1.0) / 256 / dy), NEAREST).coerceAtLeast(0.0)
      val cx = (worldX(bounds.west) + worldX(east)) / 2
      val cy = (worldY(bounds.north) + worldY(bounds.south)) / 2
      return Framing(MapPosition(GeoPoint(latitude(cy), longitude(cx)), zoom), width, height)
    }

    private fun worldX(longitude: Double) = (longitude + 180) / 360
    private fun worldY(latitude: Double): Double {
      val s = Math.toRadians(latitude.coerceIn(-85.0, 85.0))
      return (1 - ln(tan(s) + 1 / Math.cos(s)) / PI) / 2
    }
    private fun longitude(x: Double) = x * 360 - 180
    private fun latitude(y: Double) = Math.toDegrees(Math.atan(Math.sinh(PI * (1 - 2 * y))))
  }
}

/**
 * The still map of all the photos with the Map page's clusters on it, [index] framed in the place it is given. One button for
 * TalkBack, saying how many photos it shows; a tap opens the Map page ([onMap]).
 */
@Composable
fun PlacesMap(index: MarkerIndex?, server: MapServer, engine: MapEngine, pictures: PlacePictures, details: suspend (List<de.opennoodle.gallery.core.model.RowKey>) -> List<de.opennoodle.gallery.core.api.AssetDetails>, onMap: () -> Unit, modifier: Modifier = Modifier) {
  val look = server.look(isSystemInDarkTheme())
  val density = LocalDensity.current
  var size by remember { mutableStateOf(IntSize.Zero) }
  val bounds = index?.bounds
  val framing = remember(bounds, size) {
    if (bounds == null || size == IntSize.Zero) null else Framing.of(bounds, (size.width / density.density).toInt(), (size.height / density.density).toInt(), 28)
  }
  val picture by produceState<ImageBitmap?>(null, framing, look, server.isOnline) {
    value = framing?.let { engine.picture(look, it.position, it.width, it.height, density.density) } ?: value
  }
  val colors = MaterialTheme.colorScheme
  val locale = LocalStrings.current.locale.locale
  val board = remember(pictures, details, density, locale) {
    MarkerBoard(MarkerPictures(density.density, locale, MarkerPictures.Colors(0xFFFFFFFF.toInt(), colors.primary.toArgb(), colors.onPrimary.toArgb())), pictures, details)
  }
  val markers by produceState(emptyList<MapMarker>(), index, framing) {
    val i = index ?: return@produceState
    val f = framing ?: return@produceState
    val b = i.bounds ?: return@produceState
    board.markers(i, i.clusters(b, f.position.zoom)).collect { value = it }
  }
  val count = index?.markers?.size ?: 0
  val said = "${tr(S.map)}, ${tr(S.map_assets_in_bounds, "count" to count)}"
  val source = remember { MutableInteractionSource() }
  val shape = MaterialTheme.shapes.large
  Box(
    modifier.fillMaxSize().testTag("places-widget-map").pressed(source, Press.Card).focusRing(source, shape).clip(shape).background(Color(look.ground))
      .clickable(source, null, role = Role.Button, onClick = onMap).onSizeChanged { size = it }
      .clearAndSetSemantics {
        contentDescription = said
        role = Role.Button
      },
  ) {
    picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    val f = framing
    if (f != null) for (marker in markers) {
      val (x, y) = f.place(marker.at)
      val side = marker.picture.width / density.density
      Image(
        marker.picture.asImageBitmap(), null,
        Modifier.offset { IntOffset(((x - side / 2) * density.density).toInt(), ((y - side / 2) * density.density).toInt()) }.size(side.dp),
      )
    }
  }
}

/** Places at the small size: the clustered map under the shelf's heading. */
@Composable
fun PlacesMapWidget(state: PlacesState, index: MarkerIndex?, engine: MapEngine, pictures: PlacePictures, glance: PlacesGlance, onPlaces: () -> Unit, onMap: () -> Unit) {
  // Nothing where the shelf draws nothing.
  if (state.places.isNullOrEmpty() && state.home == null) return
  Column(Modifier.fillMaxSize().testTag("places-widget")) {
    PlacesHeading(state, onPlaces, onMap)
    PlacesMap(index, state.server, engine, pictures, glance::details, onMap, Modifier.weight(1f))
  }
}

/**
 * Places at the large and extra large sizes (owner, 2026-12-15, second design): no map, a grid of the places' photo cards, the most
 * recent first ([PlacesGrid.recentFirst]), [rows] rows (null: as many as fill the widget), scrolling sideways as the Albums and
 * Memories shelves do and ending with a card that opens the Places page ([onPlaces]). A card opens its place's photos ([onPlace]).
 */
@Composable
fun PlacesGridWidget(state: PlacesState, pictures: PlacePictures, rows: Int?, onPlaces: () -> Unit, onMap: () -> Unit, onPlace: (String) -> Unit) {
  if (state.places.isNullOrEmpty() && state.home == null) return
  val places = remember(state.places) { PlacesGrid.recentFirst(state.places.orEmpty()) }
  Column(Modifier.fillMaxSize().testTag("places-widget")) {
    PlacesHeading(state, onPlaces, onMap)
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
      val n = rows ?: PlacesGrid.rows(maxHeight.value.toDouble())
      val gap = PlacesGrid.GAP.dp
      val side = ((maxHeight - gap * (n - 1)) / n).coerceAtLeast(0.dp)
      // Sideways only: a vertical swipe is the page's.
      LazyHorizontalGrid(
        GridCells.Fixed(n), Modifier.fillMaxSize().testTag("places-grid"), horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(gap),
      ) {
        items(places, key = { it.city }) { place -> PlaceCard(place, pictures, Modifier.width(side)) { onPlace(place.city) } }
        item("all") { AllPlacesCard(Modifier.width(side), onPlaces) }
      }
    }
  }
}

/** The shelf's heading: "Places" (a tap opens the places), and its Map where the server has maps. */
@Composable
private fun PlacesHeading(state: PlacesState, onPlaces: () -> Unit, onMap: () -> Unit) {
  Row(Modifier.fillMaxWidth().padding(start = 6.dp, bottom = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(
      tr(S.places), Modifier.weight(1f).semantics { heading() }.clickable(role = Role.Button, onClick = onPlaces).testTag("places-widget-title"),
      style = MaterialTheme.typography.titleLarge,
    )
    if (!state.server.isOff) QuietButton(tr(S.map), "places-map", onClick = onMap)
  }
}

/** A place: its cover, and over it its name and how many photos; one button saying both. */
@Composable
private fun PlaceCard(place: Place, pictures: PlacePictures, modifier: Modifier, onOpen: () -> Unit) {
  val count = tr(S.items_count, "count" to place.photos)
  val source = remember { MutableInteractionSource() }
  val shape = MaterialTheme.shapes.medium
  Box(
    modifier.fillMaxHeight().testTag("place:${place.city}").pressed(source, Press.Card).focusRing(source, shape).clip(shape)
      .clickable(source, null, role = Role.Button, onClick = onOpen).clearAndSetSemantics {
        contentDescription = "${place.city}, $count"
        role = Role.Button
      },
  ) {
    Photo(place.cover, 0xFFE0E0E0.toInt(), pictures, Modifier.fillMaxSize())
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.45f to Color.Transparent, 1f to OnPhoto.scrim)))
    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 10.dp)) {
      Text(place.city, color = OnPhoto.content, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Text(java.text.NumberFormat.getIntegerInstance(LocalStrings.current.locale.locale).format(place.photos), color = OnPhoto.content.copy(alpha = .85f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1)
    }
  }
}

/** The grid's last card: every place, on the Places page. */
@Composable
private fun AllPlacesCard(modifier: Modifier, onPlaces: () -> Unit) {
  val label = tr(S.view_all)
  val source = remember { MutableInteractionSource() }
  val shape = MaterialTheme.shapes.medium
  Column(
    modifier.fillMaxHeight().testTag("places-all").pressed(source, Press.Card).focusRing(source, shape).clip(shape)
      .background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(source, null, role = Role.Button, onClick = onPlaces)
      .clearAndSetSemantics {
        contentDescription = label
        role = Role.Button
      },
    Arrangement.Center, Alignment.CenterHorizontally,
  ) {
    Icon(Icons.Forward, null, tint = MaterialTheme.colorScheme.primary)
    Text(label, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
  }
}

/** How Places fills its larger sizes, and in which order. */
object PlacesGrid {
  /** Between cards, both ways. */
  const val GAP = 10.0

  /** A card's height that extra large fills its rows toward. */
  const val CARD = 150.0

  /** Large: two rows. */
  const val LARGE_ROWS = 2

  /** Extra large: as many rows of about [CARD] as fill [height], two at least. */
  fun rows(height: Double): Int = maxOf(LARGE_ROWS, Math.round((height + GAP) / (CARD + GAP)).toInt())

  /** The most recent first: by the newest photo taken there (the cover, the newest of the viewer's own), then by name. */
  fun recentFirst(places: List<Place>): List<Place> = places.sortedWith(compareByDescending<Place> { it.cover.createdAt }.thenBy { it.city })
}
