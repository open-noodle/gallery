package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.isEditableStill
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerVersion

/**
 * Which of the editor's tools a server has. Crop, rotate and mirror are Immich's from 2.6.0 (`syncAssetEditsV1`, as the Flutter app
 * decides), or wherever the server declares `AssetEditsV1`. Colours and trims are Gallery's from 5.11.1: an older Gallery stored a
 * trim as an action of `asset_edit`, which apps that cannot decode it fail their sync on, so it is never sent one. Unknown: none.
 */
data class EditorServer(
  val transforms: Boolean = false, val adjust: Boolean = false, val trim: Boolean = false,
  /** It makes a new photo of another one's edits, and says so itself. */
  val copies: Boolean = false,
) {
  companion object {
    val None = EditorServer()

    fun of(facts: ServerFacts): EditorServer {
      val version = facts.version ?: return None
      val features = facts.features ?: return None
      val transforms = features.syncRequestTypes?.contains("AssetEditsV1") ?: (version >= ServerVersion(2, 6, 0))
      val gallery = !facts.isStockImmich && version >= SIDE_TABLES
      return EditorServer(transforms, adjust = transforms && gallery, trim = gallery, copies = transforms && gallery && features.editCopy == true)
    }

    /** The release that moved trims out of `asset_edit` (`asset_video_trim`) and brought colours (`asset_image_adjust`). */
    val SIDE_TABLES = ServerVersion(5, 11, 1)
  }
}

/** What the editor offers for one photo. */
data class EditTools(
  val transforms: Boolean = false, val adjust: Boolean = false, val trim: Boolean = false,
  /** Beside saving, what is on the screen can become a photo of its own. */
  val copies: Boolean = false,
) {
  val any: Boolean get() = transforms || adjust || trim
  val isVideo: Boolean get() = trim

  companion object {
    /**
     * Only the owner's photos (edits are of owned photos; `edit_asset.action.dart`), on the server, out of the trash.
     * Stills only, as the server allows (`AssetService.editAsset`): not a live photo, a GIF, an SVG or a panorama it knows by its
     * name. A video of two seconds or more is trimmed. Null: no editor at all.
     */
    fun of(photo: AssetDetails, viewer: RemoteId?, server: EditorServer): EditTools? {
      if (photo.ref.remote == null || viewer == null || photo.owner != viewer) return null
      if (photo.deletedAt != null || photo.visibility == AssetVisibility.Locked) return null
      val tools = when (photo.kind) {
        AssetKind.Image -> {
          val still = photo.isEditableStill
          EditTools(transforms = still && server.transforms, adjust = still && server.adjust, copies = still && server.copies)
        }
        AssetKind.Video -> EditTools(trim = server.trim && (photo.durationMs ?: 0) >= Trim.MIN_LENGTH_MS && !photo.isMotion)
        AssetKind.Other -> EditTools()
      }
      return tools.takeIf { it.any }
    }
  }
}
