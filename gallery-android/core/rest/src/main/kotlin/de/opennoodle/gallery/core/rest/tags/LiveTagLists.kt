package de.opennoodle.gallery.core.rest.tags

import de.opennoodle.gallery.core.api.Page
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.TagEntry
import de.opennoodle.gallery.core.api.TagLists
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.int
import de.opennoodle.gallery.core.rest.json
import de.opennoodle.gallery.core.rest.rows
import de.opennoodle.gallery.core.rest.text
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** The Tags page's calls (iOS `TagCalls`). Read again whenever somebody comes to look, since sync says nothing of tags. */
class LiveTagLists(
  private val lists: ServerLists, private val capabilities: () -> Capabilities, private val transport: (Session) -> HttpTransport,
) : TagLists {
  override val all: ServerList<List<TagEntry>> = lists.get("tags", setOf(TagLists.TOPIC), ListSerializer(TagEntry.serializer()), eachVisit = true) { session ->
    val server = transport(session)
    Page(
      try {
        server.rows(listOf("tags", "overview")).mapNotNull { row ->
          TagEntry(row.text("value") ?: return@mapNotNull null, (row["tagIds"] as? JsonArray).orEmpty().mapNotNull(::id), row.int("assetCount"), row.id("coverAssetId"))
        }
      } catch (e: AppException) {
        if (e.error != AppError.Gone && e.error != AppError.Unsupported && e.error !is AppError.Validation) throw e
        // An older server or stock Immich, where `overview` is no tag's id: the names alone.
        server.rows(listOf("tags")).mapNotNull { row -> (row.text("value") ?: return@mapNotNull null) to (row.id("id") ?: return@mapNotNull null) }
          .groupBy({ it.first }, { it.second }).map { (value, ids) -> TagEntry(value, ids) }
      },
    )
  }

  override fun photos(tag: String, ids: List<RemoteId>): ServerList<List<RemoteId>> =
    lists.get("tag-photos:$tag", setOf(TagLists.TOPIC), ListSerializer(RemoteId.serializer()), { if (capabilities().loaded) true else null }, eachVisit = true) { session ->
      // Everybody who has the path now, where that is known.
      val asked = all.state.value.value?.firstOrNull { it.value == tag }?.ids ?: ids
      Page((if (Capability.SharedSpaces in capabilities()) transport(session).ofGallery(asked) else transport(session).ofStock(asked)).distinct())
    }

  /** As the web's tag page asks: any of the ids, my archived photos too, and those of the spaces on my timeline. */
  private suspend fun HttpTransport.ofGallery(ids: List<RemoteId>): List<RemoteId> {
    val scope = listOf("tagIds" to ids.map { "$it" }, "withSharedSpaces" to true)
    return try {
      named(scope)
    } catch (e: AppException) {
      // Up to 6.0.0 a server takes no shared spaces without a visibility.
      if (e.error !is AppError.Validation) throw e
      named(scope + ("visibility" to "timeline"))
    }
  }

  /** Stock Immich knows one tag at a time, and would ignore `tagIds` and answer with the whole library. */
  private suspend fun HttpTransport.ofStock(ids: List<RemoteId>): List<RemoteId> = ids.flatMap { named(listOf("tagId" to "$it")) }

  /** By year, a few at a time; a server that knows no years answers by month. */
  private suspend fun HttpTransport.named(scope: List<Pair<String, Any?>>): List<RemoteId> {
    val sized = scope + ("bucketSize" to "year")
    val buckets = rows(listOf("timeline", "buckets"), sized).mapNotNull { it.text("timeBucket") }
    val room = Semaphore(AT_ONCE)
    return coroutineScope {
      buckets.map { bucket ->
        async {
          val answer = room.withPermit { json("GET", listOf("timeline", "bucket"), query = sized + ("timeBucket" to bucket)) }
          ((answer as? JsonObject)?.get("id") as? JsonArray ?: throw AppException(AppError.Unreachable)).mapNotNull(::id)
        }
      }.awaitAll().flatten()
    }
  }

  private companion object {
    const val AT_ONCE = 4
  }
}
