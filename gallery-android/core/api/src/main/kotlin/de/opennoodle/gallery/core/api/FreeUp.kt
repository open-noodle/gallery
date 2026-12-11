package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

// Free up space (slice 33, `cleanup.service.dart`): photos and videos of this phone that the user's server has go to the phone's
// trash, to make room. The user chooses what stays; each copy is read again and the server asked again just before it goes
// (`DeviceDeletion.check`), and Android asks first, at most 2,000 at a time.

/** Which kind always stays on the phone. */
@Serializable
enum class FreeUpKeep { None, Photos, Videos }

/**
 * What stays (`getRemovalCandidates`). Only files taken at or before [before] (milliseconds) may go; favorites stay while
 * [keepFavorites], whether the phone or the server calls them so; files of [keptAlbums] stay.
 */
data class FreeUpRules(
  val before: Long,
  val keepFavorites: Boolean = true,
  val keep: FreeUpKeep = FreeUpKeep.None,
  val keptAlbums: Set<DeviceAlbumId> = emptySet(),
)

/** A file that may go: the user's server has its bytes, as last hashed here, in a photo of theirs out of its trash. */
class FreeUpPhoto(val device: DeviceKey, val row: RowKey, val name: String, val createdAt: Long, val bytes: Long, val isVideo: Boolean)

/** What a scan found. [notOnServer]: files the rules let go but whose bytes the server lacks, which stay. */
data class FreeUpScan(val photos: List<FreeUpPhoto> = emptyList(), val notOnServer: Int = 0) {
  val bytes: Long get() = photos.sumOf { it.bytes }
}

/** The files of this phone that may go under [FreeUpRules], for whoever is signed in. Null until a complete sync says what the server has. */
fun interface FreeUpSource {
  suspend fun scan(rules: FreeUpRules): FreeUpScan?
}

/** [deleted] went to the phone's trash and took [bytes]; [kept] stayed; [declined]: the user said no to Android's question. */
data class FreeUpOutcome(val deleted: Int = 0, val bytes: Long = 0, val kept: Int = 0, val declined: Boolean = false, val failed: Boolean = false)

object FreeUpRemoval {
  /** The most one question of Android's covers (`CleanupService._deleteBatchSize` on Android). */
  const val BATCH = 2_000

  /**
   * Checks and removes [photos] [batch] at a time, each batch its own question of Android's. Declining one stops: what was not
   * asked about stays. [progress] hears how many were handled.
   */
  suspend fun remove(photos: List<FreeUpPhoto>, deletion: DeviceDeletion, batch: Int = BATCH, progress: (Int) -> Unit = {}): FreeUpOutcome {
    if (photos.isEmpty()) return FreeUpOutcome()
    if (!deletion.isAllowed) return FreeUpOutcome(kept = photos.size)
    val sizes = photos.associate { it.device to it.bytes }
    var deleted = 0
    var bytes = 0L
    var handled = 0
    val parts = photos.map { it.device }.distinct().chunked(batch)
    for (part in parts) {
      val done = try {
        deletion.remove(deletion.check(part), trash = true)
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        return FreeUpOutcome(deleted, bytes, photos.size - deleted, failed = true)
      }
      deleted += done.deleted.size
      bytes += done.deleted.sumOf { sizes[it] ?: 0 }
      handled += part.size
      progress(handled)
      if (done.declined) return FreeUpOutcome(deleted, bytes, photos.size - deleted, declined = true)
      if (done.failure != null) return FreeUpOutcome(deleted, bytes, photos.size - deleted, failed = true)
    }
    return FreeUpOutcome(deleted, bytes, photos.size - deleted)
  }

  /**
   * Albums of messaging apps keep their photos the first time albums are known (`getDefaultKeepAlbumIds`). By whole words: Flutter
   * looks for the letters anywhere, so "Online" and "Deadline" count as the app LINE.
   */
  private val MESSAGING = setOf("whatsapp", "telegram", "signal", "messenger", "viber", "wechat", "line")

  fun messagingAlbums(albums: List<DeviceAlbum>): Set<DeviceAlbumId> = albums.filter { album ->
    album.name?.lowercase()?.split(Regex("[^\\p{L}\\p{N}]+"))?.any { it in MESSAGING } == true
  }.mapTo(LinkedHashSet()) { it.id }
}
