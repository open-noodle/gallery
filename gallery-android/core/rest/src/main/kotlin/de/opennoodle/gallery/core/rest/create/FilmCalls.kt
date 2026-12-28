package de.opennoodle.gallery.core.rest.create

import de.opennoodle.gallery.core.http.ApiFile
import de.opennoodle.gallery.core.http.ApiForm
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.http.ServerJson
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.create.FilmOrder
import de.opennoodle.gallery.core.model.create.FilmServer
import de.opennoodle.gallery.core.model.create.MadeFilm
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** `GET` and `POST /films`, read by hand: one film this version cannot read does not take the others with it. */
class FilmCalls(private val transport: HttpTransport) : FilmServer {
  override suspend fun films(): List<MadeFilm> = (send(ApiRequest("GET", listOf("films"))) as? JsonArray ?: throw noAnswer()).mapNotNull(::film)

  override suspend fun make(order: FilmOrder): MadeFilm = film(send(ApiRequest("POST", listOf("films"), form = formOf(order)))) ?: throw noAnswer()

  private suspend fun send(request: ApiRequest): JsonElement? = try {
    ServerJson.parseOrNull(transport.execute(request))
  } catch (e: AppException) {
    // Stock Immich, and a Gallery from before films.
    throw if (e.error == AppError.Gone) AppException(AppError.Unsupported) else e
  }

  private fun noAnswer() = AppException(AppError.Bug(IllegalStateException("films: no answer")))

  private fun formOf(order: FilmOrder): ApiForm {
    val texts = buildList {
      // A form has no arrays, so the photos are the text of one.
      add("assetIds" to order.photos.joinToString(",", "[", "]") { "\"$it\"" })
      add("shape" to order.shape.id)
      add("hold" to "${order.hold}")
      if (order.clips.isNotEmpty()) {
        add("clips" to order.clips.joinToString(",", "[", "]") { "{\"assetId\":\"${it.video}\",\"start\":${it.start},\"holds\":${it.holds}}" })
        add("clipSound" to "${order.clipSound}")
      }
      if (order.title.isNotEmpty()) add("title" to order.title)
      if (order.music != null && order.loopSamples != null) add("loopSamples" to "${order.loopSamples}")
    }
    val files = listOfNotNull(
      order.music?.let { ApiFile("music", "music", "application/octet-stream", it) },
      order.titlePicture?.let { ApiFile("titlePicture", "title.png", "image/png", it) },
    )
    return ApiForm(files, texts)
  }

  /** Null for one whose video was deleted since. */
  private fun film(json: JsonElement?): MadeFilm? {
    if (json !is JsonObject) return null
    val stage = when (json.text("status")) {
      "making" -> MadeFilm.Stage.Making
      "failed" -> MadeFilm.Stage.Failed
      "ready" -> MadeFilm.Stage.Ready(json.id("assetId") ?: return null)
      else -> return null
    }
    return MadeFilm(json.id("id") ?: return null, ServerText.line(json.text("title")), stage)
  }
}
