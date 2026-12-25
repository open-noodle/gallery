package de.opennoodle.gallery.core.model

import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CreatePhoto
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

  /** How photos and videos are shown one at a time. */
  @Serializable
  data object ViewerSettings : Route

  @Serializable
  data object AdvancedSettings : Route

  @Serializable
  data class HeaderSettings(val origin: String) : Route

  /** Which address of the server is used where. */
  @Serializable
  data object NetworkingSettings : Route

  @Serializable
  data object SyncStatus : Route

  @Serializable
  data object WhatsNew : Route

  /** The places of the bar and their order. */
  @Serializable
  data object BarSettings : Route

  /** Collections as a page, where it is not in the bar: the account sheet leads here. */
  @Serializable
  data object Collections : Route

  /** What is stored of a photo, for whoever looks into a problem. */
  @Serializable
  data class Troubleshoot(val row: RowKey) : Route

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

  /** Photos of this phone that the server has, to the phone's trash to make room. */
  @Serializable
  data object FreeUpSpace : Route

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

  /** [album] carries the likes and comments of an album link; [space]: opened from that space's page, among its photos. */
  @Serializable
  data class Asset(val id: RemoteId, val album: RemoteId? = null, val space: RemoteId? = null) : Route

  @Serializable
  data class Album(val id: RemoteId) : Route

  /** Of one photo in it where there is an [asset]. */
  @Serializable
  data class AlbumActivity(val album: RemoteId, val asset: RemoteId? = null) : Route

  @Serializable
  data class Space(val id: RemoteId) : Route

  /** Who is in it, and what each may do. */
  @Serializable
  data class SpaceMembers(val space: RemoteId) : Route

  /** Its albums and folders, at the top or in [folder]: a folder opens a page like this one. */
  @Serializable
  data class SpaceAlbums(val space: RemoteId, val folder: RemoteId? = null) : Route

  /** An album as the space shows it, which may be no album of the viewer's. */
  @Serializable
  data class SpaceAlbum(val space: RemoteId, val album: RemoteId) : Route

  /** The viewer's photos, to put into an [album] or a [space]; one of the two. */
  @Serializable
  data class AddPhotos(val album: RemoteId? = null, val space: RemoteId? = null) : Route

  /** Everybody: the viewer's own people and those of the spaces in their timeline. */
  @Serializable
  data object People : Route

  @Serializable
  data class SpacePeople(val space: RemoteId) : Route

  /** With a [space], the person that space knows by this id. A link has none, and may mean either. */
  @Serializable
  data class Person(val id: RemoteId, val space: RemoteId? = null) : Route

  /** The cities of the viewer's photos. */
  @Serializable
  data object Places : Route

  @Serializable
  data class Place(val city: String) : Route

  /** Near [at], or else wherever there are photos. */
  @Serializable
  data class Map(val at: GeoPoint? = null) : Route

  /** Null [id] is today's lane. */
  @Serializable
  data class Memory(val id: RemoteId? = null) : Route

  /** Every memory there is. */
  @Serializable
  data object Memories : Route

  @Serializable
  data object SharedLinks : Route

  /** A link there is, to change it. */
  @Serializable
  data class SharedLink(val id: RemoteId) : Route

  /** A link to make. */
  @Serializable
  data class NewLink(val of: LinkSource) : Route

  /** Who may see the viewer's photos. */
  @Serializable
  data object Partners : Route

  /** The photos of somebody who shares theirs with the viewer. */
  @Serializable
  data class Partner(val user: RemoteId) : Route

  /** Search over one screen's photos. [scope] is that screen's search scope as it is saved; [state] what it opens with. */
  @Serializable
  data class Search(val scope: String, val state: String = "") : Route

  /** Favorites, the trash and the other lists of Library. */
  @Serializable
  data class Photos(val list: PhotoList) : Route

  /** The folders of this phone that hold photos. */
  @Serializable
  data object DeviceAlbums : Route

  /** A folder of the server's, by its parts joined by `/`; empty is all of them. */
  @Serializable
  data class Folder(val path: String = "") : Route

  /** Library Cleanup's overview: today's rewind, the quick wins, the trash, Your year. */
  @Serializable
  data object Cleanup : Route

  /** The rewind of a date, month*100+day. */
  @Serializable
  data class CleanupRewind(val monthDay: Int) : Route

  /** A cleanup queue, by the server's name for it. One this version does not know leads nowhere. */
  @Serializable
  data class CleanupQueue(val queue: String) : Route

  /** Your year, or one [month] of it. */
  @Serializable
  data class CleanupYear(val month: Int? = null) : Route

  /** Files another app handed over to upload, kept as [batch]. No link leads here: only what another app shares. */
  @Serializable
  data class Incoming(val batch: String) : Route

  /** A file another app asked to be shown, kept as [batch], with the Upload button. Not imported: it goes with the page. */
  @Serializable
  data class OpenedFile(val batch: String) : Route

  /** Photos behind the PIN, or the question for it. No link leads here, and nobody is taken back to what was open. */
  @Serializable
  data object LockedFolder : Route

  /** Something new of the viewer's photos: from a sentence, one of today's memories, or picked by hand. */
  @Serializable
  data object Create : Route

  /** The collage maker. [count] of the [photos] start out on the page; the others are there to choose from. No link leads here. */
  @Serializable
  data class Collage(val photos: List<CreatePhoto>, val title: String = "", val count: Int = CollageMaker.START_COUNT) : Route

  /** The film maker, with these [photos], opened from the creation [suggestion] or by hand. No link leads here. */
  @Serializable
  data class Film(val photos: List<CreatePhoto>, val title: String = "", val suggestion: RemoteId? = null) : Route

  /** Suggestions made of the viewer's new photos, from [focus] on where one was tapped. */
  @Serializable
  data class Creations(val focus: RemoteId? = null) : Route

  /** What is suggested, and when: the rules everybody has and the viewer's own. */
  @Serializable
  data object CreationRules : Route

  companion object {
    /** Pages of the settings, which a wide window shows beside their list. */
    val sections: Set<Route> = setOf(
      PreferenceSettings, PhotoGridSettings, ViewerSettings, BackupOptions, NotificationSettings, LanguageSettings, NetworkingSettings, AdvancedSettings,
      SyncStatus, DeviceIndex, Logs, WhatsNew,
    )
  }
}

/** The lists of Library that are photos of the viewer's, by day. */
@Serializable
enum class PhotoList { Favorites, Videos, RecentlyAdded, RecentlyTaken, Archive, Trash }

/**
 * What a link is made of. [space]: it is made from there, so it covers what the space shows and not only the viewer's own.
 */
@Serializable
sealed interface LinkSource {
  val space: RemoteId?

  /** The last [contributed] of them are other members'. Many lie in [file], and not in what the system keeps for a screen. */
  @Serializable
  data class Photos(val assets: List<RemoteId>, override val space: RemoteId? = null, val contributed: Int = 0, val file: String? = null) : LinkSource

  @Serializable
  data class Album(val album: RemoteId, override val space: RemoteId? = null) : LinkSource
}
