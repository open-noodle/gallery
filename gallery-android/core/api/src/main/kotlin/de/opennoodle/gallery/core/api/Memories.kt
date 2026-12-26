package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.ServerText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.Instant
import java.time.LocalDate
import java.util.Base64

// Memories. They sync for their owner only, so the server's list comes first: it also has those made of photos somebody shares.
// Times are epoch milliseconds.

enum class MemoryKind {
  OnThisDay, Birthday, Rule,

  /** Of a later server. Its photos are shown all the same. */
  Other;

  companion object {
    fun of(wire: String?): MemoryKind = when (wire) {
      // The database's own name for it is the second.
      "on_this_day", "onThisDay" -> OnThisDay
      "birthday" -> Birthday
      "rule" -> Rule
      else -> Other
    }
  }
}

/**
 * What a memory is about. The server stores facts and no sentence, which would be in one language for good; the title is made of them
 * where it is shown. One an older server has made a [title] of keeps it.
 */
@Serializable
data class MemoryFacts(
  val kind: MemoryKind,
  val year: Int? = null,
  val personName: String? = null,
  val rule: String? = null,
  val title: String? = null,
  val texts: Map<String, String> = emptyMap(),
  val numbers: Map<String, Int> = emptyMap(),
) {
  /** The year it is the recap of. Null for every other memory. */
  val recapYear: Int? get() = if (kind == MemoryKind.Rule && rule == "year_recap") numbers["year"] else null

  companion object {
    /** [data] is what the server wrote, whichever way it came. */
    fun of(type: String?, data: JsonObject): MemoryFacts {
      val context = (data["context"] as? JsonObject).orEmpty()
      return MemoryFacts(
        MemoryKind.of(type), data["year"].number(), data["personName"].text(), data["ruleId"].text(), data["title"].text(),
        context.entries.take(MOST).mapNotNull { (name, value) -> value.text()?.let { name to it } }.toMap(),
        context.entries.take(MOST).mapNotNull { (name, value) -> value.number()?.let { name to it } }.toMap(),
      )
    }

    private fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.let { ServerText.line(it.content) }?.ifEmpty { null }

    private fun JsonElement?.number() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.let { it.intOrNull ?: it.content.toDoubleOrNull()?.toInt() }

    private const val MOST = 50
  }
}

/** A photo as the server named it beside its memory: enough to show it before, or without, it being synced. */
@Serializable
data class ServerMemoryPhoto(
  val id: RemoteId,
  val owner: RemoteId,
  val isVideo: Boolean = false,
  val name: String = "",
  val createdAt: Long = 0,
  val localDateTime: Long? = null,
  val width: Int? = null,
  val height: Int? = null,
  val durationMs: Long? = null,
  val isFavorite: Boolean = false,
  val isEdited: Boolean = false,
  val motionVideo: RemoteId? = null,
  val thumbHash: String? = null,
  val city: String? = null,
) {
  fun details() = AssetDetails(
    // No row of the database has a high half of its own: the two never meet.
    AssetRef(RowKey(id.high, id.low), id), owner, if (isVideo) AssetKind.Video else AssetKind.Image, name, createdAt, localDateTime, width, height, durationMs,
    isFavorite, isEdited, motionVideo, isMotion = motionVideo != null, isAnimated = !isVideo && motionVideo == null && (durationMs ?: 0) > 0,
    AssetVisibility.Timeline, deletedAt = null, uploadedAt = null, stack = null, library = null,
    thumbHash?.let { text -> runCatching { Base64.getDecoder().decode(text) }.getOrNull() }, deviceVersion = null, orientation = 0,
  )
}

@Serializable
data class ServerMemory(
  val id: RemoteId,
  val owner: RemoteId,
  val facts: MemoryFacts,
  val isSaved: Boolean = false,
  val memoryAt: Long = 0,
  val showAt: Long? = null,
  val hideAt: Long? = null,
  val photos: List<ServerMemoryPhoto> = emptyList(),
  val seenAt: Long? = null,
)

/** The lane as it was asked for on [day]. */
@Serializable
data class ServerLane(val day: Long, val memories: List<ServerMemory>)

/** [pages] of the server's were read, and it has [total] rows. A page may bring less than fits: what the viewer does not want or may not see is left out. */
@Serializable
data class ServerMemories(val memories: List<ServerMemory>, val pages: Int, val total: Int? = null)

/** What only the server knows of memories. */
interface MemoryLists {
  /** Of the day it is read on. */
  val lane: ServerList<ServerLane>

  /** In pages. [saved]: only those. */
  fun all(saved: Boolean): ServerList<ServerMemories>

  /** Changes what is given of a memory of the viewer's own. Null when the server has accepted it. */
  suspend fun change(id: RemoteId, isSaved: Boolean? = null, seenAt: Instant? = null): AppError?

  companion object {
    const val TOPIC = "memories"
  }
}

class MemoryPhoto(val details: AssetDetails, val city: String? = null) {
  val id: RemoteId get() = details.ref.remote!!

  internal fun isSame(other: MemoryPhoto) = city == other.city && id == other.id && details.ref.row == other.details.ref.row && details.ref.device == other.details.ref.device &&
    details.isFavorite == other.details.isFavorite && details.contentVersion == other.details.contentVersion && details.kind == other.details.kind &&
    details.width == other.details.width && details.height == other.details.height && details.createdAt == other.details.createdAt &&
    details.localDateTime == other.details.localDateTime && details.durationMs == other.details.durationMs && details.motionVideo == other.details.motionVideo
}

/** Never without a photo. */
class Memory(
  val id: RemoteId,
  val facts: MemoryFacts,
  val isSaved: Boolean,
  /** The day it is about: a date, kept as its midnight in UTC. */
  val memoryAt: Long,
  val photos: List<MemoryPhoto>,
  /** The first day it is shown, kept the same way. */
  val showAt: Long? = null,
  /** It was opened, on any device. Only a year recap is ever said to be. */
  val isSeen: Boolean = false,
) {
  init {
    require(photos.isNotEmpty())
  }

  val cover: MemoryPhoto get() = photos.first()

  fun isSame(other: Memory) = id == other.id && facts == other.facts && isSaved == other.isSaved && memoryAt == other.memoryAt &&
    showAt == other.showAt && isSeen == other.isSeen && photos.size == other.photos.size && photos.indices.all { photos[it].isSame(other.photos[it]) }
}

/**
 * A year recap comes before every other memory until it is opened, for up to a week: the server's rule, which the web and both apps
 * have too. Its first day is a date, so it is the viewer's day that counts.
 */
fun Memory.isNewRecap(day: LocalDate): Boolean {
  val since = showAt?.let { day.toEpochDay() - Math.floorDiv(it, DAY_MS) } ?: return false
  return facts.recapYear != null && !isSeen && since in 0 until 7
}

/** A new year recap first, and the others as they were. */
fun List<Memory>.newRecapFirst(day: LocalDate): List<Memory> = sortedByDescending { it.isNewRecap(day) }

/** [memories] is null while nothing is known. */
class MemoryPage(
  val memories: List<Memory>? = null,
  /** They are the owner's alone, as they were synced: the server could not be asked. */
  val isLocal: Boolean = false,
  val isRefreshing: Boolean = false,
  val error: AppError? = null,
  val hasMore: Boolean = false,
)

interface Memories {
  /** The user wants them. Until it is known they do: that is the server's default. */
  val isOn: Flow<Boolean>

  /**
   * Today's. As the server has them, also those made of photos shared with the viewer; without it what it said today, or what was
   * synced of the viewer's own, or at last what it said last. Null while nothing is known.
   */
  val lane: Flow<List<Memory>?>

  /** Everything there is. */
  fun all(saved: Boolean): Flow<MemoryPage>

  suspend fun loadMore(saved: Boolean): AppError?

  /** The user asks. */
  suspend fun refresh(saved: Boolean): AppError?

  /** One that was synced: a link is never about somebody else's. Null when it is not here. */
  suspend fun one(id: RemoteId): Memory?

  /** Those of [ids] that can be shown now, in their order: after the process ended. */
  suspend fun those(ids: List<RemoteId>): List<Memory>

  /** What is shown may be out of date. */
  fun again()

  /** A year recap was opened: from now on it is a memory like the others. Only the server keeps that, so without it nothing happens. */
  suspend fun markSeen(id: RemoteId)

  /** Saved ones stay when their days are over. Null when the server has accepted it. */
  suspend fun setSaved(id: RemoteId, on: Boolean): AppError?

  object None : Memories {
    override val isOn = flowOf(false)
    override val lane = flowOf(emptyList<Memory>())
    override fun all(saved: Boolean) = flowOf(MemoryPage(emptyList()))
    override suspend fun loadMore(saved: Boolean): AppError? = null
    override suspend fun refresh(saved: Boolean): AppError? = null
    override suspend fun one(id: RemoteId): Memory? = null
    override suspend fun those(ids: List<RemoteId>): List<Memory> = emptyList()
    override fun again() = Unit
    override suspend fun markSeen(id: RemoteId) = Unit
    override suspend fun setSaved(id: RemoteId, on: Boolean): AppError? = null
  }
}

/** The viewer's own, as synced. */
class SyncedMemory(
  val id: RemoteId,
  val facts: MemoryFacts,
  val isSaved: Boolean,
  val memoryAt: Long,
  val photos: List<RemoteId>,
  val showAt: Long? = null,
  val isSeen: Boolean = false,
)

/** What is known here of the photos of memories. */
class KnownPhotos(val shown: Map<RemoteId, MemoryPhoto>, /** Locked, archived, hidden or in the trash since. */ val gone: Set<RemoteId>) {
  fun memory(of: ServerMemory): Memory? {
    val photos = of.photos.mapNotNull { photo -> if (photo.id in gone) null else shown[photo.id] ?: MemoryPhoto(photo.details(), photo.city) }
    return if (photos.isEmpty()) null else Memory(of.id, of.facts, of.isSaved, of.memoryAt, photos, of.showAt, of.seenAt != null)
  }

  fun memory(of: SyncedMemory): Memory? {
    val photos = of.photos.mapNotNull(shown::get)
    return if (photos.isEmpty()) null else Memory(of.id, of.facts, of.isSaved, of.memoryAt, photos, of.showAt, of.isSeen)
  }
}

/**
 * What the lane shows: what the server said of [today], else what was [synced] for it and those of the last answer that still
 * last, which somebody else's photos may be in. What the server said of another day is shown when it [hasFailed] to say more and there
 * is nothing else. Null while nothing is known.
 */
fun laneOf(said: ServerLane?, hasFailed: Boolean, today: LocalDate, synced: List<SyncedMemory>): LaneSource? {
  if (said != null && said.day == today.toEpochDay()) return LaneSource(said.memories)
  val still = said?.memories.orEmpty().filter { it.isShownOn(today) && synced.none { one -> one.id == it.id } }
  if (synced.isNotEmpty() || still.isNotEmpty()) return LaneSource(still, synced)
  return if (!hasFailed) null else LaneSource(said?.memories.orEmpty())
}

class LaneSource(val said: List<ServerMemory>, val synced: List<SyncedMemory> = emptyList()) {
  val photos: List<RemoteId> get() = said.flatMap { one -> one.photos.map { it.id } } + synced.flatMap { it.photos }

  fun memories(known: KnownPhotos): List<Memory> = synced.mapNotNull(known::memory) + said.mapNotNull(known::memory)
}

/** Midnight UTC of the viewer's day, as Flutter and the server compare it. Without an end it does not end. */
fun ServerMemory.isShownOn(day: LocalDate): Boolean {
  val midnight = midnight(day)
  return (showAt ?: midnight) <= midnight && (hideAt ?: midnight) >= midnight
}

fun midnight(day: LocalDate): Long = day.toEpochDay() * DAY_MS

private const val DAY_MS = 86_400_000L
