package de.opennoodle.gallery.core.model

import kotlinx.serialization.Serializable
import java.math.BigDecimal

/** Degrees: north and east are positive. */
@Serializable
data class GeoPoint(val latitude: Double, val longitude: Double) {
  val isValid: Boolean get() = latitude in -90.0..90.0 && longitude in -180.0..180.0

  companion object {
    /** The same place with a longitude of -180 to 180: whoever goes around the world counts on. */
    fun of(latitude: Double, longitude: Double) = GeoPoint(latitude.coerceIn(-90.0, 90.0), wrapped(longitude))

    private fun wrapped(longitude: Double): Double =
      if (longitude in -180.0..180.0) longitude else ((longitude + 180) % 360 + 360) % 360 - 180
  }
}

/** A part of the map. With [west] east of [east] it lies across the date line. Its edges are part of it. */
@Serializable
data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double) {
  val crossesDateLine: Boolean get() = west > east

  operator fun contains(point: GeoPoint): Boolean = point.latitude in south..north &&
    if (crossesDateLine) point.longitude >= west || point.longitude <= east else point.longitude in west..east

  companion object {
    val World = GeoBounds(-90.0, -180.0, 90.0, 180.0)

    /** What a map shows, whose longitudes go on past 180 and whose width may be more than once around. */
    fun shown(south: Double, west: Double, north: Double, east: Double): GeoBounds {
      val low = south.coerceIn(-90.0, 90.0)
      val high = north.coerceIn(-90.0, 90.0)
      if (east - west >= 360) return GeoBounds(low, -180.0, high, 180.0)
      return GeoBounds(low, GeoPoint.of(0.0, west).longitude, high, GeoPoint.of(0.0, east).longitude)
    }
  }
}

/** How other apps are told of a place. */
object GeoLink {
  /**
   * RFC 5870 as Android's map apps take it. By hand and never built as an address with a host: `geo://` and a comma that is
   * `%2C` make Baidu Maps search for the text and Amap open nothing (#1087).
   */
  fun geo(point: GeoPoint, zoom: Int = ZOOM): String = point.text().let { "geo:$it?q=$it&z=$zoom" }

  /** Where no app takes [geo]. */
  fun openStreetMap(point: GeoPoint, zoom: Int = ZOOM): String {
    val latitude = plain(point.latitude)
    val longitude = plain(point.longitude)
    return "https://openstreetmap.org?mlat=$latitude&mlon=$longitude#map=$zoom/$latitude/$longitude"
  }

  private fun GeoPoint.text() = "${plain(latitude)},${plain(longitude)}"

  /** Never as 1.0E-4, which is no coordinate to anybody. */
  private fun plain(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().let { if (it.scale() < 1) it.setScale(1) else it }.toPlainString()

  private const val ZOOM = 16
}
