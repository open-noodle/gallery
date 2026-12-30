package de.opennoodle.gallery.feature.viewer

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.PhotoExif
import de.opennoodle.gallery.core.api.PhotoInfo
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.api.facts
import de.opennoodle.gallery.core.model.CountryNames
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import java.time.ZoneOffset
import java.util.Locale

/** What the details sheet lets the user change. */
enum class DetailEdit { DateTime, Location, Description, Rating, Tags }

/** Offered and working, or offered and waiting for the server (said, never kept for later: offline edits could conflict). */
enum class EditState { Allowed, Offline }

/** Everything but the photo that the sheet depends on. What is not known is absent, and so is what needs it. */
class DetailsContext(
  val viewer: RemoteId?,
  val preferences: UserPreferences?,
  val isOnline: Boolean,
  val readOnly: Boolean,
  val troubleshooting: Boolean,
)

/**
 * Who changes what (the action matrix: E and T only for owned photos). Description and rating go to the owner too: the server refuses them
 * to others, and the Flutter app's stars on another's photo fail without a word (`rating_details.widget.dart`). Ratings and tags only
 * where the user has them on (`user_metadata.model.dart`).
 */
fun detailEdits(photo: AssetFacts, context: DetailsContext): Map<DetailEdit, EditState> {
  if (context.readOnly || context.viewer == null || photo.ref.remote == null || photo.owner != context.viewer) return emptyMap()
  val state = if (context.isOnline) EditState.Allowed else EditState.Offline
  return DetailEdit.entries.filter {
    when (it) {
      DetailEdit.Rating -> context.preferences?.ratings == true
      DetailEdit.Tags -> context.preferences?.tags == true
      // It is chosen on a map, which keeps what it drew on the disk.
      DetailEdit.Location -> !photo.isLocked
      else -> true
    }
  }.associateWith { state }
}

/** The parts of the sheet, in their order (`asset_details.widget.dart`, in the prototype's order). */
enum class Section { Date, Offline, Owner, Description, People, Location, Technical, Rating, Tags, AppearsIn, Troubleshoot }

/**
 * Which parts show. [people] is how many are on it; [tags] null while they are being asked for. Somebody else's photo shows what is
 * there and nothing to fill in; a file only on this phone its date and its file.
 */
fun sheetSections(photo: AssetDetails, info: PhotoInfo?, people: Int, tags: PhotoTags?, context: DetailsContext): List<Section> {
  val edits = detailEdits(photo.facts(), context)
  val onServer = photo.ref.remote != null && photo.owner != null
  val exif = info?.exif
  val preferences = context.preferences
  return buildList {
    add(Section.Date)
    if (!context.isOnline && edits.isNotEmpty()) add(Section.Offline)
    if (onServer && photo.owner != context.viewer && info?.ownerName != null) add(Section.Owner)
    if (onServer && info != null && (DetailEdit.Description in edits || !exif?.description.isNullOrBlank())) add(Section.Description)
    if (people > 0) add(Section.People)
    if (onServer && (exif?.at != null || DetailEdit.Location in edits)) add(Section.Location)
    add(Section.Technical)
    if (onServer && preferences?.ratings == true && (DetailEdit.Rating in edits || (exif?.rating ?: 0) > 0)) add(Section.Rating)
    if (onServer && preferences?.tags == true && (DetailEdit.Tags in edits || (tags as? PhotoTags.Known)?.tags.orEmpty().isNotEmpty())) add(Section.Tags)
    if (info != null && (info.albums.isNotEmpty() || info.spaces.isNotEmpty())) add(Section.AppearsIn)
    if (context.troubleshooting) add(Section.Troubleshoot)
  }
}

/** The make only where the model does not begin with a word of it (`camera.utils.dart`). */
fun cameraName(make: String?, model: String?): String? {
  val brand = make?.trim().orEmpty()
  val name = model?.trim().orEmpty()
  if (brand.isEmpty()) return name.ifEmpty { null }
  if (name.isEmpty()) return brand
  val lower = name.lowercase(Locale.ROOT)
  val repeats = brand.lowercase(Locale.ROOT).split(WHITESPACE).any { word ->
    word.isNotEmpty() && lower.startsWith(word) && (lower.length == word.length || !lower[word.length].isLetterOrDigit() && lower[word.length] != '_')
  }
  return if (repeats) name else "$brand $name"
}

/** In binary units, one decimal from KiB on (`bytes_units.dart`). */
fun bytes(size: Long): String {
  var unit = 0
  var rest = size.toDouble()
  while (rest >= 1024 && unit + 1 < UNITS.size) {
    unit++
    rest /= 1024
  }
  return if (unit == 0) "${size} B" else "%.1f %s".format(Locale.ROOT, rest, UNITS[unit])
}

fun exposure(exif: PhotoExif): String? =
  listOfNotNull(exif.exposureTime?.takeIf { it.isNotBlank() }, exif.iso?.let { "ISO $it" }).joinToString(SEPARATOR).ifEmpty { null }

fun lensFacts(exif: PhotoExif): String? =
  listOfNotNull(exif.fNumber?.let { "ƒ/${plain(it)}" }, exif.focalLength?.let { "${plain(it)} mm" }).joinToString(SEPARATOR).ifEmpty { null }

fun coordinates(at: GeoPoint): String = "%.4f, %.4f".format(Locale.ROOT, at.latitude, at.longitude)

fun gmt(offset: ZoneOffset): String = "GMT" + if (offset == ZoneOffset.UTC) "+00:00" else offset.id

/** City and state as the Flutter app shows them; the country stands in for a state that is not known. */
fun placeName(exif: PhotoExif, locale: Locale): String? {
  val city = exif.city ?: return null
  return listOfNotNull(city, exif.state ?: exif.country?.let { CountryNames.shown(it, locale) }).joinToString(", ")
}

private fun plain(value: Double): String = if (value == Math.floor(value) && !value.isInfinite()) "${value.toLong()}" else "$value"

private val WHITESPACE = Regex("\\s+")
private val UNITS = listOf("B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB")
const val SEPARATOR = "  •  "
