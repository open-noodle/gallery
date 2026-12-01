package de.opennoodle.gallery.core.model

import kotlinx.serialization.Serializable

/** Destinations, saved as ids so a back stack survives process death. Later slices add theirs. */
@Serializable
sealed interface Route {
  @Serializable
  data object Connect : Route

  @Serializable
  data object Settings : Route

  @Serializable
  data object LanguageSettings : Route

  @Serializable
  data object PreferenceSettings : Route

  @Serializable
  data object AdvancedSettings : Route

  @Serializable
  data class HeaderSettings(val origin: String) : Route

  @Serializable
  data object Logs : Route

  @Serializable
  data object Licenses : Route

  /** What the app knows of this phone's photos, as it is, for whoever looks into a problem. */
  @Serializable
  data object DeviceIndex : Route

  @Serializable
  data object Backup : Route

  @Serializable
  data object BackupAlbums : Route

  @Serializable
  data object BackupOptions : Route

  @Serializable
  data object BackupVerify : Route

  /** A part of what is not simply backed up, by its name; one this version does not have leads nowhere. */
  @Serializable
  data class BackupPhotos(val group: String) : Route

  /** The same of the last time every photo was checked. */
  @Serializable
  data class BackupChecked(val group: String) : Route

  @Serializable
  data object NotificationSettings : Route

  /** Photos of a folder of this phone. */
  @Serializable
  data class DeviceAlbum(val volume: String, val bucketId: String) : Route

  /** [album] carries the likes and comments of an album link. */
  @Serializable
  data class Asset(val id: RemoteId, val album: RemoteId? = null) : Route

  @Serializable
  data class Album(val id: RemoteId) : Route

  @Serializable
  data class AlbumActivity(val album: RemoteId) : Route

  @Serializable
  data class Space(val id: RemoteId) : Route

  /** Everybody: the viewer's own people and those of the spaces in their timeline. */
  @Serializable
  data object People : Route

  @Serializable
  data class SpacePeople(val space: RemoteId) : Route

  /** With a [space], the person that space knows by this id. A link has none, and may mean either. */
  @Serializable
  data class Person(val id: RemoteId, val space: RemoteId? = null) : Route

  /** Null [id] is today's lane. */
  @Serializable
  data class Memory(val id: RemoteId? = null) : Route

  companion object {
    /** Pages of the settings, which a wide window shows beside their list. */
    val sections: Set<Route> = setOf(PreferenceSettings, BackupOptions, NotificationSettings, LanguageSettings, AdvancedSettings, DeviceIndex, Logs)
  }
}
