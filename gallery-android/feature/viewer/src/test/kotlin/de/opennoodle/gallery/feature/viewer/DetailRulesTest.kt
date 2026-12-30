package de.opennoodle.gallery.feature.viewer

import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.PhotoExif
import de.opennoodle.gallery.core.api.PhotoInfo
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.api.facts
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

/**
 * What the details sheet shows and lets change (`asset_details.widget.dart` and its parts).
 * The truth table of edits is written here, not taken from the rule.
 */
class DetailRulesTest {
  private val both = UserPreferences(ratings = true, tags = true)
  private val theirs = id("hannah")

  private fun context(online: Boolean = true, readOnly: Boolean = false, preferences: UserPreferences? = both, troubleshooting: Boolean = false) =
    DetailsContext(me, preferences, online, readOnly, troubleshooting)

  private fun edits(photo: AssetFacts, context: DetailsContext = context()) = detailEdits(photo, context)

  private val all = DetailEdit.entries.toSet()

  @Test
  fun `who may change what, and when`() {
    val own = photo(1).facts()
    val others = photo(2, owner = theirs).facts()
    val onlyHere = photo(3, owner = null, remote = false, device = true).facts()
    // Actor × setting × photo, as the action matrix says: E and T only for owned photos; description and rating for the owner too.
    val table = listOf(
      Triple(own, context(), all.associateWith { EditState.Allowed }),
      Triple(own, context(online = false), all.associateWith { EditState.Offline }),
      Triple(own, context(readOnly = true), emptyMap()),
      Triple(own, context(preferences = UserPreferences()), (all - DetailEdit.Rating - DetailEdit.Tags).associateWith { EditState.Allowed }),
      Triple(own, context(preferences = null), (all - DetailEdit.Rating - DetailEdit.Tags).associateWith { EditState.Allowed }),
      Triple(others, context(), emptyMap()),
      Triple(others, context(online = false), emptyMap()),
      Triple(onlyHere, context(), emptyMap()),
    )
    for ((photo, context, expected) in table) assertEquals("${photo.owner} ${context.isOnline} ${context.readOnly} ${context.preferences}", expected, edits(photo, context))
  }

  @Test
  fun `a signed-out viewer changes nothing`() {
    assertEquals(emptyMap<DetailEdit, EditState>(), detailEdits(photo(1).facts(), DetailsContext(null, both, true, false, false)))
  }

  private fun info(exif: PhotoExif? = PhotoExif(), name: String? = "Hannah", owner: de.opennoodle.gallery.core.model.RemoteId = me) =
    PhotoInfo(id("x"), owner, name, exif, emptyList(), emptyList())

  private fun sections(
    photo: de.opennoodle.gallery.core.api.AssetDetails = photo(1),
    info: PhotoInfo? = info(),
    people: Int = 0,
    tags: PhotoTags? = PhotoTags.Known(emptyList()),
    context: DetailsContext = context(),
  ) = sheetSections(photo, info, people, tags, context)

  @Test
  fun `the viewer's own photo, with everything to change`() {
    assertEquals(
      listOf(Section.Date, Section.Description, Section.Location, Section.Technical, Section.Rating, Section.Tags),
      sections(),
    )
  }

  @Test
  fun `somebody else's photo says whose it is, and shows only what is there`() {
    val photo = photo(2, owner = theirs)
    assertEquals(listOf(Section.Date, Section.Owner, Section.Technical), sections(photo, info(owner = theirs, exif = PhotoExif())))
    val full = PhotoExif(description = "Lake", rating = 3, at = GeoPoint(1.0, 2.0))
    assertEquals(
      listOf(Section.Date, Section.Owner, Section.Description, Section.People, Section.Location, Section.Technical, Section.Rating, Section.Tags),
      sections(photo, info(owner = theirs, exif = full), people = 2, tags = PhotoTags.Known(listOf(Tag(id("t"), "trip")))),
    )
    // Whose it is is not said when nobody knows the name.
    assertEquals(false, Section.Owner in sections(photo, info(owner = theirs, name = null)))
  }

  @Test
  fun `offline the owner is told that changes need the server, and what was synced is still there`() {
    assertEquals(
      listOf(Section.Date, Section.Offline, Section.Description, Section.Location, Section.Technical, Section.Rating, Section.Tags),
      sections(context = context(online = false), tags = PhotoTags.Failed(AppError.Unreachable)),
    )
    // Nothing to change, nothing to say.
    assertEquals(false, Section.Offline in sections(photo(2, owner = theirs), info(owner = theirs), context = context(online = false)))
  }

  @Test
  fun `ratings and tags only where the user has them on`() {
    val sections = sections(context = context(preferences = UserPreferences()))
    assertEquals(false, Section.Rating in sections)
    assertEquals(false, Section.Tags in sections)
    // Unknown preferences are off (rule 6).
    assertEquals(false, Section.Tags in sections(context = context(preferences = null)))
  }

  @Test
  fun `where it appears, and troubleshooting when that is on`() {
    val withAlbum = PhotoInfo(id("x"), me, "me", PhotoExif(), listOf(album("Summer")), emptyList())
    assertEquals(Section.AppearsIn, sections(info = withAlbum).last())
    assertEquals(Section.Troubleshoot, sections(context = context(troubleshooting = true)).last())
  }

  @Test
  fun `a file only on this phone has its date and its file, and nothing of the server`() {
    assertEquals(listOf(Section.Date, Section.Technical), sections(photo(3, owner = null, remote = false, device = true), info = null))
  }

  @Test
  fun `before the facts are synced the date is the photo's own, and nothing is offered that needs them`() {
    assertEquals(listOf(Section.Date, Section.Description, Section.Location, Section.Technical, Section.Rating, Section.Tags), sections(info = info(exif = null)))
    // Not synced at all (a photo a search found): no description to edit until it is.
    assertEquals(listOf(Section.Date, Section.Location, Section.Technical, Section.Rating, Section.Tags), sections(info = null, tags = null))
  }

  @Test
  fun `the camera as the Flutter app names it`() {
    assertEquals("Canon EOS R6m2", cameraName("Canon", "Canon EOS R6m2"))
    assertEquals("NIKON D850", cameraName("NIKON CORPORATION", "NIKON D850"))
    assertEquals("KODAK EASYSHARE C875", cameraName("EASTMAN KODAK COMPANY", "KODAK EASYSHARE C875"))
    assertEquals("Google Pixel 8a", cameraName("Google", "Pixel 8a"))
    assertEquals("Sony", cameraName(" Sony ", null))
    assertEquals("Canonet QL17", cameraName(null, "Canonet QL17"))
    assertEquals("Canon Canonet QL17", cameraName("Canon", "Canonet QL17"))
    assertNull(cameraName(" ", null))
    // camera_utils_test.dart
    assertEquals("Canon EOS R6m2", cameraName("CANON", "Canon EOS R6m2"))
    assertEquals("NIKON Z 8", cameraName("NIKON CORPORATION", "NIKON Z 8"))
    assertEquals("SONY ILCE-7M4", cameraName("SONY", "ILCE-7M4"))
    assertEquals("Canon Canonical X1", cameraName("Canon", "Canonical X1"))
    assertEquals("Canon EOS R6m2", cameraName(" Canon ", " Canon EOS R6m2 "))
    assertNull(cameraName("", ""))
  }

  @Test
  fun `sizes, exposure and lens as the Flutter app writes them`() {
    assertEquals("512 B", bytes(512))
    assertEquals("2.2 MiB", bytes(2_345_678))
    assertEquals("1/250  •  ISO 50", exposure(PhotoExif(exposureTime = "1/250", iso = 50)))
    assertEquals("ISO 50", exposure(PhotoExif(iso = 50)))
    assertNull(exposure(PhotoExif()))
    assertEquals("ƒ/1.8  •  6.4 mm", lensFacts(PhotoExif(fNumber = 1.8, focalLength = 6.4)))
    assertEquals("ƒ/2  •  50 mm", lensFacts(PhotoExif(fNumber = 2.0, focalLength = 50.0)))
    assertNull(lensFacts(PhotoExif()))
    assertEquals("52.5200, 13.4050", coordinates(GeoPoint(52.52, 13.405)))
    assertEquals("GMT+05:30", gmt(java.time.ZoneOffset.ofHoursMinutes(5, 30)))
    assertEquals("GMT+00:00", gmt(java.time.ZoneOffset.UTC))
    assertEquals("GMT-03:30", gmt(java.time.ZoneOffset.ofHoursMinutes(-3, -30)))
  }

  @Test
  fun `the place is city and state, as the Flutter app has it, with the country where there is no state`() {
    assertEquals("Berlin, Berlin", placeName(PhotoExif(city = "Berlin", state = "Berlin", country = "Germany"), Locale.ENGLISH))
    assertEquals("Paris, France", placeName(PhotoExif(city = "Paris", country = "France"), Locale.ENGLISH))
    assertEquals("the country in the reader's language", "Paris, Franciaország", placeName(PhotoExif(city = "Paris", country = "France"), Locale.forLanguageTag("hu")))
    assertNull(placeName(PhotoExif(country = "France"), Locale.ENGLISH))
  }
}
