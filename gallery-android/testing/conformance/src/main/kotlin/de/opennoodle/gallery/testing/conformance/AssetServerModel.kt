package de.opennoodle.gallery.testing.conformance

import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The server's assets, as far as they can be changed: what it takes, what it refuses, and what it streams afterwards. One photo
 * of a request that is not the user's refuses all of it, as the real one does.
 */
class AssetServerModel(private val server: SyncServerModel, private val user: String = "viewer") {
  class Asset(var fields: JsonObject, var removed: Boolean = false)

  private val model get() = server.streams as SyncServerModel.Model
  private val assets = LinkedHashMap<String, Asset>()
  private val names = HashMap<String, String>()

  /** What was asked for, as "PATCH /assets {…}" with names for ids. */
  val calls = CopyOnWriteArrayList<String>()

  /** Instead of the answer, when it gives one. */
  var instead: (String) -> MockResponse? = { null }

  /** Before the answer is sent. */
  var delay: (String) -> Unit = { }

  /** Whether deleting for good is done by the time it is streamed. */
  var deletesAtOnce = true

  init {
    server.other = ::answer
  }

  fun name(name: String): String = id(name).also { names[it] = name }

  /** Taken on [day] of January 2024. */
  @Synchronized
  fun asset(name: String, day: Int = 1, owner: String = user, vararg more: Pair<String, Any?>) {
    val at = "2024-01-%02dT12:00:00.000Z".format(day)
    val fields = JsonObject(
      data(
        "id" to name(name), "checksum" to Base64.getEncoder().encodeToString(name.toByteArray()), "originalFileName" to name,
        "type" to "IMAGE", "visibility" to "timeline", "ownerId" to name(owner), "isFavorite" to false, "isEdited" to false,
        "createdAt" to at, "fileCreatedAt" to at, "fileModifiedAt" to at, "localDateTime" to at, "height" to 3, "width" to 4,
      ) + data(*more),
    )
    assets[name] = Asset(fields)
    stream(name)
    exif(name)
  }

  fun exif(name: String, vararg more: Pair<String, Any?>) =
    model.put("AssetExifV1", JsonObject(data("assetId" to name(name), "city" to "Berlin") + data(*more)), "assetId")

  @Synchronized
  fun change(name: String, vararg more: Pair<String, Any?>) {
    val asset = assets.getValue(name)
    asset.fields = JsonObject(asset.fields + data(*more))
    stream(name)
  }

  @Synchronized
  fun field(name: String, field: String): String? = (assets.getValue(name).fields[field] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

  @Synchronized
  fun has(name: String) = assets.getValue(name).let { !it.removed }

  private fun stream(name: String) {
    val asset = assets.getValue(name)
    model.put(if (owner(name) == user) "AssetV2" else "PartnerAssetV2", asset.fields)
  }

  private fun owner(name: String) = names[assets[name]?.fields?.get("ownerId")?.jsonPrimitive?.content]

  private fun answer(request: RecordedRequest): MockResponse {
    val path = request.url.encodedPath.removePrefix("/api")
    val text = request.body?.utf8().orEmpty()
    val body = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
    val call = named("${request.method} $path" + if (text.startsWith("{")) " $text" else "")
    calls += call
    delay(call)
    return instead(call) ?: synchronized(this) { handle(request.method, path.split('/').drop(1), body) }
  }

  private fun named(text: String) = names.entries.fold(text) { out, (id, name) -> out.replace(id, name) }

  private fun JsonObject.names(key: String) = getValue(key).jsonArray.map { names[it.jsonPrimitive.content] ?: it.jsonPrimitive.content }

  private fun handle(method: String, path: List<String>, body: JsonObject): MockResponse = when {
    method == "PUT" && path == listOf("assets", "favorites") -> forAll(body.names("ids"), { true }) { favorite(it, body.getValue("isFavorite").jsonPrimitive.boolean) }
    method == "PATCH" && path == listOf("assets") -> forAll(body.names("ids"), ::isMine) { update(it, body) }
    method == "PATCH" && path.size == 2 && path[0] == "assets" -> forAll(listOf(names.getValue(path[1])), ::isMine, JsonObject(emptyMap())) { update(it, body) }
    method == "DELETE" && path == listOf("assets") -> forAll(body.names("ids"), ::isMine) { delete(it, body.getValue("force").jsonPrimitive.boolean) }
    method == "POST" && path == listOf("trash", "restore", "assets") -> forAll(body.names("ids"), ::isMine, data("count" to body.names("ids").size)) { change(it, "deletedAt" to null) }
    method == "POST" && path == listOf("trash", "empty") -> all(trash()) { delete(it, true) }
    method == "POST" && path == listOf("trash", "restore") -> all(trash()) { change(it, "deletedAt" to null) }
    method == "POST" && path == listOf("stacks") -> stack(body.names("assetIds"))
    method == "DELETE" && path == listOf("stacks") -> unstack(body.names("ids"))
    method == "PATCH" && path[0] == "stacks" -> {
      model.put("StackV1", stackData(names.getValue(path[1]), names.getValue(body.getValue("primaryAssetId").jsonPrimitive.content)))
      SyncServerModel.json(JsonObject(emptyMap()))
    }
    method == "PUT" && path == listOf("tags") ->
      SyncServerModel.json(JsonArray(body.getValue("tags").jsonArray.map { data("id" to name(it.jsonPrimitive.content)) }))
    method == "PUT" && path == listOf("tags", "assets") -> {
      val (mine, others) = body.names("assetIds").partition(::isMine)
      SyncServerModel.json(
        JsonObject(data("count" to mine.size * body.getValue("tagIds").jsonArray.size) + ("skippedAssetIds" to JsonArray(others.map { JsonPrimitive(id(it)) }))),
      )
    }
    method == "DELETE" && path.last() == "assets" -> SyncServerModel.json(
      JsonArray(body.names("ids").map { name -> if (isMine(name)) data("id" to id(name), "success" to true) else data("id" to id(name), "success" to false, "error" to "no_permission") }),
    )
    method == "PATCH" && path[0] == "albums" -> SyncServerModel.json(JsonObject(emptyMap()))
    method == "POST" && path == listOf("users", "profile-image") -> SyncServerModel.json(data("userId" to id(user), "profileChangedAt" to "2026-02-03T04:05:06.000Z"), 201)
    else -> SyncServerModel.json(data("message" to "Cannot $method /api/${path.joinToString("/")}"), 404)
  }

  private fun isMine(name: String) = owner(name) == user && assets[name]?.removed == false
  private fun trash() = assets.keys.filter { isMine(it) && field(it, "deletedAt") != null }

  private fun forAll(of: List<String>, allowed: (String) -> Boolean, answer: JsonElement? = null, change: (String) -> Unit): MockResponse {
    if (!of.all { it in assets && allowed(it) }) return SyncServerModel.json(data("message" to "Not found or no asset.update access"), 400)
    of.forEach(change)
    return if (answer == null) MockResponse.Builder().code(204).build() else SyncServerModel.json(answer)
  }

  private fun all(of: List<String>, change: (String) -> Unit): MockResponse {
    of.forEach(change)
    return SyncServerModel.json(data("count" to of.size))
  }

  /** Streamed as the viewer's own, not as a change of the photo. */
  private fun favorite(name: String, favorite: Boolean) {
    val asset = assets.getValue(name)
    asset.fields = JsonObject(asset.fields + data("isFavorite" to favorite))
    model.put(if (favorite) "AssetFavoriteV1" else "AssetFavoriteDeleteV1", data("assetId" to id(name)), "assetId")
  }

  private fun update(name: String, body: JsonObject) {
    val fields = body.filterKeys { it in setOf("visibility", "isFavorite") }
    if (fields.isNotEmpty()) {
      val asset = assets.getValue(name)
      asset.fields = JsonObject(asset.fields + fields)
      stream(name)
    }
    val exif = body.filterKeys { it in setOf("rating", "description", "latitude", "longitude", "dateTimeOriginal") }
    if (exif.isNotEmpty()) model.put("AssetExifV1", JsonObject(data("assetId" to id(name), "city" to "Paris") + exif), "assetId")
  }

  private fun delete(name: String, force: Boolean) {
    if (!force || !deletesAtOnce) return change(name, "deletedAt" to "2024-06-01T00:00:00.000Z")
    assets.getValue(name).removed = true
    model.remove("AssetDeleteV1", data("assetId" to id(name))) { type, data -> type.startsWith("Asset") && id(name) in data.values.map { (it as? JsonPrimitive)?.content } }
  }

  private var stacks = 0

  private fun stackData(stack: String, cover: String) =
    data("id" to name(stack), "createdAt" to "2024-01-01T00:00:00.000Z", "updatedAt" to "2024-01-01T00:00:00.000Z", "ownerId" to id(user), "primaryAssetId" to id(cover))

  private fun stack(of: List<String>): MockResponse {
    if (!of.all(::isMine)) return SyncServerModel.json(data("message" to "Not found or no asset.update access"), 400)
    val stack = "stack ${++stacks}"
    model.put("StackV1", stackData(stack, of.first()))
    of.forEach { change(it, "stackId" to id(stack)) }
    return SyncServerModel.json(
      JsonObject(data("id" to id(stack), "primaryAssetId" to id(of.first())) + ("assets" to JsonArray(of.map { data("id" to id(it)) }))), 201,
    )
  }

  private fun unstack(stacks: List<String>): MockResponse {
    for (stack in stacks) {
      model.remove("StackDeleteV1", data("stackId" to id(stack))) { type, data -> type == "StackV1" && data["id"]?.jsonPrimitive?.content == id(stack) }
      assets.keys.filter { field(it, "stackId") == id(stack) }.forEach { change(it, "stackId" to null) }
    }
    return MockResponse.Builder().code(204).build()
  }
}
