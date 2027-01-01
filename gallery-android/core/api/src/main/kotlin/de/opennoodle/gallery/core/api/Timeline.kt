package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.Serializable

/** What a timeline shows. Serializable, because a screen comes back after the process was killed. */
@Serializable
sealed interface TimelineScope {
  /** The Photos tab. Before anyone signed in, the photos of this phone. */
  @Serializable
  data class Main(val view: LibraryView = LibraryView.Both) : TimelineScope

  /** The viewer's favorites, whoever's photos they are. */
  @Serializable
  data object Favorites : TimelineScope

  @Serializable
  data object Archive : TimelineScope

  @Serializable
  data object Trash : TimelineScope

  @Serializable
  data object Videos : TimelineScope

  /** The viewer's own photos in the order of their upload. */
  @Serializable
  data object RecentlyAdded : TimelineScope

  @Serializable
  data object RecentlyTaken : TimelineScope

  @Serializable
  data class Album(val album: RemoteId) : TimelineScope

  @Serializable
  data class Space(val space: RemoteId) : TimelineScope

  /** One album of a space, also where the space leaves it out of its photos. */
  @Serializable
  data class SpaceAlbum(val space: RemoteId, val album: RemoteId) : TimelineScope

  /** A person of the viewer's own. People of a space are [RemoteAssets] the server named. */
  @Serializable
  data class Person(val person: RemoteId) : TimelineScope

  @Serializable
  data class Place(val city: String) : TimelineScope

  /**
   * What lies within [bounds] of a map that shows [filter]. [places]: only what was taken in one of these cities or countries, as the
   * map's search found them; null: wherever it was taken.
   */
  @Serializable
  data class Map(val bounds: GeoBounds, val filter: MapFilter = MapFilter(), val places: Set<String>? = null) : TimelineScope

  @Serializable
  data class Partner(val user: RemoteId) : TimelineScope

  /** A bucket of the media store, whether it is chosen for backup or not. */
  @Serializable
  data class DeviceAlbum(val volume: String, val bucketId: String) : TimelineScope

  /** Those of [assets] that are here, by day: the newest first, unless [oldestFirst]. */
  @Serializable
  data class RemoteAssets(val assets: List<RemoteId>, val oldestFirst: Boolean = false) : TimelineScope

  /** The viewer's locked photos, while the locked folder is open ([de.opennoodle.gallery.core.model.Capability.LockedFolder]). */
  @Serializable
  data object Locked : TimelineScope

  /** What a [TimelineProvider] shows: a search, a memory, a folder. */
  @Serializable
  data class Other(val kind: String, val argument: String) : TimelineScope
}

enum class TimelineCapability {
  /** Ordered by day: headings, Years and Months, the scrubber. */
  Days,

  /** Photos may be on this phone only. */
  DevicePhotos,

  /** [TimelineSource.loadMore] brings more. */
  LoadsMore,
}

sealed interface TimelineState {
  /** Nothing was read yet, or the account changed. */
  data object Loading : TimelineState

  class Ready(val snapshot: IndexSnapshot) : TimelineState

  /** The index cannot be read. What was shown before is gone, not empty. */
  class Failed(val cause: Throwable) : TimelineState
}

/** What became of a row that was shown. */
sealed interface RowChange {
  /** The photo of [ref] is on the server now. The row is the same one. */
  data class Merged(val ref: AssetRef) : RowChange

  /** The photo of [from] turned out to be [ref], which is in the timeline too. */
  data class Continued(val from: RowKey, val ref: AssetRef) : RowChange

  data class Gone(val row: RowKey) : RowChange
}

enum class AssetKind { Image, Video, Other }

enum class AssetVisibility { Timeline, Archive, Hidden, Locked }

/** What a tile's picture, badges and the viewer need beyond the index. Sizes are the server's, or the device file's. */
class AssetDetails(
  val ref: AssetRef,
  /** Null for what is only on this phone. */
  val owner: RemoteId?,
  val kind: AssetKind,
  val name: String,
  val createdAt: Long,
  /** Wall clock of where it was taken, as if it were UTC. Null where only the instant is known. */
  val localDateTime: Long?,
  val width: Int?,
  val height: Int?,
  val durationMs: Long?,
  val isFavorite: Boolean,
  val isEdited: Boolean,
  /** A live photo: the server's moving part, or a device file that has one inside. */
  val motionVideo: RemoteId?,
  val isMotion: Boolean,
  val isAnimated: Boolean,
  val visibility: AssetVisibility?,
  val deletedAt: Long?,
  val uploadedAt: Long?,
  val stack: RemoteId?,
  val library: RemoteId?,
  val thumbHash: ByteArray?,
  /** Version of the device file's content. Null without a device file. */
  val deviceVersion: Long?,
  /** Degrees the device file is turned by, as the media store has it. */
  val orientation: Int,
  /** A model picked it (`specs/2026-12-27-ai-stars-design.md`): the same for everybody, and no favorite. */
  val isAiStarred: Boolean = false,
) {
  /**
   * Changes whenever the picture does, and stays when only a flag does. What is drawn or kept belongs to ([ref], this), never
   * to a position.
   */
  val contentVersion: Long get() = (thumbHash?.contentHashCode() ?: 0) * 31L + (deviceVersion ?: 0) * 1_000_003L + if (isEdited) 1 else 0

  /** The same photo, with the name and size [file] has where this has none. */
  internal fun withFile(file: AssetDetails): AssetDetails {
    val isSized = width != null && height != null
    return AssetDetails(
      ref, owner, kind, name.ifEmpty { file.name }, createdAt, localDateTime, if (isSized) width else file.width, if (isSized) height else file.height, durationMs,
      isFavorite, isEdited, motionVideo, isMotion, isAnimated, visibility, deletedAt, uploadedAt, stack, library, thumbHash, deviceVersion, orientation, isAiStarred,
    )
  }
}

/** What a tile is marked with and its flags do not say. */
class TileMarks(
  val row: RowKey,
  /** Of a video. */
  val durationMs: Long?,
  /** A still that moves. */
  val isAnimated: Boolean,
  /** Photos of its stack that may be shown, itself included. 0 without one. */
  val stackCount: Int,
  /** Of the viewer's spaces, how many the photo is in, by any of the three ways in, hidden from the timeline or not. */
  val spaces: Int,
  /** The color of the space, when there is one. Null where it has none. */
  val spaceColor: String?,
)

/**
 * One timeline. Nothing is read while nobody collects [state]; what was shown last is kept until [close], which whoever opened
 * it calls in the end.
 */
interface TimelineSource : AutoCloseable {
  val scope: TimelineScope
  val capabilities: Set<TimelineCapability>

  val state: StateFlow<TimelineState>

  /** What became of rows between the snapshots this collector saw. Follow it, or ask [IndexSnapshot.successors]. */
  val changes: Flow<RowChange>

  /** Of those of [rows] that are still here, in their order. Never a locked photo, but in [TimelineScope.Locked], which has no others. */
  suspend fun details(rows: Collection<RowKey>): List<AssetDetails>

  /** The photos of [stack] that may be shown: its cover first, then the others from the oldest. Never a locked or trashed one. */
  suspend fun stack(stack: RemoteId): List<AssetDetails> = emptyList()

  /** Of those of [rows] that are here, now and after everything that changes them. Never of a locked photo. */
  fun marks(rows: List<RowKey>): Flow<List<TileMarks>> = emptyFlow()

  /** The user asks: what changed is read at once. */
  fun refresh()

  suspend fun loadMore() = Unit

  override fun close() = Unit
}

/** What is stored of one photo in one place, under the names the app uses. In English, like the log. */
class StoredFacts(val place: StoredIn, val facts: List<Pair<String, String?>>)

enum class StoredIn { Device, Server }

/** [own] is the photo itself, on the phone, the server or both. [matching] are others with its bytes. */
class Inspected(val name: String, val hasChecksum: Boolean, val own: List<StoredFacts>, val matching: List<StoredFacts>)

interface TimelinePort {
  /** Null when nothing shows this [scope] yet. */
  fun open(scope: TimelineScope): TimelineSource?

  /** One of the viewer's spaces is on their timeline, so that Both, Personal and Spaces differ. */
  val hasTimelineSpace: Flow<Boolean> get() = flowOf(false)

  /** The row of a server's photo, to find it in a timeline. Null when it is not here. */
  suspend fun rowOf(asset: RemoteId): RowKey?

  /** Where a link to a server's photo leads. */
  suspend fun linked(asset: RemoteId): LinkedPhoto = rowOf(asset)?.let { LinkedPhoto.Shown(it) } ?: LinkedPhoto.NotHere

  /** For whoever looks into a problem. Null when it is not here, or locked; a locked photo is not among the others either. */
  suspend fun inspect(row: RowKey): Inspected? = null
}

/** What a link to a server's photo finds here. */
sealed interface LinkedPhoto {
  /** Among the photos of the timeline or the archive, the viewer's or others'. */
  data class Shown(val row: RowKey) : LinkedPhoto

  /** In the viewer's own trash, where it opens. */
  data class Trashed(val row: RowKey) : LinkedPhoto

  /** Not synced, not to be seen, or locked: a link says nothing of which. A locked photo opens in the locked folder alone. */
  data object NotHere : LinkedPhoto
}

/** Shows what is not in the database: server search, memories, folders. */
fun interface TimelineProvider {
  fun open(scope: TimelineScope.Other): TimelineSource?
}
