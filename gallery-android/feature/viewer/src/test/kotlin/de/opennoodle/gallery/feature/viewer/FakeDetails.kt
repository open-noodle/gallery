package de.opennoodle.gallery.feature.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PhotoExif
import de.opennoodle.gallery.core.api.PhotoInfo
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** The app as the details sheet sees it, recording what is asked. */
class FakeDetails(
  online: Boolean = true,
  preferences: UserPreferences? = UserPreferences(ratings = true, tags = true),
  readOnly: Boolean = false,
  troubleshooting: Boolean = false,
) : DetailsSource {
  override val context = MutableStateFlow(DetailsContext(me, preferences, online, readOnly, troubleshooting))
  val info = MutableStateFlow<PhotoInfo?>(null)
  var people: List<Person> = emptyList()

  /** While set, who is on a photo and its tags wait for it, as a slow server. */
  var held: kotlinx.coroutines.CompletableDeferred<Unit>? = null
  var tags: PhotoTags = PhotoTags.Known(emptyList())
  var all: List<Tag>? = emptyList()
  val changes = ArrayList<Mutation>()
  var result: (Mutation) -> MutationResult = { MutationResult(it.assets) }
  val opened = ArrayList<Route>()
  val places = ArrayList<GeoPoint>()
  val locating = ArrayList<RemoteId>()

  fun online(on: Boolean) {
    context.value = DetailsContext(me, context.value.preferences, on, context.value.readOnly, context.value.troubleshooting)
  }

  override fun info(asset: RemoteId): Flow<PhotoInfo?> = info
  override suspend fun people(asset: RemoteId, owner: RemoteId?): List<Person> {
    held?.await()
    return people
  }

  override suspend fun tags(asset: RemoteId): PhotoTags {
    held?.await()
    return tags
  }
  override suspend fun allTags() = all
  override suspend fun face(person: Person): ImageBitmap? = null
  override suspend fun cover(photo: AssetDetails): ImageBitmap? = null
  override fun change(mutation: Mutation): Deferred<MutationResult> {
    changes += mutation
    return CompletableDeferred(result(mutation))
  }
  override fun open(route: Route) {
    opened += route
  }
  override fun canOpen(route: Route) = true
  override var canSearchTags = false
  val searched = ArrayList<Tag>()
  override fun searchTag(tag: Tag) {
    searched += tag
  }
  override fun viewPlace(at: GeoPoint) {
    places += at
  }

  @Composable
  override fun MapPicture(at: GeoPoint, onOpen: () -> Unit, modifier: Modifier) {
    Box(modifier.height(150.dp).background(Color(0xFFE4E9EC)).testTag("map-card").clickable(onClick = onOpen))
  }

  @Composable
  override fun EditLocation(asset: RemoteId, onClose: (MutationResult?) -> Unit) {
    locating += asset
  }
}

val refused = MutationResult(emptyList(), error = AppError.Unreachable)

/** Facts of a photo taken on 1 March 2024 at 09:08 UTC, in Berlin. */
fun exif(
  description: String = "",
  rating: Int? = null,
  at: GeoPoint? = GeoPoint(52.52, 13.405),
  zone: String? = "Europe/Berlin",
) = PhotoExif(
  takenAt = 1_709_284_080_000, timeZone = zone, description = description, rating = rating, make = "Google", model = "Pixel 8a", lens = "Pixel 8a back camera",
  fNumber = 1.9, focalLength = 6.4, iso = 50, exposureTime = "1/250", fileSize = 2_345_678, at = at, city = "Berlin", state = "Berlin", country = "Germany",
)

fun info(exif: PhotoExif? = exif(), owner: RemoteId = me, name: String? = "Hannah", albums: List<de.opennoodle.gallery.core.api.Album> = emptyList()) =
  PhotoInfo(RemoteId(1, 1), owner, name, exif, albums, emptyList())
