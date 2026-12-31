package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.isEditableStill
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerKind
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerVersion

/**
 * Which of the editor's tools a server has. Crop, rotate and mirror are Immich's from 2.6.0 (`syncAssetEditsV1`, as the Flutter app
 * decides), or wherever the server declares `AssetEditsV1`. Trims are Gallery's from the first candidate of 5.9.0 and colours from the
 * second: an older Gallery stored a trim as an action of `asset_edit`, which apps that cannot decode it fail their sync on, so it is
 * never sent one. Unknown: none. `fixtures/server_facts` holds both apps to it.
 */
data class EditorServer(
  val transforms: Boolean = false, val adjust: Boolean = false, val trim: Boolean = false,
  /** Which photos of others the viewer may edit is asked of it (`POST /assets/editable`), from 5.8.0. */
  val othersPhotos: Boolean = false,
) {
  companion object {
    val None = EditorServer()

    fun of(facts: ServerFacts): EditorServer {
      val version = facts.version ?: return None
      val features = facts.features ?: return None
      val transforms = features.syncRequestTypes?.contains("AssetEditsV1") ?: (version >= ServerVersion(2, 6, 0))
      fun since(release: ServerVersion) = facts.kind == ServerKind.Gallery && version >= release
      return EditorServer(
        transforms, adjust = transforms && since(ServerVersion(5, 9, 0, 1)), trim = since(ServerVersion(5, 9, 0, 0)), othersPhotos = since(ServerVersion(5, 8, 0)),
      )
    }
  }
}

/** What the editor offers for one photo. */
data class EditTools(val transforms: Boolean = false, val adjust: Boolean = false, val trim: Boolean = false) {
  val any: Boolean get() = transforms || adjust || trim
  val isVideo: Boolean get() = trim

  companion object {
    /**
     * The owner's photos, and those of others where the server says so ([serverSays], of `POST /assets/editable`): a space's owners and
     * editors edit its members' photos. No answer is no, and it is asked for only where a yes would give a tool. On the server, out of the trash and the locked folder.
     * Stills only, as the server allows (`AssetService.editAsset`): not a live photo, a GIF, an SVG or a panorama it knows by its
     * name. A video of two seconds or more is trimmed. Null: no editor at all.
     */
    fun of(photo: AssetDetails, viewer: RemoteId?, server: EditorServer, serverSays: () -> Boolean? = { null }): EditTools? {
      if (photo.ref.remote == null || viewer == null || photo.owner == null) return null
      if (photo.owner != viewer && !server.othersPhotos) return null
      if (photo.deletedAt != null || photo.visibility == AssetVisibility.Locked) return null
      val tools = when (photo.kind) {
        AssetKind.Image -> {
          val still = photo.isEditableStill
          EditTools(transforms = still && server.transforms, adjust = still && server.adjust)
        }
        AssetKind.Video -> EditTools(trim = server.trim && (photo.durationMs ?: 0) >= Trim.MIN_LENGTH_MS && !photo.isMotion)
        AssetKind.Other -> EditTools()
      }
      return tools.takeIf { it.any && (photo.owner == viewer || serverSays() == true) }
    }
  }
}
