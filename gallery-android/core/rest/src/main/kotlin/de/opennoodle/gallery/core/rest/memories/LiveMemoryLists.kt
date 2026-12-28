package de.opennoodle.gallery.core.rest.memories

import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryLists
import de.opennoodle.gallery.core.api.Page
import de.opennoodle.gallery.core.api.ServerLane
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerMemories
import de.opennoodle.gallery.core.api.ServerMemory
import de.opennoodle.gallery.core.api.ServerMemoryPhoto
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.bool
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.int
import de.opennoodle.gallery.core.rest.json
import de.opennoodle.gallery.core.rest.rows
import de.opennoodle.gallery.core.rest.text
import de.opennoodle.gallery.core.rest.time
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** `GET /memories`, read by hand, as everything that older servers answer too: a row without its id is left out, and so is one without photos. */
class LiveMemoryLists(
  private val lists: ServerLists,
  private val sessions: SessionPort,
  private val capabilities: () -> Capabilities,
  private val today: () -> LocalDate = LocalDate::now,
  private val transport: (Session) -> HttpTransport,
) : MemoryLists {
  override val lane: ServerList<ServerLane> = lists.get("memories", setOf(MemoryLists.TOPIC), ServerLane.serializer(), ::isSupported, eachVisit = true) { session ->
    val day = today()
    // The date alone: the server refuses a time. Without one it says what it ever made, with all the photos.
    Page(ServerLane(day.toEpochDay(), transport(session).rows(PATH, listOf("for" to day.toString())).take(MOST).mapNotNull(::memory)))
  }

  override fun all(saved: Boolean): ServerList<ServerMemories> = lists.get(
    if (saved) "memories:saved" else "memories:all", setOf(MemoryLists.TOPIC), ServerMemories.serializer(), ::isSupported, eachVisit = true,
    more = { session, before -> page(session, saved, before) },
  ) { session -> page(session, saved, ServerMemories(emptyList(), 0, total(session, saved))) }

  override suspend fun change(id: RemoteId, isSaved: Boolean?, seenAt: Instant?): AppError? {
    val session = (sessions.state.value as? SessionState.Active)?.session ?: return AppError.Unauthorized
    val body = buildJsonObject {
      isSaved?.let { put("isSaved", it) }
      seenAt?.let { put("seenAt", "${it.truncatedTo(ChronoUnit.MILLIS)}") }
    }
    return try {
      transport(session).json("PATCH", PATH + "$id", body)
      null
    } catch (e: AppException) {
      e.error
    }
  }

  /** The next page that brings anything. Those the viewer does not want, or sees no photo of, are missing from it, so a short page is not the last. */
  private suspend fun page(session: Session, saved: Boolean, before: ServerMemories): Page<ServerMemories> {
    val known = before.memories.associateByTo(LinkedHashMap()) { it.id }
    var pages = before.pages
    var isLast: Boolean
    do {
      pages++
      val rows = transport(session).rows(PATH, listOf("page" to pages, "size" to SIZE) + filter(saved))
      val new = rows.take(SIZE).mapNotNull(::memory).filter { it.id !in known }
      new.forEach { known[it.id] = it }
      // A server that does not know pages says the same again.
      val repeats = rows.isNotEmpty() && new.isEmpty() && pages > 1 && rows.any { row -> row.id("id")?.let { it in known } == true }
      isLast = pages >= MOST_PAGES || repeats || (before.total?.let { pages * SIZE >= it } ?: rows.isEmpty())
    } while (!isLast && new.isEmpty())
    return Page(ServerMemories(known.values.toList(), pages, before.total), !isLast)
  }

  /** Null where it cannot be had: that only says less about where the end is. */
  private suspend fun total(session: Session, saved: Boolean): Int? = try {
    (transport(session).json("GET", PATH + "statistics", query = filter(saved)) as? JsonObject)?.int("total")
  } catch (_: AppException) {
    null
  }

  /** Not asked for, what is yet to be shown comes too. */
  private fun filter(saved: Boolean): List<Pair<String, Any?>> = listOf("isUpcoming" to false) + if (saved) listOf("isSaved" to true) else emptyList()

  private fun isSupported(): Boolean? = capabilities().let { if (Capability.Memories in it) true else if (it.loaded) false else null }

  internal companion object {
    private val PATH = listOf("memories")
    const val SIZE = 100
    private const val MOST_PAGES = 50
    private const val MOST = 100
    private const val MOST_PHOTOS = 500

    fun memory(json: JsonObject): ServerMemory? {
      val photos = json.rows("assets").asSequence().mapNotNull(::photo).distinctBy { it.id }.take(MOST_PHOTOS).toList()
      if (photos.isEmpty()) return null
      return ServerMemory(
        json.id("id") ?: return null, json.id("ownerId") ?: return null, MemoryFacts.of(json.text("type"), json["data"] as? JsonObject ?: JsonObject(emptyMap())),
        json.bool("isSaved") ?: false, json.time("memoryAt") ?: 0, json.time("showAt"), json.time("hideAt"), photos,
        json.time("seenAt"),
      )
    }

    private fun photo(json: JsonObject): ServerMemoryPhoto? {
      val visibility = json.text("visibility")
      if (json.bool("isTrashed") == true || visibility != null && visibility != "timeline" && visibility != "archive") return null
      return ServerMemoryPhoto(
        json.id("id") ?: return null, json.id("ownerId") ?: return null, json.text("type") == "VIDEO", ServerText.line(json.text("originalFileName")),
        json.time("fileCreatedAt") ?: 0, json.time("localDateTime"), json.int("width")?.takeIf { it > 0 }, json.int("height")?.takeIf { it > 0 }, duration(json),
        json.bool("isFavorite") ?: false, json.bool("isEdited") ?: false, json.id("livePhotoVideoId"), json.text("thumbhash")?.take(100),
        (json["exifInfo"] as? JsonObject)?.text("city")?.let { ServerText.line(it) }?.ifEmpty { null },
      )
    }

    /** Milliseconds, and before Immich 3 `H:MM:SS.ffffff`. */
    private fun duration(json: JsonObject): Long? {
      json.int("duration")?.let { return it.toLong().takeIf { ms -> ms > 0 } }
      val parts = json.text("duration")?.split(':')?.takeIf { it.size == 3 } ?: return null
      val hours = parts[0].toLongOrNull() ?: return null
      val minutes = parts[1].toLongOrNull() ?: return null
      val seconds = parts[2].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
      return ((hours * 3600 + minutes * 60) * 1000 + (seconds * 1000).toLong()).takeIf { it in 1..MOST_MS }
    }

    private const val MOST_MS = 7L * 86_400_000
  }
}
