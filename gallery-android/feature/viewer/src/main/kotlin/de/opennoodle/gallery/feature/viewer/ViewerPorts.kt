package de.opennoodle.gallery.feature.viewer

import android.graphics.Bitmap
import android.graphics.drawable.AnimatedImageDrawable
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.PhotoText
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.ViewedAlbum
import de.opennoodle.gallery.core.api.ViewedPerson
import de.opennoodle.gallery.core.api.ViewedSpace
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerContext
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** A picture of a photo, and whether it is the one asked for or another size that was kept (offline). */
class ViewerPicture(val bitmap: Bitmap, val isExact: Boolean)

/** Where the viewer's pictures come from: the app's image pipeline. Fails with an exception when there is none. */
fun interface ViewerPictures {
  /** [side]: the shorter side it is drawn at, in pixels. */
  suspend fun load(photo: AssetDetails, purpose: ImagePurpose, side: Int): ViewerPicture

  /** A photo that moves by itself (a GIF, an animated WebP). Null when there is nothing in it that moves. */
  suspend fun animation(photo: AssetDetails, side: Int): AnimatedImageDrawable? = null
}

/**
 * The text the server read in a photo, as it was synced (`asset_ocr`): there offline too. Only the server reads text; a photo only
 * on this phone has none.
 */
fun interface PhotoTexts {
  /** Its visible lines, anew when they change; none where nothing was read. */
  fun of(asset: RemoteId): Flow<List<PhotoText>>

  companion object {
    val None = PhotoTexts { flowOf(emptyList()) }
  }
}

/** The album or the space the photos are seen in, as far as the viewer's menu needs to know. */
class ViewerPlace(val album: ViewedAlbum? = null, val space: ViewedSpace? = null, val person: ViewedPerson? = null)

/** What the user asked of the open photo. */
sealed interface ViewerAct {
  data class Menu(val action: ViewerAction) : ViewerAct
  data class Bar(val button: ViewerButton) : ViewerAct
  data class Favorite(val on: Boolean) : ViewerAct
}

/** What became of it: nothing to say, a message with perhaps a way back, or why not. */
sealed interface ActOutcome {
  data object Done : ActOutcome

  /** [undo] takes it back. */
  class Told(val text: String, val undo: (suspend () -> AppError?)? = null) : ActOutcome

  data class Failed(val error: AppError) : ActOutcome
}

/**
 * What the app does for the viewer. Rights are the action matrix's (`viewerBar`, `viewerMenu`), from [context]; [handles] says which of
 * them a slice has built yet, so that the rest is hidden rather than dead.
 */
interface ViewerActions {
  fun context(photo: AssetDetails, origin: ViewerOrigin): ViewerContext

  /** What the album, space or person whose photos are shown lets the viewer do, as it changes. Null where it is neither, or not known. */
  fun placeOf(scope: TimelineScope): Flow<ViewerPlace?> = flowOf(null)

  /** [context] where the photo is seen in [place]. */
  fun context(photo: AssetDetails, origin: ViewerOrigin, place: ViewerPlace?): ViewerContext = context(photo, origin).let {
    if (place == null) it else ViewerContext(
      it.asset, it.viewer, it.origin, place.album, place.space, it.isCasting, it.troubleshooting, it.isOnline, it.readOnly, it.deviceDeletion,
      it.isOfSelection, it.isInLockedFolder, it.isArchived, it.isStacked, it.isOwner, place.person,
    )
  }

  /** As [act], among the photos of [scope]: a cover is that of the album or space they are. */
  suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin, scope: TimelineScope?): ActOutcome = act(act, photo, origin)

  fun handles(action: ViewerAction): Boolean

  fun handles(button: ViewerButton): Boolean

  /** This kind of photo has an editor on this server. */
  fun mayEdit(photo: AssetDetails): Boolean = false

  /** Whether favorites are the viewer's own for any photo, or only for their own photos. */
  fun mayFavorite(photo: AssetDetails, origin: ViewerOrigin): Boolean

  suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome

  /** Entries under Add: the picker of albums and spaces, then archive and lock (`add_action_button.widget.dart`). */
  fun addEntries(context: ViewerContext): List<ViewerAction> =
    listOf(ViewerAction.AddTo, ViewerAction.Archive, ViewerAction.Unarchive, ViewerAction.MoveToLockedFolder)
      .filter { handles(it) && de.opennoodle.gallery.core.api.isShown(it, context) }

  object None : ViewerActions {
    override fun context(photo: AssetDetails, origin: ViewerOrigin) = ViewerContext(de.opennoodle.gallery.core.api.AssetFacts(photo.ref, photo.owner), null, origin)
    override fun handles(action: ViewerAction) = false
    override fun handles(button: ViewerButton) = false
    override fun mayFavorite(photo: AssetDetails, origin: ViewerOrigin) = false
    override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome = ActOutcome.Done
  }
}

/** What [read] gives, or null where it failed; a cancelled read stays cancelled. */
internal suspend inline fun <T> orNull(read: () -> T): T? = try {
  read()
} catch (e: kotlinx.coroutines.CancellationException) {
  throw e
} catch (_: Exception) {
  null
}
