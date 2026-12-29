package de.opennoodle.gallery.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PhotoInfo
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/** What the details sheet reads and changes, and where it leads: the app's. */
@Stable
interface DetailsSource {
  val context: StateFlow<DetailsContext>

  /** What was synced of [asset], anew when it changes. */
  fun info(asset: RemoteId): Flow<PhotoInfo?>

  /** Who is on it; nobody where that cannot be known now. */
  suspend fun people(asset: RemoteId, owner: RemoteId?): List<Person>

  suspend fun tags(asset: RemoteId): PhotoTags

  /** Null when the server could not be asked. */
  suspend fun allTags(): List<Tag>?

  suspend fun face(person: Person): ImageBitmap?

  /** A small picture of a photo, for an album or a space it is in. */
  suspend fun cover(photo: AssetDetails): ImageBitmap?

  fun change(mutation: Mutation): Deferred<MutationResult>

  /** A page beneath the viewer, which makes way for it; nothing where that page does not exist yet. */
  fun open(route: Route)

  fun canOpen(route: Route): Boolean

  /** The Library searched for [tag] alone; the viewer makes way. Only where [canSearchTags]. */
  fun searchTag(tag: Tag) = Unit

  val canSearchTags: Boolean get() = false

  /** In another app that shows maps. */
  fun viewPlace(at: GeoPoint)

  /** A still picture of the map around [at]; nothing where the server has maps off. */
  @Composable
  fun MapPicture(at: GeoPoint, onOpen: () -> Unit, modifier: Modifier)

  /** Where [asset] was taken, to change. [onClose] says whether something was saved. */
  @Composable
  fun EditLocation(asset: RemoteId, onClose: (MutationResult?) -> Unit)

  /** Without an app: the facts the photo has itself, nothing to change. */
  object None : DetailsSource {
    override val context: StateFlow<DetailsContext> = MutableStateFlow(DetailsContext(null, null, isOnline = false, readOnly = true, troubleshooting = false))
    override fun info(asset: RemoteId): Flow<PhotoInfo?> = flowOf(null)
    override suspend fun people(asset: RemoteId, owner: RemoteId?) = emptyList<Person>()
    override suspend fun tags(asset: RemoteId): PhotoTags = PhotoTags.Known(emptyList())
    override suspend fun allTags(): List<Tag>? = null
    override suspend fun face(person: Person): ImageBitmap? = null
    override suspend fun cover(photo: AssetDetails): ImageBitmap? = null
    override fun change(mutation: Mutation): Deferred<MutationResult> = CompletableDeferred(MutationResult(emptyList()))
    override fun open(route: Route) = Unit
    override fun canOpen(route: Route) = false
    override fun viewPlace(at: GeoPoint) = Unit

    @Composable
    override fun MapPicture(at: GeoPoint, onOpen: () -> Unit, modifier: Modifier) = Unit

    @Composable
    override fun EditLocation(asset: RemoteId, onClose: (MutationResult?) -> Unit) = Unit
  }
}

/**
 * [of] for a photo of the locked folder, whose details lead nowhere: a page, or another app, would stay when the folder locks and tell
 * of the photo, and a map keeps what it drew on the disk.
 */
internal class LockedDetails(of: DetailsSource) : DetailsSource by of {
  override fun canOpen(route: Route) = false
  override fun open(route: Route) = Unit
  override val canSearchTags get() = false
  override fun searchTag(tag: Tag) = Unit
  override fun viewPlace(at: GeoPoint) = Unit

  @Composable
  override fun MapPicture(at: GeoPoint, onOpen: () -> Unit, modifier: Modifier) = Unit

  @Composable
  override fun EditLocation(asset: RemoteId, onClose: (MutationResult?) -> Unit) = Unit
}
