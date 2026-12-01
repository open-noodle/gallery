package de.opennoodle.gallery.core.rest.memories

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.Most
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.time.LocalDate

/** Photos of one past year's same day. [assets] are those the server lets the viewer see. */
class DayMemory(val id: RemoteId, val year: Int, val assets: List<RemoteId>)

/** What a widget shows on [day]: the server's "on this day", of no other kind. A memory without its year is none. */
suspend fun memoriesOn(caller: ApiCaller, day: LocalDate): List<DayMemory> =
  // The date alone: the server refuses a time. Not the whole answer: an older server's photos lack fields.
  caller.fetch<List<Answer>>("GET", listOf("memories"), listOf("for" to day.toString(), "type" to ON_THIS_DAY)).mapNotNull { memory ->
    val id = RemoteId.parse(memory.id)
    val year = memory.data.year?.takeIf { it in 1000..9999 }
    if (memory.type != ON_THIS_DAY || id == null || year == null) null
    else DayMemory(id, year, memory.assets.asSequence().filter { it.mayShow }.mapNotNull { RemoteId.parse(it.id) }.take(MOST).toList())
  }.filter { it.assets.isNotEmpty() }.take(MOST)

/**
 * Whether the server, asked now, still lets [asset] be seen: not locked, not in the trash, not gone. Fails with an [AppException]
 * when it did not say.
 */
suspend fun mayShow(caller: ApiCaller, asset: RemoteId): Boolean = try {
  ApiCaller.json.decodeFromString<Photo>(caller.transport.execute(ApiRequest("GET", listOf("assets", "$asset"), most = Most.ONE))).mayShow
} catch (e: AppException) {
  // To whoever may not see it, it does not exist: the server answers 400.
  if (e.error == AppError.Gone || e.error == AppError.Forbidden || e.error is AppError.Validation) false else throw e
} catch (e: SerializationException) {
  throw ApiCaller.undecodable(e)
}

/** Of memories, and of photos of one: enough for a day. */
private const val MOST = 100

private const val ON_THIS_DAY = "on_this_day"

@Serializable
internal class Answer(val id: String, val type: String? = null, val data: Data = Data(), val assets: List<Photo> = emptyList()) {
  @Serializable
  class Data(val year: Int? = null)
}

@Serializable
internal class Photo(val id: String, val visibility: String? = null, val isTrashed: Boolean = false) {
  /** Servers before visibility had no locked folder. */
  val mayShow get() = !isTrashed && (visibility == null || visibility == "timeline" || visibility == "archive")
}
