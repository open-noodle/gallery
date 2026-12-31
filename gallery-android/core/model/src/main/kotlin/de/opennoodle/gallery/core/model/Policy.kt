package de.opennoodle.gallery.core.model

/** What kind of server it is. The number does not say: Immich counts towards the numbers Gallery began with. */
enum class ServerKind {
  /** What it says about itself has not been read. Not the same as [Stock]. */
  Unknown,
  Stock,
  Gallery,
  ;

  companion object {
    /**
     * By what only a Gallery sends in `/server/features`: the sync types it knows (from 5.2.3), or whether it counts people (from
     * 4.56.0; an older one is taken for a stock Immich). Whatever the value, an empty list and false too. [wasRead]: the features are here (`fixtures/server_facts`).
     */
    fun of(wasRead: Boolean, syncRequestTypes: Set<String>?, peopleStatistics: Boolean?): ServerKind = when {
      !wasRead -> Unknown
      syncRequestTypes != null || peopleStatistics != null -> Gallery
      else -> Stock
    }
  }
}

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

  /** An album's owner pins it to the top of the list: Immich 4's feature level 4, which also brings `AlbumsV3`. */
  AlbumPinning,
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

/** What this viewer may do. A space's rules are the collection policy's. */
data class Policy(val readOnly: Boolean = false) {
  // Read-only mode, for handing the phone to somebody: photos can be looked at and nothing else.
  val canSelect: Boolean get() = !readOnly
  val canAct: Boolean get() = !readOnly
  val canSearch: Boolean get() = !readOnly

  fun canOpen(tab: Tab): Boolean = !readOnly || tab == Tab.Photos

  companion object {
    val Denied = Policy()
  }
}
