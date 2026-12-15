package de.opennoodle.gallery.feature.places

import androidx.compose.foundation.Image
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
import androidx.compose.ui.draw.drawBehind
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
// photo clusters (by its options) on a still map framed around all the photos. Large and extra large: a short strip of that map, and
// under it the top places in the Places page's order, as many as fit. A tap on the map opens the Map page; on a place, its photos.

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
 * Places at the large and extra large sizes: a short strip of the clustered map, and under it the top places in the Places page's
 * order, as many as fit: each its cover, name and how many photos, a button that opens its photos ([onPlace]).
 */
@Composable
fun PlacesListWidget(
  state: PlacesState, index: MarkerIndex?, engine: MapEngine, pictures: PlacePictures, glance: PlacesGlance, onPlaces: () -> Unit, onMap: () -> Unit,
  onPlace: (String) -> Unit,
) {
  if (state.places.isNullOrEmpty() && state.home == null) return
  Column(Modifier.fillMaxSize().testTag("places-widget")) {
    PlacesHeading(state, onPlaces, onMap)
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
      val places = state.places.orEmpty()
      val fit = PlacesStrip.fit(maxHeight.value.toDouble(), ROW.value.toDouble(), places.size)
      Column(Modifier.fillMaxSize()) {
        PlacesMap(index, state.server, engine, pictures, glance::details, onMap, Modifier.fillMaxWidth().height(fit.strip.dp))
        if (fit.rows > 0) {
          Column(
            Modifier.padding(top = PlacesStrip.GAP.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer),
          ) {
            places.take(fit.rows).forEachIndexed { k, place -> PlaceRow(place, pictures, divided = k > 0) { onPlace(place.city) } }
          }
        }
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

@Composable
private fun PlaceRow(place: Place, pictures: PlacePictures, divided: Boolean, onOpen: () -> Unit) {
  val count = tr(S.items_count, "count" to place.photos)
  val line = MaterialTheme.colorScheme.outlineVariant
  Row(
    Modifier.testTag("place:${place.city}").fillMaxWidth().height(ROW).then(if (divided) Modifier.drawBehind { drawLine(line, Offset(64.dp.toPx(), 0f), Offset(size.width, 0f), 1.dp.toPx()) } else Modifier).clickable(role = Role.Button, onClick = onOpen).clearAndSetSemantics {
      contentDescription = "${place.city}, $count"
      role = Role.Button
    }.padding(horizontal = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Photo(place.cover, 0xFFE0E0E0.toInt(), pictures, Modifier.size(40.dp).clip(MaterialTheme.shapes.small))
    Text(place.city, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(count, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    Icon(Icons.Forward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** A place's row. */
private val ROW = 56.dp

/**
 * How Places shares its larger sizes (#1425; iOS `PlacesStrip`): the map a strip at the top, about a third of the height (84 at least,
 * so that a row of markers shows, and 180 at most), then as many whole rows of places as there is room for. The map takes the rest, so
 * that the last row ends at the bottom: what a row would not fill, and the rows there are no places for.
 */
object PlacesStrip {
  const val GAP = 8.0
  const val SHORTEST = 84.0
  const val TALLEST = 180.0

  data class Fit(val strip: Double, val rows: Int)

  fun fit(height: Double, row: Double, places: Int): Fit {
    if (height <= 0 || row <= 0) return Fit(maxOf(height, 0.0), 0)
    val target = minOf(maxOf(height * 0.3, SHORTEST), TALLEST)
    val room = Math.floor((height - target - GAP) / row).toInt()
    val rows = maxOf(0, minOf(room, places))
    if (rows == 0) return Fit(height, 0)
    return Fit(height - GAP - rows * row, rows)
  }
}
