package de.opennoodle.gallery.core.rest.create

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.Creation
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationOften
import de.opennoodle.gallery.core.model.create.CreationPhoto
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.CreationRecipe
import de.opennoodle.gallery.core.model.create.CreationRule
import de.opennoodle.gallery.core.model.create.CreationWhen
import de.opennoodle.gallery.core.model.create.Creations
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.rest.bool
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.int
import de.opennoodle.gallery.core.rest.json
import de.opennoodle.gallery.core.rest.rows
import de.opennoodle.gallery.core.rest.text
import de.opennoodle.gallery.core.rest.time
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

/**
 * `/creations`: the suggestions and the rules behind them, read by hand. A creation or rule with a part this version does not know is
 * left out: it could not be drawn, or not shown as what it is. The lists fail with [AppError.Unsupported] on a server without them.
 */
class CreationServer(private val transport: HttpTransport) : Creations {
  override suspend fun creations(): List<Creation> = list(emptyList()).mapNotNull(::creation)

  override suspend fun saved(creation: RemoteId, photo: RemoteId?) = answer(creation) {
    put("status", "saved")
    if (photo != null) put("assetId", photo.toString())
  }

  override suspend fun dismiss(creation: RemoteId) = answer(creation) { put("status", "dismissed") }

  override suspend fun photo(checksum: ByteArray): RemoteId? {
    val asked = buildJsonObject {
      put("id", "0")
      put("checksum", Base64.getEncoder().encodeToString(checksum))
    }
    val body = buildJsonObject { put("assets", JsonArray(listOf(asked))) }
    val result = (transport.json("POST", listOf("assets", "bulk-upload-check"), body) as? JsonObject)?.rows("results")?.firstOrNull() ?: throw noAnswer()
    return if (result.bool("isTrashed") == true) null else result.id("assetId")
  }

  /**
   * The [original] stays on top, so the timeline does not change; one that is under another photo already stays there. The server takes
   * the stack of the first photo as a whole.
   */
  suspend fun stack(original: RemoteId, copy: RemoteId) {
    val asset = transport.json("GET", listOf("assets", "$original")) as? JsonObject ?: throw noAnswer()
    val top = (asset["stack"] as? JsonObject)?.id("primaryAssetId") ?: original
    val ids = listOf(top, original, copy).distinct().map { JsonPrimitive("$it") }
    transport.json("POST", listOf("stacks"), buildJsonObject { put("assetIds", JsonArray(ids)) })
  }

  override suspend fun rules(): List<CreationRule> = list(listOf("rules")).mapNotNull(::rule)

  override suspend fun preview(recipe: CreationRecipe): CreationPicture {
    val json = transport.json("POST", path("rules", "preview"), buildJsonObject { recipe(recipe) }) as? JsonObject ?: throw noAnswer()
    return CreationPicture(recipe.make, recipe.look, photos(json, recipe.make), place(json))
  }

  override suspend fun add(name: String, recipe: CreationRecipe, often: CreationOften): CreationRule =
    one("POST", path("rules"), body(name, recipe, often))

  override suspend fun change(rule: CreationRule): CreationRule =
    one("PUT", path("rules", rule.id.toString()), body(rule.name, rule.recipe, rule.often))

  override suspend fun turn(rule: RemoteId, isOn: Boolean): CreationRule =
    one("PUT", path("rules", rule.toString()), buildJsonObject { put("isEnabled", isOn) })

  override suspend fun delete(rule: RemoteId) {
    transport.json("DELETE", path("rules", rule.toString()))
  }

  private fun path(vararg parts: String) = listOf("creations", *parts)

  /** Only the lists tell a server without creations from one where something was deleted meanwhile. */
  private suspend fun list(parts: List<String>): List<JsonObject> {
    val answer = try {
      transport.json("GET", listOf("creations") + parts)
    } catch (e: AppException) {
      throw if (e.error == AppError.Gone) AppException(AppError.Unsupported) else e
    }
    return (answer as? JsonArray ?: throw noAnswer()).filterIsInstance<JsonObject>()
  }

  private suspend fun answer(creation: RemoteId, body: JsonObjectBuilder.() -> Unit) {
    transport.json("PUT", path(creation.toString()), buildJsonObject(body))
  }

  private suspend fun one(method: String, path: List<String>, body: JsonObject): CreationRule =
    (transport.json(method, path, body) as? JsonObject)?.let(::rule) ?: throw noAnswer()

  private fun noAnswer() = AppException(AppError.Bug(IllegalStateException("creations: no answer")))

  private fun body(name: String, recipe: CreationRecipe, often: CreationOften) = buildJsonObject {
    put("name", name.trim().take(CreationRule.LONGEST_NAME))
    recipe(recipe)
    put("often", often.id)
  }

  /** The person and the words only where they mean something; null clears what a rule had before. */
  private fun JsonObjectBuilder.recipe(recipe: CreationRecipe) {
    put("when", recipe.kind.id)
    put("personId", recipe.person?.toString().takeIf { recipe.kind == CreationWhen.Person })
    val words = recipe.words?.trim()?.take(CreationRule.LONGEST_WORDS)
    put("words", words?.takeIf { recipe.kind == CreationWhen.Words && it.isNotEmpty() })
    put("make", recipe.make.id)
    put("look", recipe.look.id)
  }

  private fun creation(json: JsonObject): Creation? {
    val id = json.id("id") ?: return null
    val (kind, make, look) = parts(json) ?: return null
    val photos = photos(json, make)
    // The server leaves out what has too few; one that could not be read here must not make an empty page.
    val fewest = when (make) {
      CreationMake.Styled -> 1
      CreationMake.Film -> Film.MIN_PHOTOS
      else -> Collage.MIN_PHOTOS
    }
    if (photos.size < fewest || photos.size != (json["photos"] as? JsonArray)?.size) return null
    return Creation(id, (json["rule"] as? JsonObject)?.let(::rule), kind, CreationPicture(make, look, photos, place(json)))
  }

  private fun rule(json: JsonObject): CreationRule? {
    val id = json.id("id") ?: return null
    val (kind, make, look) = parts(json) ?: return null
    val often = CreationOften.entries.find { it.id == json.text("often") } ?: return null
    return CreationRule(
      id,
      CreationRecipe(kind, json.id("personId"), json.text("words"), make, look),
      ServerText.line(json.text("name")),
      often,
      json.bool("isEnabled") ?: true,
      json.text("fixedKey"),
    )
  }

  private fun parts(json: JsonObject): Triple<CreationWhen, CreationMake, CreationLook>? {
    val kind = CreationWhen.entries.find { it.id == json.text("when") } ?: return null
    val make = CreationMake.entries.find { it.id == json.text("make") } ?: return null
    val look = CreationLook.entries.find { it.id == json.text("look") } ?: return null
    return Triple(kind, make, look)
  }

  private fun photos(json: JsonObject, make: CreationMake): List<CreationPhoto> {
    val most = if (make == CreationMake.Film) Film.MAX_PHOTOS else Collage.MAX_PHOTOS
    return json.rows("photos").take(most).mapNotNull { photo ->
      val id = photo.id("id") ?: return@mapNotNull null
      val taken = photo.time("takenAt") ?: return@mapNotNull null
      // A local time written as UTC.
      val year = Instant.ofEpochMilli(taken).atOffset(ZoneOffset.UTC).year
      CreationPhoto(
        id, year, photo.text("thumbhash")?.takeIf { it.length <= LONGEST_HASH }, photo.int("width"), photo.int("height"),
        photo.int("duration")?.let { maxOf(0, it) / 1000.0 },
      )
    }
  }

  private fun place(json: JsonObject): String? = ServerText.line(json.text("place")).ifEmpty { null }

  private companion object {
    const val LONGEST_HASH = 100
  }
}
