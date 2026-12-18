package de.opennoodle.gallery.ui.map

import android.graphics.Bitmap
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint

/** [zoom] 0 is the whole world, and one more is twice as large. */
@Immutable
data class MapPosition(val at: GeoPoint, val zoom: Double)

/**
 * What a map is drawn from: the server's [style], an address. Null where there is none, then it is the plain [ground], which also lies
 * below what has not arrived.
 */
@Immutable
data class MapLook(val style: String?, val isDark: Boolean, val ground: Int)

/** Another [id] is another picture. */
@Immutable
class MapMarker(val id: String, val at: GeoPoint, val picture: Bitmap)

@Immutable
class MapContent(val markers: List<MapMarker> = emptyList(), val pin: GeoPoint? = null, val here: GeoPoint? = null)

/** Whether the map itself can be drawn. What lies on it is in every case. */
enum class Ground { Loading, Shown, Missing }

@Stable
interface MapListener {
  fun onMarker(id: String) = Unit
  fun onTap(at: GeoPoint) = Unit
}

/** Where a map is, and where it is to go. Only a map that rests says where it is. */
@Stable
class MapState(position: MapPosition? = null) {
  var position: MapPosition? by mutableStateOf(position)
    internal set

  /** What of the world can be seen beside what lies over the map. */
  var visible: GeoBounds? by mutableStateOf(null)
    internal set
  var ground: Ground by mutableStateOf(Ground.Loading)
    internal set

  /** Who made what is shown. */
  var credits: List<Credit> by mutableStateOf(emptyList())
    internal set

  internal var wanted: Move? by mutableStateOf(null)

  fun moveTo(position: MapPosition) {
    wanted = Move.To(position)
  }

  /** As near as all of [bounds] can be seen, and no nearer than [nearest]. */
  fun fit(bounds: GeoBounds, nearest: Double = NEAR) {
    wanted = Move.Fit(bounds, nearest)
  }

  /**
   * Nearer to photos clustered within [bounds], centred on [at]: as near as all of them can be seen, and always a step nearer than now
   * (up to [DEEPEST]), so that a tap is never lost on photos that lie close together.
   */
  fun closer(at: GeoPoint, bounds: GeoBounds) {
    val now = position ?: return
    wanted = Move.Closer(at, bounds, closerZoom(now.zoom, null))
  }

  fun zoomBy(steps: Double) {
    val now = position ?: return
    wanted = Move.To(MapPosition(now.at, (now.zoom + steps).coerceIn(0.0, DEEPEST)))
  }

  /** For a map that is not the engine's, as in a test. */
  fun settle(position: MapPosition, visible: GeoBounds, ground: Ground = Ground.Shown) {
    this.position = position
    this.visible = visible
    this.ground = ground
  }

  internal sealed interface Move {
    data class To(val position: MapPosition) : Move
    data class Fit(val bounds: GeoBounds, val nearest: Double) : Move
    /** At [at], as near as [bounds] can be seen, and no farther than [least]. */
    data class Closer(val at: GeoPoint, val bounds: GeoBounds, val least: Double) : Move
  }

  companion object {
    /** Where a street fills the screen. */
    const val NEAR = 16.0
    const val DEEPEST = 20.0

    /** A step nearer than [now], or as near as [fit] if that is nearer still; never past [DEEPEST]. */
    fun closerZoom(now: Double, fit: Double?): Double = maxOf(now + 1, fit ?: now).coerceAtMost(DEEPEST)

    val saver = Saver<MapState, List<Double>>(
      save = { state -> state.position?.let { listOf(it.at.latitude, it.at.longitude, it.zoom) } ?: emptyList() },
      restore = { MapState(if (it.size == 3) MapPosition(GeoPoint(it[0], it[1]), it[2]) else null) },
    )
  }
}

@Composable
fun rememberMapState(start: MapPosition? = null): MapState = rememberSaveable(saver = MapState.saver) { MapState(start) }

/** What draws maps. Screens know nothing else of it, so that it can be another one. */
@Stable
interface MapEngine {
  /** [room] is what lies over the map, where nothing is to be shown. A map that is not [isActive] shows and loads nothing new. */
  @Composable
  fun Map(state: MapState, look: MapLook, content: MapContent, listener: MapListener, modifier: Modifier, room: PaddingValues, isActive: Boolean)

  /** A part of the map as a picture of [width] times [height] dp. Null where it cannot be had now. */
  suspend fun picture(look: MapLook, position: MapPosition, width: Int, height: Int, density: Float): ImageBitmap?

  /** Forgets what was kept of the places somebody looked at. */
  suspend fun clear()
}
