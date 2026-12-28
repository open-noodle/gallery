package de.opennoodle.gallery.core.rest.create

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.core.model.create.DescribedKind
import de.opennoodle.gallery.core.model.create.DescribedPart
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
import kotlinx.serialization.json.put

/** `POST /search/describe`, read by hand: one part or photo this version cannot read does not take the others with it. */
class DescribeServer(private val transport: HttpTransport) {
  /** [language] is the one the text is written in. Fails with [AppError.Unsupported] on a server that cannot do this. */
  suspend fun describe(text: String, language: String?): Described {
    val body = buildJsonObject {
      put("text", text.trim().take(LONGEST_TEXT))
      put("size", CollageMaker.MAX_CANDIDATES)
      if (language != null) put("language", language)
    }
    val answer = try {
      transport.json("POST", listOf("search", "describe"), body)
    } catch (e: AppException) {
      // Stock Immich, and a Gallery from before this.
      throw if (e.error == AppError.Gone) AppException(AppError.Unsupported) else e
    }
    if (answer !is JsonObject) throw AppException(AppError.Bug(IllegalStateException("describe: no answer")))
    return Described(
      ServerText.line(answer.text("title")),
      answer.rows("parts").mapNotNull(::part),
      answer.rows("assets").mapNotNull(::photo).take(CollageMaker.MAX_CANDIDATES),
    )
  }

  private fun part(json: JsonObject): DescribedPart? {
    val kind = DescribedKind.entries.find { it.id == json.text("kind") } ?: return null
    // As it was typed, so that a name can take its place in the sentence.
    val text = json.text("text") ?: return null
    val options = (json["options"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { name -> name.isString }?.content }
    return DescribedPart(
      kind, text, ServerText.line(json.text("label") ?: text), json.bool("isUsed") ?: true, options.filter { it.isNotEmpty() }.distinct(),
    )
  }

  /** Only pictures that can still be seen: a collage has no use for the others. */
  private fun photo(json: JsonObject): CreatePhoto? {
    val id = json.id("id")
    if (id == null || json.text("type") != "IMAGE" || json.bool("isTrashed") == true) return null
    return CreatePhoto(id, json.int("width"), json.int("height"), json.text("thumbhash")?.takeIf { it.length <= LONGEST_HASH })
  }

  private companion object {
    const val LONGEST_TEXT = 300
    const val LONGEST_HASH = 100
  }
}
