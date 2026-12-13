package de.opennoodle.gallery.ui.map

import de.opennoodle.gallery.core.api.MapMarkers
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin

/** Photos too near each other to be told apart. */
class MapCluster(
  /** Of the newest of them, in the markers. */
  val newest: Int,
  val count: Int,
  /** In the middle of them. */
  val at: GeoPoint,
  val bounds: GeoBounds,
)

/**
 * [markers] by place, for any zoom: the newest photo that is left takes all that are near it, and so on. So a photo's neighbours are
 * the same wherever the map is, and the photo a cluster shows is its newest. One zoom is worked out once, in time that grows with the
 * photos and not with how crowded they are. Any thread; one at a time.
 *
 * Nothing is joined across the date line: the two are at the far ends of the map.
 */
class MarkerIndex(val markers: MapMarkers) {
  private val x = DoubleArray(markers.size) { worldX(markers.longitude(it)) }
  private val y = DoubleArray(markers.size) { worldY(markers.latitude(it)) }
  private val levels = object : LinkedHashMap<Int, Level>(8, .75f, true) {
    override fun removeEldestEntry(eldest: Map.Entry<Int, Level>) = size > KEPT
  }

  /** What a map shows at [zoom] within [bounds], and a little around it, the newest first. */
  fun clusters(bounds: GeoBounds, zoom: Double): List<MapCluster> {
    val level = level(zoom)
    val reach = level.radius
    val west = worldX(bounds.west) - reach
    val east = worldX(bounds.east) + reach
    val north = worldY(bounds.north) - reach
    val south = worldY(bounds.south) + reach
    val out = ArrayList<MapCluster>()
    for (i in 0 until level.size) {
      val cx = level.x[i]
      if (level.y[i] !in north..south || (if (bounds.crossesDateLine) cx < west && cx > east else cx !in west..east)) continue
      out += level.cluster(i)
    }
    return out
  }

  /** Where the viewer's own photos are the most, as far as half the country around: the middle of it. Null when none has a place. */
  fun home(): GeoPoint? {
    val own = (0 until markers.size).filter(markers::isOwn)
    if (own.isEmpty()) return null
    val only = MapMarkers(
      own.size, LongArray(own.size) { markers.row(own[it]).low }, DoubleArray(own.size) { markers.latitude(own[it]) }, DoubleArray(own.size) { markers.longitude(own[it]) },
      BooleanArray(own.size) { true },
    )
    val level = MarkerIndex(only).level(HOME)
    // Of two with as many, the one with the newest photo, which comes first.
    return level.cluster((0 until level.size).maxBy { level.counts[it] }).at
  }

  /** Where all of them are. */
  val bounds: GeoBounds? by lazy(LazyThreadSafetyMode.PUBLICATION) {
    if (markers.size == 0) return@lazy null
    var south = 90.0
    var north = -90.0
    var west = 180.0
    var east = -180.0
    for (i in 0 until markers.size) {
      south = minOf(south, markers.latitude(i))
      north = maxOf(north, markers.latitude(i))
      west = minOf(west, markers.longitude(i))
      east = maxOf(east, markers.longitude(i))
    }
    GeoBounds(south, west, north, east)
  }

  private fun level(zoom: Double): Level {
    val at = floor(zoom).toInt().coerceIn(0, DEEPEST)
    return levels.getOrPut(at) { Level(RADIUS / (TILE * (1L shl at))) }
  }

  private inner class Level(val radius: Double) {
    var size = 0
      private set
    var x = DoubleArray(64)
      private set
    var y = DoubleArray(64)
      private set
    var counts = IntArray(64)
      private set
    private var newest = IntArray(64)
    private var edges = DoubleArray(64 * 4)

    init {
      val cells = Cells(radius)
      val points = this@MarkerIndex
      for (i in 0 until markers.size) {
        if (cells.isTaken(i)) continue
        var count = 0
        var sumX = 0.0
        var sumY = 0.0
        var south = 90.0
        var north = -90.0
        var west = 180.0
        var east = -180.0
        cells.take(i) { one ->
          count++
          sumX += points.x[one]
          sumY += points.y[one]
          south = minOf(south, markers.latitude(one))
          north = maxOf(north, markers.latitude(one))
          west = minOf(west, markers.longitude(one))
          east = maxOf(east, markers.longitude(one))
        }
        if (size == counts.size) grow()
        newest[size] = i
        counts[size] = count
        x[size] = sumX / count
        y[size] = sumY / count
        edges[size * 4] = south
        edges[size * 4 + 1] = west
        edges[size * 4 + 2] = north
        edges[size * 4 + 3] = east
        size++
      }
    }

    fun cluster(i: Int) = MapCluster(
      newest[i], counts[i], if (counts[i] == 1) markers.point(newest[i]) else GeoPoint(latitudeOf(y[i]), longitudeOf(x[i])),
      GeoBounds(edges[i * 4], edges[i * 4 + 1], edges[i * 4 + 2], edges[i * 4 + 3]),
    )

    private fun grow() {
      newest = newest.copyOf(size * 2)
      counts = counts.copyOf(size * 2)
      x = x.copyOf(size * 2)
      y = y.copyOf(size * 2)
      edges = edges.copyOf(size * 8)
    }
  }

  /** Points by squares as wide as the [radius], so that what is near one is in the nine around it. Those taken are gone from them. */
  private inner class Cells(private val radius: Double) {
    private val across = floor(1 / radius).toLong() + 3
    private val heads: LongIntMap = LongIntMap(markers.size)
    private val next = IntArray(markers.size)
    private val taken = BooleanArray(markers.size)

    init {
      for (i in markers.size - 1 downTo 0) next[i] = heads.put(cell(column(i), row(i)), i)
    }

    fun isTaken(i: Int) = taken[i]

    inline fun take(center: Int, each: (Int) -> Unit) {
      val column = column(center)
      val row = row(center)
      val px = x[center]
      val py = y[center]
      for (r in row - 1..row + 1) for (c in column - 1..column + 1) {
        val cell = cell(c, r)
        var before = -1
        var one = heads.get(cell)
        while (one >= 0) {
          val after = next[one]
          val dx = x[one] - px
          val dy = y[one] - py
          if (dx * dx + dy * dy <= radius * radius) {
            taken[one] = true
            if (before < 0) heads.put(cell, after) else next[before] = after
            each(one)
          } else {
            before = one
          }
          one = after
        }
      }
    }

    private fun column(i: Int) = floor(x[i] / radius).toLong() + 1
    private fun row(i: Int) = floor(y[i] / radius).toLong() + 1
    private fun cell(column: Long, row: Long) = row * across + column
  }

  companion object {
    /** Maps count zoom in tiles of so many dp. */
    private const val TILE = 512.0

    /** In dp at a whole zoom, and up to twice that before the next. Markers are 52 dp wide. */
    private const val RADIUS = 44.0
    private const val DEEPEST = 20
    private const val KEPT = 4
    private const val HOME = 6.0

    /** 0 to 1 from west to east. */
    fun worldX(longitude: Double) = (longitude + 180) / 360

    /** 0 to 1 from north to south, as Mercator has it. */
    fun worldY(latitude: Double): Double {
      val sine = sin(latitude.coerceIn(-EDGE, EDGE) * PI / 180)
      return .5 - ln((1 + sine) / (1 - sine)) / (4 * PI)
    }

    fun longitudeOf(x: Double) = x * 360 - 180
    fun latitudeOf(y: Double) = 360 / PI * atan(exp((.5 - y) * 2 * PI)) - 90

    /** Mercator's map ends here. */
    private const val EDGE = 85.05112878
  }
}

/** Open addressing, without an object per entry. */
internal class LongIntMap(expected: Int) {
  private val mask = Integer.highestOneBit(maxOf(expected, 8) * 2 - 1).let { it * 2 - 1 }
  private val keys = LongArray(mask + 1)
  private val values = IntArray(mask + 1)
  private val used = BooleanArray(mask + 1)

  /** -1 where nothing is. */
  fun get(key: Long): Int = slot(key).let { if (used[it]) values[it] else -1 }

  /** What was there before. */
  fun put(key: Long, value: Int): Int {
    val at = slot(key)
    val before = if (used[at]) values[at] else -1
    used[at] = true
    keys[at] = key
    values[at] = value
    return before
  }

  private fun slot(key: Long): Int {
    var at = (key * -7046029254386353131L ushr 32).toInt() and mask
    while (used[at] && keys[at] != key) at = at + 1 and mask
    return at
  }
}
