package de.opennoodle.gallery.feature.places

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.map.MapEngine
import de.opennoodle.gallery.ui.map.MapPosition

/**
 * A picture of the map around [home], which opens the map. A still picture and not a map: it scrolls with what is around it. Without
 * tiles it is a plain ground, and so it is until it [mayDraw]: a map that is made holds up what moves.
 */
@Composable
fun MapCard(
  home: GeoPoint?, server: MapServer, engine: MapEngine, label: String, onOpen: () -> Unit, modifier: Modifier = Modifier, height: Dp = 180.dp, zoom: Double = CARD_ZOOM,
  mayDraw: Boolean = true,
) {
  val look = server.look(isSystemInDarkTheme())
  val density = LocalDensity.current.density
  var size by remember { mutableStateOf(IntSize.Zero) }
  // Offline it may be in the cache: then it comes, and otherwise again when the server does.
  val picture by produceState<ImageBitmap?>(null, home, look, size, server.isOnline, mayDraw) {
    if (!mayDraw) return@produceState
    value = if (home == null || size == IntSize.Zero) null else engine.picture(look, MapPosition(home, zoom), (size.width / density).toInt(), (size.height / density).toInt(), density) ?: value
  }
  val source = remember { MutableInteractionSource() }
  val shape = MaterialTheme.shapes.large
  Box(
    modifier.fillMaxWidth().height(height).testTag("map-card").pressed(source, Press.Card).focusRing(source, shape).clip(shape).background(Color(look.ground))
      .clickable(source, null, role = Role.Button, onClick = onOpen).onSizeChanged { size = it },
  ) {
    picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    Box(Modifier.align(Alignment.Center).size(44.dp).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) {
      Icon(PlacesIcons.Map, null, tint = MaterialTheme.colorScheme.onPrimary)
    }
    Text(
      label, Modifier.align(Alignment.BottomStart).padding(12.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape).padding(horizontal = 14.dp, vertical = 7.dp),
      color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
    )
  }
}

/**
 * The Library's shelf of places: a map around the viewer's own photos, which opens the list, and the way to the map. Nothing
 * at all while no photo has a place, or where the server has no maps and there is no list either.
 */
@Composable
fun PlacesShelf(model: PlacesModel, engine: MapEngine, onPlaces: () -> Unit, onMap: () -> Unit, modifier: Modifier = Modifier) {
  val state by model.state.collectAsStateWithLifecycle()
  PlacesShelf(state, engine, onPlaces, onMap, modifier)
}

@Composable
fun PlacesShelf(state: PlacesState, engine: MapEngine, onPlaces: () -> Unit, onMap: () -> Unit, modifier: Modifier = Modifier) {
  val places = state.places.orEmpty()
  if (places.isEmpty() && state.home == null) return
  Column(modifier.fillMaxWidth().testTag("places-shelf"), Arrangement.spacedBy(4.dp)) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(tr(S.places), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
      if (!state.server.isOff) QuietButton(tr(S.map), "places-map", onClick = onMap)
    }
    MapCard(state.home, state.server, engine, tr(S.places_count, "count" to places.size), onPlaces, Modifier.padding(horizontal = 14.dp))
  }
}

private const val CARD_ZOOM = 8.0
