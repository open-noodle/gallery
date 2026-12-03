package de.opennoodle.gallery.core.model

/** What a server can do. Later slices add theirs; a name the server does not declare is simply not here. */
enum class Capability {
  SharedSpaces, SpaceAlbums, Trash, SmartSearch, Map, Memories, DeclaredSyncTypes,

  /** A favorite is the viewer's own, for any photo they see. */
  ViewerFavorites,

  /** Editors of an album may change its name and date. */
  AlbumEditors,

  SpaceAlbumFolders,

  /** A member may keep an album of a space out of their own timeline. */
  SpaceAlbumHiding,

  /** A link made from a space covers what other members brought. */
  SpaceLinks,

  /** A smaller copy of each video, for mobile data. */
  DataSaverVideo,

  /** Photos that only a PIN shows. */
  LockedFolder,

  /** Photos with a depth map may be seen in depth (Spatial Scene); the administrator turns it on and off. */
  SpatialScene,

  /** Crop, rotate and mirror on the server (`/assets/{id}/edits`), from Immich 2.6.0. */
  AssetEdits,
}

/**
 * Absent means "no" and "not known yet" alike, so a control is hidden until the server says otherwise. [loaded] tells the
 * two apart for screens that must not call a feature unsupported while it is still being read.
 */
data class Capabilities(private val available: Set<Capability> = emptySet(), val loaded: Boolean = false) {
  operator fun contains(capability: Capability): Boolean = capability in available

  companion object {
    val Unknown = Capabilities()
  }
}

enum class SpaceRole {
  Viewer, Editor, Owner;

  companion object {
    /** Null, which no policy grants anything to, for a role this version does not know. */
    fun of(wire: String?): SpaceRole? = when (wire) {
      "viewer" -> Viewer
      "editor" -> Editor
      "owner" -> Owner
      else -> null
    }
  }
}

enum class AlbumRole {
  Viewer, Editor, Owner;

  companion object {
    /** Null, which no policy grants anything to, for a role this version does not know. */
    fun of(wire: String?): AlbumRole? = when (wire) {
      "viewer" -> Viewer
      "editor" -> Editor
      "owner" -> Owner
      else -> null
    }
  }
}

/** What this viewer may do in one scope. The rules per action arrive with their slices (appendix B). */
data class Policy(val spaceRole: SpaceRole? = null, val readOnly: Boolean = false) {
  val canEditSpace: Boolean get() = !readOnly && (spaceRole == SpaceRole.Editor || spaceRole == SpaceRole.Owner)
  val canManageSpace: Boolean get() = !readOnly && spaceRole == SpaceRole.Owner

  // Read-only mode, for handing the phone to somebody: photos can be looked at and nothing else.
  val canSelect: Boolean get() = !readOnly
  val canAct: Boolean get() = !readOnly
  val canSearch: Boolean get() = !readOnly

  fun canOpen(tab: Tab): Boolean = !readOnly || tab == Tab.Photos

  companion object {
    val Denied = Policy()
  }
}
