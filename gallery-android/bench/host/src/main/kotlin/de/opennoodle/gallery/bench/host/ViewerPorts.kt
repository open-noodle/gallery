package de.opennoodle.gallery.bench.host

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PhotoInfo
import de.opennoodle.gallery.core.api.PhotoTags
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerContext
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.extras.MomentPerson
import de.opennoodle.gallery.core.rest.extras.SpatialFacts
import de.opennoodle.gallery.core.rest.extras.VideoMoment
import de.opennoodle.gallery.feature.editor.EditorStage
import de.opennoodle.gallery.feature.people.FaceKey
import de.opennoodle.gallery.feature.people.FacePictures
import de.opennoodle.gallery.feature.viewer.ActOutcome
import de.opennoodle.gallery.feature.viewer.DetailsContext
import de.opennoodle.gallery.feature.viewer.DetailsSource
import de.opennoodle.gallery.feature.viewer.ViewerAct
import de.opennoodle.gallery.feature.viewer.ViewerActions
import de.opennoodle.gallery.feature.viewer.ViewerExtras
import de.opennoodle.gallery.feature.viewer.spatial.drawsScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlin.math.sqrt

/** Every photo offered in depth, its map made here: a near middle and a far edge, as a portrait has. */
internal object Depths : ViewerExtras {
  private val facts = SpatialFacts(isOffered = true, hasChoice = true, choice = null, depthVersion = null, mayChange = true)
  override fun hasSpatial() = drawsScenes
  override suspend fun spatialFacts(photo: AssetDetails) = facts
  override suspend fun depthMap(photo: AssetDetails, facts: SpatialFacts): Bitmap {
    val side = 384
    val pixels = IntArray(side * side) { i ->
      val dx = i % side - side / 2f
      val dy = i / side - side / 2f
      val near = (255 * (1 - sqrt(dx * dx + dy * dy) / (side * .7f))).toInt().coerceIn(0, 255)
      (0xFF shl 24) or (near shl 16) or (near shl 8) or near
    }
    return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
  }
  override suspend fun refreshDepth(photo: AssetDetails) = Unit
  override suspend fun offer(photo: AssetDetails, offered: Boolean?) = Unit
  override fun mayHaveMoments() = false
  override suspend fun peopleInVideo(photo: AssetDetails): List<MomentPerson>? = null
  override suspend fun moments(person: MomentPerson) = emptyList<VideoMoment>()
  override suspend fun momentPicture(moment: VideoMoment, side: Int): Bitmap = error("none")
  override suspend fun face(person: RemoteId, side: Int): Bitmap = error("none")
}

/**
 * The owner of every photo, with the buttons and the menu the app has: Edit opens the editor over the viewer, as the app's does. What
 * would change a photo is done at once and changes nothing.
 */
internal class BenchViewerActions(private val editor: () -> EditorStage?) : ViewerActions {
  override fun context(photo: AssetDetails, origin: ViewerOrigin) = ViewerContext(AssetFacts(photo.ref, photo.owner, photo.kind), photo.owner, origin)
  override fun handles(action: ViewerAction) = action in HANDLED
  override fun handles(button: ViewerButton) = button in BUTTONS
  override fun mayEdit(photo: AssetDetails) = photo.ref.remote != null
  override fun mayFavorite(photo: AssetDetails, origin: ViewerOrigin) = true
  override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome {
    if (act is ViewerAct.Bar && act.button == ViewerButton.Edit) photo.ref.remote?.let { editor()?.open(it, TOOLS) }
    return ActOutcome.Done
  }

  companion object {
    /** As the app's (`AppViewerActions`), but casting, which a build without it does not have either. */
    private val HANDLED = setOf(
      ViewerAction.OpenInfo, ViewerAction.Share, ViewerAction.ShareLink, ViewerAction.Download, ViewerAction.OpenInBrowser, ViewerAction.ViewInTimeline,
      ViewerAction.Archive, ViewerAction.Unarchive, ViewerAction.PutOnTop, ViewerAction.Unstack, ViewerAction.RestoreFromTrash, ViewerAction.Delete, ViewerAction.Troubleshoot,
      ViewerAction.RemoveDeviceCopy, ViewerAction.Slideshow, ViewerAction.SetAlbumCover, ViewerAction.SetSpaceCover, ViewerAction.SimilarPhotos,
    )
    private val BUTTONS = setOf(ViewerButton.Share, ViewerButton.Delete, ViewerButton.Restore, ViewerButton.Add, ViewerButton.Edit)

    /** What a photo of a server with edits has in the editor. */
    val TOOLS = EditTools(transforms = true, adjust = true)
  }
}

/** The details sheet's source: what was synced of a photo is not known here, its people and covers come the app's own way. */
internal class BenchDetails(private val images: Images, private val faces: FacePictures) : DetailsSource {
  override val context: StateFlow<DetailsContext> = MutableStateFlow(DetailsContext(VIEWER, null, isOnline = true, readOnly = false, troubleshooting = false))
  override fun info(asset: RemoteId): Flow<PhotoInfo?> = flowOf(null)
  override suspend fun people(asset: RemoteId, owner: RemoteId?): List<Person> = emptyList()
  override suspend fun tags(asset: RemoteId): PhotoTags = PhotoTags.Known(emptyList())
  override suspend fun allTags(): List<Tag>? = emptyList()
  override suspend fun face(person: Person): ImageBitmap? = faces.load(FaceKey(person.ref, person.updatedAt, FACE_SIDE))
  override suspend fun cover(photo: AssetDetails): ImageBitmap? = photo.ref.remote?.let { images.cover(it, COVER_SIDE) }
  override fun change(mutation: Mutation): Deferred<MutationResult> = CompletableDeferred(MutationResult(emptyList()))
  override fun open(route: Route) = Unit
  override fun canOpen(route: Route) = false
  override fun viewPlace(at: GeoPoint) = Unit

  // A server with maps off has none to show; the harness has no map server.
  @Composable
  override fun MapPicture(at: GeoPoint, onOpen: () -> Unit, modifier: Modifier) = Unit

  @Composable
  override fun EditLocation(asset: RemoteId, onClose: (MutationResult?) -> Unit) = Unit

  private companion object {
    const val FACE_SIDE = 192
    const val COVER_SIDE = 144
  }
}
