package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.hasEditableStill

/** Where a photo is edited (`fixtures/edit_place`, which the iPhone app replays too). */
enum class EditPlace {
  /** Beside the original, which stays: the server draws the edited photo. */
  Server,

  /**
   * On the file of this phone, for a photo the server does not have or while it cannot be reached. What comes out is another photo of
   * the phone; the one it was made of stays as it is.
   */
  Device,
  ;

  companion object {
    /** Null for a photo that is not edited at all. Who may edit on the server is [EditTools.of]'s to say. */
    fun of(photo: AssetDetails, online: Boolean, readOnly: Boolean): EditPlace? {
      if (readOnly || photo.deletedAt != null || photo.visibility == AssetVisibility.Locked) return null
      val hasFile = photo.ref.device != null && photo.hasEditableStill
      if (photo.ref.remote == null) return Device.takeIf { hasFile }
      // The file does not show what was edited on the server.
      return if (!online && hasFile && !photo.isEdited) Device else Server
    }
  }
}
