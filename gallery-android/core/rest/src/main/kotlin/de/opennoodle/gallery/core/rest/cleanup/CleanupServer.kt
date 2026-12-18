package de.opennoodle.gallery.core.rest.cleanup

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.bool
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.int
import de.opennoodle.gallery.core.rest.json
import de.opennoodle.gallery.core.rest.rows
import de.opennoodle.gallery.core.rest.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Library Cleanup's cleanups. [wire] is the name the server's queue endpoints use; the rewind has no list and Duplicates no commit
 * (they resolve through upstream's duplicates API).
 */
enum class CleanupQueue(val wire: String) {
  Rewind("rewind"), SpaceHogs("space_hogs"), Bursts("bursts"), Screenshots("screenshots"), Blurry("blurry"), Duplicates("duplicates");

  /** `GET /cleanup/queues/{queue}` pages through it. */
  val isPaged: Boolean get() = this == SpaceHogs || this == Bursts || this == Screenshots || this == Blurry

  /** `POST /cleanup/commit` records decisions under it. */
  val commits: Boolean get() = this != Duplicates

  /** A card is a whole series, not one photo. */
  val isSeries: Boolean get() = this == Bursts || this == Duplicates

  companion object {
    fun of(wire: String?): CleanupQueue? = entries.firstOrNull { it.wire == wire }

    /** The quick wins in the web hub's order (`CleanupQuickWins.svelte`). */
    val quickWins = listOf(SpaceHogs, Bursts, Screenshots, Duplicates, Blurry)

    /** Whose first photo doubles as the card's cover, as on web. Bursts keep their icon (the heaviest query); Duplicates have no list. */
    val covered = setOf(SpaceHogs, Screenshots, Blurry)
  }
}

enum class BlurReason(val wire: String) {
  All("all"), Blurry("blurry"), Dark("dark"), Bright("bright");

  companion object {
    fun of(wire: String?): BlurReason? = entries.firstOrNull { it.wire == wire }
  }
}

enum class Strictness(val wire: String) {
  Lenient("lenient"), Balanced("balanced"), Strict("strict");

  companion object {
    fun of(wire: String?): Strictness? = entries.firstOrNull { it.wire == wire }
  }
}

enum class HogType(val wire: String) {
  All("all"), Image("image"), Video("video");

  companion object {
    fun of(wire: String?): HogType? = entries.firstOrNull { it.wire == wire }
  }
}

/** Blurry's and Space hogs' filters, with the web's defaults (`SelectQueue.svelte`, `SpaceHogsQueue.svelte`). Other queues have none. */
data class CleanupFilters(
  val strictness: Strictness = Strictness.Balanced,
  val reason: BlurReason = BlurReason.All,
  val hideFaces: Boolean = true,
  /** The web's Space hogs opens on videos. */
  val type: HogType = HogType.Video,
  val minSize: Long = SPACE_HOG_MIN_SIZE,
) {
  /** As the web sends them on every page of [queue], defaults included; nothing for a queue without filters. */
  fun query(queue: CleanupQueue): List<Pair<String, Any?>> = when (queue) {
    CleanupQueue.Blurry -> listOf("hideFaces" to hideFaces, "reason" to reason.wire, "strictness" to strictness.wire)
    CleanupQueue.SpaceHogs -> listOf("minSize" to minSize, "type" to type.wire)
    else -> emptyList()
  }

  companion object {
    /** The server's default minimum for Space hogs: 100 MiB. */
    const val SPACE_HOG_MIN_SIZE = 104_857_600L
  }
}

data class CalendarDay(val monthDay: Int, val photos: Int, val reviewed: Boolean)

/** Every date of the year (Feb 29 too), with the streak and how many dates were reviewed, in the zone it was asked for. */
data class CleanupCalendar(val days: List<CalendarDay>, val streak: Int, val daysReviewed: Int) {
  fun day(monthDay: Int): CalendarDay? = days.firstOrNull { it.monthDay == monthDay }
}

data class RewindYear(val year: Int, val count: Int)

/** One photo of a cleanup, as the server describes it there. [localDateTime] is the wall-clock time, written as if it were UTC. */
data class CleanupPhoto(
  val id: RemoteId,
  val isVideo: Boolean,
  val fileName: String,
  val localDateTime: String,
  val width: Int?,
  val height: Int?,
  /** Seconds. */
  val duration: Double?,
  val fileSize: Long,
  val isFavorite: Boolean,
  val inAlbum: Boolean,
  val city: String?,
  /** Decided on an earlier visit, and kept. */
  val kept: Boolean,
  val reason: BlurReason? = null,
  val sharpness: Double? = null,
  /** Base64, as the server sends it. */
  val thumbhash: String? = null,
) {
  val year: Int? get() = localDateTime.take(4).toIntOrNull()
}

enum class BurstSource { BurstId, TimeWindow }

/** A burst series or a duplicate group: both are shown as one series card. [suggested]: the sharpest frame, or the copies to keep. */
data class CleanupSeries(val id: RemoteId, val photos: List<CleanupPhoto>, val suggested: Set<RemoteId>, val source: BurstSource? = null) {
  val bytes: Long get() = photos.sumOf { it.fileSize }

  /** The frames among [ids] only (a burst back from an undo), or null with fewer than two: one photo is no series. */
  fun onlyFrames(ids: Set<RemoteId>): CleanupSeries? {
    val kept = photos.filter { it.id in ids }
    if (kept.size < 2) return null
    val still = suggested.filter { s -> kept.any { it.id == s } }.toSet()
    return copy(photos = kept, suggested = still.ifEmpty { setOf(kept.first().id) })
  }
}

data class QueuePage(val items: List<CleanupPhoto>, val groups: List<CleanupSeries>, val nextCursor: String?)

/** [analysedPercent] below 100: quality analysis still runs, the figure is "so far". */
data class QueueCount(val count: Int, val bytes: Long, val analysedPercent: Double? = null) {
  val isAnalysing: Boolean get() = analysedPercent != null && analysedPercent < 100
}

data class TrashTotal(val count: Int, val bytes: Long)

data class Skipped(val id: RemoteId, val reason: String)

data class CommitResult(val trashed: List<RemoteId>, val favorited: Int, val kept: Int, val skipped: List<Skipped>)

/** Of the ids asked about: those in a shared space, and those of an external library. */
data class TrashLookup(val inSpaces: Set<RemoteId>, val external: Set<RemoteId>)

data class ResolveGroup(val id: RemoteId, val keep: List<RemoteId>, val trash: List<RemoteId>)

/** What `GET /assets/{id}` adds to a cleanup photo for its details. Everything may be missing. */
data class PhotoDetails(
  val camera: String? = null,
  val lens: String? = null,
  val exposure: String? = null,
  val fileName: String? = null,
  val width: Int? = null,
  val height: Int? = null,
  val people: List<String> = emptyList(),
)

/**
 * Library Cleanup's calls (`mobile/lib/gallery/cleanup/repositories/library_cleanup.repository.dart`). It sends exactly what the web and
 * the Flutter app send, which `mobile/test/fixtures/cleanup_contract` records. Fails with [AppException].
 */
interface CleanupServer {
  /** In the device's zone, read again on every call so that a trip moves "today" with the user. */
  suspend fun calendar(): CleanupCalendar

  suspend fun rewindYears(monthDay: Int): List<RewindYear>

  suspend fun rewindPhotos(monthDay: Int, year: Int): List<CleanupPhoto>

  /** [filters] null: none at all, as the overview asks. */
  suspend fun page(queue: CleanupQueue, cursor: String?, limit: Int, filters: CleanupFilters?): QueuePage

  suspend fun count(queue: CleanupQueue, filters: CleanupFilters?): QueueCount

  suspend fun trash(): TrashTotal

  suspend fun commit(queue: CleanupQueue, trash: List<RemoteId>, favorite: List<RemoteId>, keep: List<RemoteId>, completeMonthDay: Int? = null): CommitResult

  /** Asked in chunks of [MAX_IDS], as the web asks. */
  suspend fun lookup(ids: List<RemoteId>): TrashLookup

  /** Every group, whole: the server does not page them. */
  suspend fun duplicates(): List<CleanupSeries>

  /** Which groups were resolved. */
  suspend fun resolve(groups: List<ResolveGroup>): Set<RemoteId>

  /** "Not duplicates": nothing is deleted. */
  suspend fun dismiss(group: RemoteId)

  suspend fun details(id: RemoteId): PhotoDetails

  suspend fun albumsOf(id: RemoteId): List<String>

  companion object {
    /** The server's `CLEANUP_MAX_IDS`. */
    const val MAX_IDS = 1000

    /** The web's `CLEANUP_PAGE_SIZE`. */
    const val PAGE_SIZE = 100
  }
}

/** [zone] is the device's IANA zone; a missing or invalid one is a 400, so it falls back to UTC. */
class LiveCleanupServer(private val transport: suspend () -> HttpTransport, private val zone: () -> String) : CleanupServer {
  private suspend fun ask(method: String, path: List<String>, body: JsonObject? = null, query: List<Pair<String, Any?>> = emptyList()) =
    transport().json(method, path, body, query)

  private suspend fun obj(method: String, path: List<String>, body: JsonObject? = null, query: List<Pair<String, Any?>> = emptyList()): JsonObject =
    ask(method, path, body, query) as? JsonObject ?: throw AppException(AppError.Unreachable)

  override suspend fun calendar(): CleanupCalendar {
    val answer = obj("GET", CLEANUP + "calendar", query = listOf("tz" to (zone().ifBlank { null } ?: "UTC")))
    val days = answer.rows("days").mapNotNull { day ->
      val monthDay = day.int("monthDay") ?: return@mapNotNull null
      CalendarDay(monthDay, day.int("assetCount") ?: 0, day.text("reviewedAt") != null)
    }
    return CleanupCalendar(days, answer.int("streak") ?: 0, answer.int("daysReviewed") ?: days.count { it.reviewed })
  }

  override suspend fun rewindYears(monthDay: Int): List<RewindYear> =
    obj("GET", CLEANUP + listOf("rewind", "$monthDay")).rows("years").mapNotNull { y -> RewindYear(y.int("year") ?: return@mapNotNull null, y.int("count") ?: 0) }

  override suspend fun rewindPhotos(monthDay: Int, year: Int): List<CleanupPhoto> =
    obj("GET", CLEANUP + listOf("rewind", "$monthDay", "$year")).rows("assets").mapNotNull(::photo)

  override suspend fun page(queue: CleanupQueue, cursor: String?, limit: Int, filters: CleanupFilters?): QueuePage {
    require(queue.isPaged) { "$queue is not paged" }
    val query = listOf("cursor" to cursor, "limit" to limit) + filters?.query(queue).orEmpty()
    val answer = obj("GET", CLEANUP + listOf("queues", queue.wire), query = query)
    return QueuePage(answer.rows("items").mapNotNull(::photo), answer.rows("groups").mapNotNull(::burst), answer.text("nextCursor"))
  }

  override suspend fun count(queue: CleanupQueue, filters: CleanupFilters?): QueueCount {
    require(queue != CleanupQueue.Rewind) { "the rewind has no count" }
    val answer = obj("GET", CLEANUP + listOf("queues", queue.wire, "count"), query = filters?.query(queue).orEmpty())
    return QueueCount(answer.int("count") ?: 0, answer.long("bytes") ?: 0, answer.double("analysedPercent"))
  }

  override suspend fun trash(): TrashTotal = obj("GET", CLEANUP + "trash").let { TrashTotal(it.int("count") ?: 0, it.long("bytes") ?: 0) }

  override suspend fun commit(queue: CleanupQueue, trash: List<RemoteId>, favorite: List<RemoteId>, keep: List<RemoteId>, completeMonthDay: Int?): CommitResult {
    require(queue.commits) { "$queue does not commit through cleanup" }
    val body = buildJsonObject {
      put("queue", queue.wire)
      putJsonArray("trashIds") { trash.forEach { add(JsonPrimitive(it.toString())) } }
      putJsonArray("favoriteIds") { favorite.forEach { add(JsonPrimitive(it.toString())) } }
      putJsonArray("keepIds") { keep.forEach { add(JsonPrimitive(it.toString())) } }
      if (completeMonthDay != null) put("completeMonthDay", completeMonthDay)
    }
    val answer = obj("POST", CLEANUP + "commit", body)
    return CommitResult(
      ids(answer["trashed"]),
      answer.int("favorited") ?: 0,
      answer.int("kept") ?: 0,
      answer.rows("skipped").mapNotNull { s -> Skipped(s.id("id") ?: return@mapNotNull null, s.text("reason").orEmpty()) },
    )
  }

  override suspend fun lookup(ids: List<RemoteId>): TrashLookup {
    val inSpaces = linkedSetOf<RemoteId>()
    val external = linkedSetOf<RemoteId>()
    for (chunk in ids.chunked(CleanupServer.MAX_IDS)) {
      val answer = obj("POST", CLEANUP + "in-spaces", buildJsonObject { putJsonArray("assetIds") { chunk.forEach { add(JsonPrimitive(it.toString())) } } })
      inSpaces += ids(answer["assetIds"])
      external += ids(answer["externalAssetIds"])
    }
    return TrashLookup(inSpaces, external)
  }

  override suspend fun duplicates(): List<CleanupSeries> =
    (ask("GET", DUPLICATES) as? JsonArray ?: throw AppException(AppError.Unreachable)).filterIsInstance<JsonObject>().mapNotNull { group ->
      val id = group.id("duplicateId") ?: return@mapNotNull null
      val photos = group.rows("assets").mapNotNull(::fullAsset)
      if (photos.size < 2) return@mapNotNull null
      CleanupSeries(id, photos, ids(group["suggestedKeepAssetIds"]).toSet())
    }

  override suspend fun resolve(groups: List<ResolveGroup>): Set<RemoteId> {
    val body = buildJsonObject {
      putJsonArray("groups") {
        groups.forEach { g ->
          add(
            buildJsonObject {
              put("duplicateId", g.id.toString())
              putJsonArray("keepAssetIds") { g.keep.forEach { add(JsonPrimitive(it.toString())) } }
              putJsonArray("trashAssetIds") { g.trash.forEach { add(JsonPrimitive(it.toString())) } }
            },
          )
        }
      }
    }
    val answer = ask("POST", DUPLICATES + "resolve", body) as? JsonArray ?: throw AppException(AppError.Unreachable)
    return answer.filterIsInstance<JsonObject>().filter { it.bool("success") == true }.mapNotNull { it.id("id") }.toSet()
  }

  override suspend fun dismiss(group: RemoteId) {
    transport().execute(ApiRequest("DELETE", DUPLICATES + "$group"))
  }

  override suspend fun details(id: RemoteId): PhotoDetails {
    val asset = obj("GET", listOf("assets", "$id"))
    val exif = asset["exifInfo"] as? JsonObject
    val camera = listOfNotNull(exif?.text("make"), exif?.text("model")).joinToString(" ").ifBlank { null }
    val exposure = listOfNotNull(
      exif?.double("fNumber")?.let { "ƒ/" + trim(it) },
      exif?.text("exposureTime")?.let { "$it s" },
      exif?.double("focalLength")?.let { trim(it) + " mm" },
      exif?.int("iso")?.let { "ISO $it" },
    ).joinToString(" · ").ifBlank { null }
    return PhotoDetails(
      camera, exif?.text("lensModel"), exposure, asset.text("originalFileName"),
      asset.int("width") ?: exif?.int("exifImageWidth"), asset.int("height") ?: exif?.int("exifImageHeight"),
      asset.rows("people").mapNotNull { it.text("name")?.ifBlank { null } },
    )
  }

  override suspend fun albumsOf(id: RemoteId): List<String> =
    transport().rows(listOf("albums"), listOf("assetId" to id.toString())).mapNotNull { it.text("albumName")?.ifBlank { null } }

  private companion object {
    val CLEANUP = listOf("cleanup")
    val DUPLICATES = listOf("duplicates")

    operator fun List<String>.plus(segment: String) = this + listOf(segment)

    fun trim(value: Double) = if (value == Math.floor(value)) value.toLong().toString() else value.toString()

    fun JsonObject.long(name: String) = (get(name) as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
    fun JsonObject.double(name: String) = (get(name) as? JsonPrimitive)?.doubleOrNull

    fun ids(json: kotlinx.serialization.json.JsonElement?): List<RemoteId> = (json as? JsonArray).orEmpty().mapNotNull(::id)

    fun photo(o: JsonObject): CleanupPhoto? = CleanupPhoto(
      id = o.id("id") ?: return null,
      isVideo = o.text("type") == "VIDEO",
      fileName = o.text("originalFileName").orEmpty(),
      localDateTime = o.text("localDateTime").orEmpty(),
      width = o.int("width"),
      height = o.int("height"),
      duration = o.double("duration"),
      fileSize = o.long("fileSize") ?: 0,
      isFavorite = o.bool("isFavorite") ?: false,
      inAlbum = o.bool("inAlbum") ?: false,
      city = o.text("city")?.ifBlank { null },
      kept = o.bool("kept") ?: false,
      reason = BlurReason.of(o.text("reason")),
      sharpness = o.double("sharpness"),
      thumbhash = o.text("thumbhash"),
    )

    fun burst(o: JsonObject): CleanupSeries? {
      val photos = o.rows("assets").mapNotNull(::photo)
      if (photos.size < 2) return null
      val suggested = o.id("suggestedKeepId")?.takeIf { s -> photos.any { it.id == s } } ?: photos.first().id
      return CleanupSeries(
        o.id("groupId") ?: return null, photos, setOf(suggested),
        when (o.text("source")) {
          "burstId" -> BurstSource.BurstId
          "timeWindow" -> BurstSource.TimeWindow
          else -> null
        },
      )
    }

    /** A duplicate copy as a cleanup photo, so both series queues look the same. Resolution and size from the asset or its EXIF. */
    fun fullAsset(o: JsonObject): CleanupPhoto? {
      val exif = o["exifInfo"] as? JsonObject
      return CleanupPhoto(
        id = o.id("id") ?: return null,
        isVideo = o.text("type") == "VIDEO",
        fileName = o.text("originalFileName").orEmpty(),
        localDateTime = o.text("localDateTime").orEmpty(),
        width = o.int("width") ?: exif?.int("exifImageWidth"),
        height = o.int("height") ?: exif?.int("exifImageHeight"),
        duration = null,
        fileSize = exif?.long("fileSizeInByte") ?: 0,
        isFavorite = o.bool("isFavorite") ?: false,
        inAlbum = false,
        city = exif?.text("city")?.ifBlank { null },
        kept = false,
        thumbhash = o.text("thumbhash"),
      )
    }
  }
}
