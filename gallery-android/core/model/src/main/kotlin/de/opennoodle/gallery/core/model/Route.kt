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
  data object PhotoGridSettings : Route

  @Serializable
  data object AdvancedSettings : Route

  @Serializable
  data class HeaderSettings(val origin: String) : Route

  @Serializable
  data object Logs : Route

  @Serializable
  data object Licenses : Route

  /** What the app knows of this phone's photos, as it is, until slice 10 says it in words. */
  @Serializable
  data object DeviceIndex : Route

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
    val sections: Set<Route> = setOf(PreferenceSettings, PhotoGridSettings, LanguageSettings, AdvancedSettings, DeviceIndex, Logs)
  }
}
