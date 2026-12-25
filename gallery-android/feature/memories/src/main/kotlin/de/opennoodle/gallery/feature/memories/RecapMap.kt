package de.opennoodle.gallery.feature.memories

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import de.opennoodle.gallery.core.api.RecapPlace
import org.json.JSONArray
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** Where the places of a recap lie in a box of [size]: Mercator, fitted around them, and never closer than about a country. */
internal class RecapMap(places: List<RecapPlace>, private val size: Size, padding: Float) {
  /** Places on both sides of the date line are drawn on one side of it. */
  val isPacific = places.isNotEmpty() && places.maxOf { it.longitude } - places.minOf { it.longitude } > 180 && places.all { abs(it.longitude) > 90 }
  private val scale: Double
  private val middleX: Double
  private val middleY: Double

  init {
    val xs = places.map { x(it.longitude) }.ifEmpty { listOf(.5) }
    val ys = places.map { y(it.latitude) }.ifEmpty { listOf(.5) }
    scale = min(max(size.width - 2 * padding, 1f) / max(xs.max() - xs.min(), CLOSEST), max(size.height - 2 * padding, 1f) / max(ys.max() - ys.min(), CLOSEST))
    middleX = (xs.min() + xs.max()) / 2
    middleY = (ys.min() + ys.max()) / 2
  }

  private fun x(longitude: Double) = (if (isPacific && longitude < 0) longitude + 360 else longitude) / 360 + .5
  private fun y(latitude: Double) = .5 - ln(tan(PI / 4 + latitude.coerceIn(-60.0, 80.0) * PI / 360)) / (2 * PI)

  fun point(latitude: Double, longitude: Double) =
    Offset(((x(longitude) - middleX) * scale + size.width / 2).toFloat(), ((y(latitude) - middleY) * scale + size.height / 2).toFloat())

  fun point(place: RecapPlace) = point(place.latitude, place.longitude)

  /** The coasts. Each ring is longitude, latitude, longitude, latitude, and so on. */
  fun land(rings: List<DoubleArray>) = Path().apply {
    for (ring in rings) {
      // A coast across the edge of the map would draw a line through all of it.
      val crosses = isPacific && (0 until ring.size - 1 step 2).any { ring[it] < 0 && ring[it] > -30 }
      for (k in 0 until ring.size - 1 step 2) {
        val at = point(ring[k + 1], if (crosses && ring[k] < 0) ring[k] - 360 else ring[k])
        if (k == 0) moveTo(at.x, at.y) else lineTo(at.x, at.y)
      }
      close()
    }
  }

  companion object {
    private const val CLOSEST = .03

    /**
     * Whether a place is named on the left of its dot: away from the line home, unless the name would not fit there. All in dp, a letter being
     * about eight wide.
     */
    fun isNamedOnLeft(name: String, x: Float, homeX: Float?, width: Float): Boolean {
      val room = 12 + name.length * 8
      val fitsRight = x + room <= width
      return x >= room && (!fitsRight || homeX != null && x < homeX)
    }

    /** A line that bows upwards, so there and back again do not cover each other. */
    fun way(from: Offset, to: Offset) = Path().apply {
      moveTo(from.x, from.y)
      quadraticTo((from.x + to.x) / 2, (from.y + to.y) / 2 - hypot(to.x - from.x, to.y - from.y) * .18f, to.x, to.y)
    }

    /** Reads a file: not on the main thread. */
    fun coasts(context: Context): List<DoubleArray> {
      val rings = JSONArray(context.assets.open("recap/land.json").use { it.readBytes().decodeToString() })
      return List(rings.length()) { k -> rings.getJSONArray(k).let { ring -> DoubleArray(ring.length()) { ring.getDouble(it) } } }
    }
  }
}
