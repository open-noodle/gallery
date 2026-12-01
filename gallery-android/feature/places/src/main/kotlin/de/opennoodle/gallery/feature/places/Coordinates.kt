package de.opennoodle.gallery.feature.places

import de.opennoodle.gallery.core.model.GeoPoint
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * A place as it is typed (`location_picker.dart`). What is not touched keeps all its digits, although fewer are shown; nothing typed is
 * nowhere, and not the middle of the sea.
 */
data class LocationDraft(val latitude: String = "", val longitude: String = "", val of: GeoPoint? = null) {
  /** Null where it is no latitude. */
  val latitudeValue: Double? get() = if (of != null && latitude == shown(of.latitude)) of.latitude else parse(latitude, 90.0)
  val longitudeValue: Double? get() = if (of != null && longitude == shown(of.longitude)) of.longitude else parse(longitude, 180.0)

  val point: GeoPoint? get() = latitudeValue?.let { north -> longitudeValue?.let { east -> GeoPoint(north, east) } }

  companion object {
    fun of(point: GeoPoint?) = if (point == null) LocationDraft() else LocationDraft(shown(point.latitude), shown(point.longitude), point)

    /** Four digits, about ten metres. */
    fun shown(value: Double): String = BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).toPlainString()

    /** From left to right in every language. */
    fun shown(point: GeoPoint): String = "\u2066${shown(point.latitude)}, ${shown(point.longitude)}\u2069"

    /** With a comma too, and in the digits of any language. */
    private fun parse(text: String, limit: Double): Double? {
      val plain = text.trim().map { if (it.isDigit()) Character.digit(it, 10).digitToChar() else if (it == ',' || it == '٫') '.' else if (it == '−') '-' else it }.joinToString("")
      if (!NUMBER.matches(plain)) return null
      return plain.toDoubleOrNull()?.takeIf { it in -limit..limit }
    }

    private val NUMBER = Regex("""[+-]?(\d+\.?\d*|\.\d+)""")
  }
}
