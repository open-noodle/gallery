package de.opennoodle.gallery.feature.memories

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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

  /** The side of its dot a place is named on. */
  enum class Label { Left, Right }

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

    /**
     * On which side of its dot each place is named, the most important place first, or null where its name would cover another name, another of
     * these places or home. All in dp. The same rule as the web's `placeLabels`.
     */
    fun labels(places: List<Pair<String, Offset>>, home: Offset?, width: Float): List<Label?> {
      fun dot(at: Offset) = Rect(at.x - 6, at.y - 6, at.x + 6, at.y + 6)
      val names = mutableListOf<Rect>()
      return places.mapIndexed { k, (name, at) ->
        val taken = names + places.filterIndexed { other, _ -> other != k }.map { dot(it.second) } + listOfNotNull(home?.let(::dot))
        val first = if (isNamedOnLeft(name, at.x, home?.x, width)) Label.Left else Label.Right
        val side = listOf(first, if (first == Label.Left) Label.Right else Label.Left).firstOrNull { on ->
          val box = nameBox(name, at, on)
          // The first side is the better one even where a long name fits on neither.
          (on == first || box.left >= 0 && box.right <= width) && taken.none(box::overlaps)
        }
        side?.also { names += nameBox(name, at, it) }
      }
    }

    private fun nameBox(name: String, at: Offset, side: Label): Rect {
      val length = name.length * 8f
      val left = if (side == Label.Left) at.x - 9 - length else at.x + 9
      return Rect(left, at.y - 8, left + length, at.y + 8)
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
