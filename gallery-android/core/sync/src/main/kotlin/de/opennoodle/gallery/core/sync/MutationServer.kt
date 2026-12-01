package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/** What changes assets on the server. Read by hand, like a sync: the answers of older servers have fewer fields. */
internal class MutationServer(private val transport: HttpTransport, private val viewerFavorites: () -> Boolean) {
  /** Declared: the viewer's own favorite. Else the older way, which takes own photos only. */
  suspend fun setFavorites(assets: List<RemoteId>, favorite: Boolean) {
    val body = arrayOf("ids" to ids(assets), "isFavorite" to JsonPrimitive(favorite))
    if (viewerFavorites()) call("PUT", listOf("assets", "favorites"), *body) else call("PUT", ASSETS, *body)
  }

  suspend fun setVisibility(assets: List<RemoteId>, visibility: String) =
    call("PUT", ASSETS, "ids" to ids(assets), "visibility" to JsonPrimitive(visibility))

  suspend fun delete(assets: List<RemoteId>, force: Boolean) = call("DELETE", ASSETS, "ids" to ids(assets), "force" to JsonPrimitive(force))

  suspend fun restore(assets: List<RemoteId>) = call("POST", listOf("trash", "restore", "assets"), "ids" to ids(assets))

  /** Returns how many. */
  suspend fun emptyTrash(): Int = json("POST", listOf("trash", "empty")).int("count")

  suspend fun restoreTrash(): Int = json("POST", listOf("trash", "restore")).int("count")

  suspend fun setDateTime(assets: List<RemoteId>, at: OffsetDateTime) =
    call("PUT", ASSETS, "ids" to ids(assets), "dateTimeOriginal" to JsonPrimitive(DATE_TIME.format(at)))

  suspend fun setLocation(assets: List<RemoteId>, latitude: Double, longitude: Double) =
    call("PUT", ASSETS, "ids" to ids(assets), "latitude" to JsonPrimitive(latitude), "longitude" to JsonPrimitive(longitude))

  suspend fun setDescription(asset: RemoteId, text: String) = call("PUT", ASSETS + "$asset", "description" to JsonPrimitive(text))

  suspend fun setRating(asset: RemoteId, rating: Int?) =
    call("PUT", ASSETS + "$asset", "rating" to (rating?.let(::JsonPrimitive) ?: JsonNull))

  suspend fun createTags(names: Collection<String>): List<RemoteId> =
    list(json("PUT", listOf("tags"), "tags" to JsonArray(names.map(::JsonPrimitive)))).mapNotNull { it.id("id") }

  /** How many, and the photos the server left out: those that are not the viewer's to tag. */
  suspend fun tag(assets: List<RemoteId>, tags: Collection<RemoteId>): Pair<Int, Set<RemoteId>> {
    val answer = json("PUT", listOf("tags", "assets"), "tagIds" to ids(tags), "assetIds" to ids(assets))
    val skipped = ((answer as? JsonObject)?.get("skippedAssetIds") as? JsonArray).orEmpty().mapNotNullTo(HashSet()) { id(it) }
    return answer.int("count") to skipped
  }

  suspend fun untag(tag: RemoteId, assets: List<RemoteId>): Map<RemoteId, AppError> = refused(json("DELETE", listOf("tags", "$tag", "assets"), "ids" to ids(assets)))

  suspend fun removeFromAlbum(album: RemoteId, assets: List<RemoteId>): Map<RemoteId, AppError> =
    refused(json("DELETE", listOf("albums", "$album", "assets"), "ids" to ids(assets)))

  suspend fun setAlbumCover(album: RemoteId, asset: RemoteId) =
    call("PATCH", listOf("albums", "$album"), "albumThumbnailAssetId" to JsonPrimitive("$asset"))

  class Stacked(val id: RemoteId, val cover: RemoteId, val members: List<RemoteId>)

  /** Null when it is done and the answer cannot be read: the next sync says what it is. */
  suspend fun stack(assets: List<RemoteId>): Stacked? {
    val answer = json("POST", STACKS, "assetIds" to ids(assets)) as? JsonObject ?: return null
    return Stacked(answer.id("id") ?: return null, answer.id("primaryAssetId") ?: return null, list(answer["assets"]).mapNotNull { it.id("id") })
  }

  suspend fun unstack(stacks: Collection<RemoteId>) = call("DELETE", STACKS, "ids" to ids(stacks))

  suspend fun setStackCover(stack: RemoteId, asset: RemoteId) = call("PUT", STACKS + "$stack", "primaryAssetId" to JsonPrimitive("$asset"))

  private suspend fun call(method: String, path: List<String>, vararg body: Pair<String, JsonElement>): Unit =
    transport.execute(ApiRequest(method, path, body = JsonObject(body.toMap()).toString())).let { }

  private suspend fun json(method: String, path: List<String>, vararg body: Pair<String, JsonElement>): JsonElement? {
    val text = transport.execute(ApiRequest(method, path, body = if (body.isEmpty()) null else JsonObject(body.toMap()).toString()))
    return try {
      Json.parseToJsonElement(text)
    } catch (_: SerializationException) {
      null
    }
  }

  /** One answer per photo. What is already as asked is no failure. */
  private fun refused(answer: JsonElement?): Map<RemoteId, AppError> = buildMap {
    for (item in list(answer)) {
      val asset = item.id("id") ?: continue
      if ((item["success"] as? JsonPrimitive)?.booleanOrNull != false) continue
      when (val reason = (item["error"] as? JsonPrimitive)?.content) {
        "duplicate" -> Unit
        "not_found" -> Unit
        "no_permission" -> put(asset, AppError.Forbidden)
        else -> put(asset, AppError.Validation(reason))
      }
    }
  }

  private fun ids(ids: Collection<RemoteId>) = JsonArray(ids.map { JsonPrimitive("$it") })
  private fun list(json: JsonElement?) = (json as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
  private fun id(json: JsonElement?) = (json as? JsonPrimitive)?.content?.let(RemoteId::parse)
  private fun JsonObject.id(name: String) = id(get(name))
  private fun JsonElement?.int(name: String) = ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.intOrNull ?: 0

  companion object {
    private val ASSETS = listOf("assets")
    private val STACKS = listOf("stacks")

    /** With the offset always in numbers, as the Flutter app sends it. */
    private val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSxxx")

    /**
     * One photo of a request that is not the user's to change refuses all of it, so the rest may go without it. A 400 about what
     * was asked refuses every photo alike.
     */
    fun mayBeAboutOne(error: AppError): Boolean = when (error) {
      AppError.Forbidden, AppError.Gone -> true
      is AppError.Validation -> error.message.orEmpty().startsWith("Not found or no ")
      else -> false
    }

    fun errorOf(e: Exception): AppError = if (e is AppException) e.error else AppError.Bug(e)
  }
}
