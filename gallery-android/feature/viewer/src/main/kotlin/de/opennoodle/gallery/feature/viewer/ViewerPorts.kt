package de.opennoodle.gallery.feature.viewer

import android.graphics.Bitmap
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerContext
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.model.AppError

/** A picture of a photo, and whether it is the one asked for or another size that was kept (offline). */
class ViewerPicture(val bitmap: Bitmap, val isExact: Boolean)

/** Where the viewer's pictures come from: the app's image pipeline. Fails with an exception when there is none. */
fun interface ViewerPictures {
  /** [side]: the shorter side it is drawn at, in pixels. */
  suspend fun load(photo: AssetDetails, purpose: ImagePurpose, side: Int): ViewerPicture
}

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
 * What the app does for the viewer. Rights are appendix B's (`viewerBar`, `viewerMenu`), from [context]; [handles] says which of
 * them a slice has built yet, so that the rest is hidden rather than dead.
 */
interface ViewerActions {
  fun context(photo: AssetDetails, origin: ViewerOrigin): ViewerContext

  fun handles(action: ViewerAction): Boolean

  fun handles(button: ViewerButton): Boolean

  /** This kind of photo has an editor on this server (slice 22). */
  fun mayEdit(photo: AssetDetails): Boolean = false

  /** Whether favorites are the viewer's own for any photo, or only for their own photos. */
  fun mayFavorite(photo: AssetDetails, origin: ViewerOrigin): Boolean

  suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome

  /** Entries under Add (appendix B: archive and lock sit there in the viewer). */
  fun addEntries(context: ViewerContext): List<ViewerAction> =
    listOf(ViewerAction.Archive, ViewerAction.Unarchive, ViewerAction.MoveToLockedFolder).filter { handles(it) && de.opennoodle.gallery.core.api.isShown(it, context) }

  object None : ViewerActions {
    override fun context(photo: AssetDetails, origin: ViewerOrigin) = ViewerContext(de.opennoodle.gallery.core.api.AssetFacts(photo.ref, photo.owner), null, origin)
    override fun handles(action: ViewerAction) = false
    override fun handles(button: ViewerButton) = false
    override fun mayFavorite(photo: AssetDetails, origin: ViewerOrigin) = false
    override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome = ActOutcome.Done
  }
}
