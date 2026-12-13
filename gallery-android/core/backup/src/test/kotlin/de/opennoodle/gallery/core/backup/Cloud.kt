package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.json
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * As much of a server as a backup talks to, with its rules: one asset per owner and bytes, the checksum looked up before the body
 * is read, resolved duplicates (Gallery), bytes compared with the checksum that came with them (Gallery), quota, stacks, albums.
 */
class Cloud(private val isGallery: Boolean = true) : Dispatcher(), AutoCloseable {
  class Asset(
    val id: String, val owner: String, val sha1: String, val bytes: ByteArray, val name: String, val fields: Map<String, String>,
  ) {
    var trashed = false
    var visibility = "timeline"
    var stack: String? = null
  }

  class User(val name: String) {
    val id = SyncServerModel.id(name)
    val key = AccountKey(RemoteId.parse(id)!!, "here")

    /** What the token of each of its sign-ins begins with. */
    val token = "token-$name"
    var quota: Long? = null
    val sync = SyncServerModel.Model()
  }

  /** [client] is the token: one for each sign-in of a user. */
  sealed interface Event {
    val user: String

    /** Asked about, and what the answer was. */
    data class Checked(override val user: String, val client: String, val sha1: String, val wanted: Boolean) : Event

    /** A whole body came. [created] is false when it was a duplicate. */
    data class Uploaded(override val user: String, val client: String, val sha1: String, val created: Boolean, val name: String) : Event

    data class Rejected(override val user: String, val why: String) : Event
    data class Stacked(override val user: String, val ids: List<String>) : Event
    data class Deleted(override val user: String, val path: String) : Event
  }

  val web = MockWebServer().also { it.dispatcher = this }
  val users = LinkedHashMap<String, User>()
  val assets = LinkedHashMap<String, Asset>()

  /** Owner and bytes of resolved duplicates, with the asset that is kept instead. */
  val tombstones = LinkedHashMap<Pair<String, String>, String>()
  val albums = LinkedHashMap<String, MutableList<String>>()

  /** Of [albums]: those that are listed, with whose they are. One made by a request is listed. */
  class AlbumInfo(val owner: String, val name: String, val createdAt: String)

  val listed = LinkedHashMap<String, AlbumInfo>()
  private var made = 0

  /** An album of [user]'s, as if made elsewhere. */
  @Synchronized
  fun album(user: User, name: String, vararg assets: Asset): String {
    val id = SyncServerModel.id("album ${made}")
    listed[id] = AlbumInfo(user.id, name, "2024-01-01T12:00:00.${"%03d".format(made++)}Z")
    albums[id] = assets.mapTo(ArrayList()) { it.id }
    return id
  }

  /** The names of [user]'s albums, with the names of what is in them. */
  @Synchronized
  fun albumsOf(user: User): Map<String, List<String>> =
    listed.filter { it.value.owner == user.id }.entries.groupBy({ it.value.name }) { entry -> albums.getValue(entry.key).map { assets[it]?.name ?: "?" }.sorted() }
      .mapValues { (_, lists) -> lists.singleOrNull() ?: lists.flatMap { listOf("--") + it } }
  val spaces = LinkedHashMap<String, MutableList<String>>()
  val events = CopyOnWriteArrayList<Event>()
  val requests = CopyOnWriteArrayList<String>()
  val headers = CopyOnWriteArrayList<String?>()

  /** Tokens that are good no more. */
  val ended = CopyOnWriteArrayList<String>()
  var types: List<String>? = listOf(".jpg", ".mp4", ".png")
  private var stacks = 0

  /** Instead of handling a request; null to handle it. */
  @Volatile var before: (RecordedRequest) -> MockResponse? = { null }

  /** In the place of the answer, once the request was handled. */
  @Volatile var after: (RecordedRequest, MockResponse) -> MockResponse = { _, answer -> answer }

  fun start() = apply { web.start() }

  val address: HttpUrl get() = web.url("/api")

  fun user(name: String) = users.getOrPut(name) { User(name) }

  @Synchronized
  fun of(user: User) = assets.values.filter { it.owner == user.id }

  fun used(user: User) = of(user).sumOf { it.bytes.size.toLong() }

  // What others do to it

  @Synchronized
  fun store(user: User, bytes: ByteArray, name: String = "x.jpg", id: String = UUID.randomUUID().toString(), fields: Map<String, String> = emptyMap()): Asset {
    val asset = Asset(id, user.id, hex(bytes), bytes, name, fields)
    assets[id] = asset
    announce(asset)
    return asset
  }

  private fun announce(asset: Asset) = users.values.single { it.id == asset.owner }.sync.put(
    "AssetV2",
    data(
      "id" to asset.id, "checksum" to Base64.getEncoder().encodeToString(bytes(asset.sha1)), "originalFileName" to asset.name, "type" to "IMAGE",
      "visibility" to asset.visibility, "ownerId" to asset.owner, "isFavorite" to false, "isEdited" to false, "createdAt" to NOON,
      "deletedAt" to if (asset.trashed) NOON else null, "fileCreatedAt" to NOON, "fileModifiedAt" to NOON, "localDateTime" to NOON, "duration" to null,
      "height" to 3, "width" to 4, "libraryId" to null, "livePhotoVideoId" to null, "stackId" to asset.stack, "thumbhash" to null,
    ),
  )

  @Synchronized
  fun change(asset: Asset, block: Asset.() -> Unit) {
    asset.block()
    announce(asset)
  }

  @Synchronized
  fun delete(asset: Asset) {
    assets -= asset.id
    tombstones.values.removeAll { it == asset.id }
    users.values.single { it.id == asset.owner }.sync
      .remove("AssetDeleteV1", data("assetId" to asset.id)) { type, row -> type == "AssetV2" && row.getValue("id").jsonPrimitive.content == asset.id }
  }

  /** The user resolved two duplicates: [kept] stays, and the bytes of [gone] are known as its. */
  @Synchronized
  fun resolve(kept: Asset, gone: Asset) {
    delete(gone)
    tombstones[gone.owner to gone.sha1] = kept.id
  }

  /** As if the last of what was stored had never been, and nobody were told. */
  @Synchronized
  fun restore(keep: (Asset) -> Boolean) {
    for (asset in assets.values.toList()) if (!keep(asset)) assets -= asset.id
    tombstones.values.removeAll { it !in assets }
  }

  private fun find(owner: String, sha1: String): Pair<String, Boolean>? =
    assets.values.firstOrNull { it.owner == owner && it.sha1 == sha1 }?.let { it.id to it.trashed }
      ?: tombstones[owner to sha1]?.takeIf { isGallery }?.let { it to false }

  // Requests

  override fun dispatch(request: RecordedRequest): MockResponse {
    requests += "${request.method} ${request.url.encodedPath}"
    if (request.method == "DELETE") events += Event.Deleted("?", request.url.encodedPath)
    before(request)?.let { return it }
    return after(request, synchronized(this) { handle(request) })
  }

  private fun handle(request: RecordedRequest): MockResponse {
    val path = request.url.encodedPath.removePrefix("/api")
    if (path == "/server/ping") return ok("res" to "pong")
    if (path == "/server/version") return if (isGallery) ok("major" to 5, "minor" to 12, "patch" to 0) else ok("major" to 3, "minor" to 4, "patch" to 2)
    val credentials = request.headers["Cookie"].orEmpty() + request.headers["Authorization"].orEmpty()
    val client = Regex("token-[a-z0-9-]+").find(credentials)?.value ?: return error(401, "Invalid user token")
    val user = users.values.firstOrNull { client.startsWith("${it.token}-") && client !in ended } ?: return error(401, "Invalid user token")
    val parts = path.trim('/').split('/')
    return when {
      path == "/users/me" -> json(data("id" to user.id, "quotaSizeInBytes" to user.quota, "quotaUsageInBytes" to used(user)))
      path == "/server/features" -> ok("syncRequestTypes" to JsonArray(listOf("AssetsV2", "StacksV1", "AlbumsV2", "UsersV1").map(::JsonPrimitive)))
      path == "/server/media-types" -> types?.let {
        ok("image" to JsonArray(it.filter { t -> t != ".mp4" }.map(::JsonPrimitive)), "video" to JsonArray(it.filter { t -> t == ".mp4" }.map(::JsonPrimitive)), "sidecar" to JsonArray(listOf(JsonPrimitive(".xmp"))))
      } ?: error(404, "Cannot GET /api/server/media-types")
      path == "/sync/stream" -> body(request).let { body ->
        user.sync.stream(client, body["reset"]?.jsonPrimitive?.content == "true")
      }
      path == "/sync/ack" -> {
        user.sync.acked(client, body(request).getValue("acks").jsonArray.map { it.jsonPrimitive.content })
        MockResponse.Builder().code(204).build()
      }
      path == "/assets/bulk-upload-check" -> check(user, client, body(request))
      path == "/assets" && request.method == "POST" -> upload(user, client, request)
      path == "/stacks" -> stack(user, body(request))
      parts.size == 2 && parts[0] == "assets" -> asset(user, parts[1])
      path == "/albums" && request.method == "GET" -> json(
        JsonArray(
          listed.map { (id, info) ->
            // As servers of 3.x answer: the owner only among the album's users.
            data(
              "id" to id, "albumName" to info.name, "createdAt" to info.createdAt, "assetCount" to albums.getValue(id).size,
              "albumUsers" to JsonArray(listOf(data("user" to data("id" to info.owner), "role" to "owner"))),
            )
          },
        ),
      )
      path == "/albums" && request.method == "POST" -> {
        val name = body(request).getValue("albumName").jsonPrimitive.content
        val id = SyncServerModel.id("album ${made}")
        listed[id] = AlbumInfo(user.id, name, "2024-01-01T12:00:00.${"%03d".format(made++)}Z")
        albums[id] = ArrayList()
        json(data("id" to id, "albumName" to name, "createdAt" to listed.getValue(id).createdAt, "assetCount" to 0), 201)
      }
      parts.size == 2 && parts[0] == "albums" && request.method == "DELETE" -> {
        if (listed[parts[1]]?.owner != user.id) return error(400, "Not found or no album.delete access")
        listed -= parts[1]
        albums -= parts[1]
        MockResponse.Builder().code(204).build()
      }
      parts.size == 3 && parts[0] == "albums" && request.method == "PUT" -> {
        val album = albums[parts[1]] ?: return error(400, "Not found or no albumAsset.create access")
        json(JsonArray(ids(request, "ids").map { data("id" to it, "success" to (it !in album), "error" to if (it in album) "duplicate" else null).also { _ -> if (it !in album) album += it } }))
      }
      parts.size == 3 && parts[0] == "shared-spaces" -> {
        val space = spaces[parts[1]] ?: return error(400, "Not found or no access")
        space += ids(request, "assetIds")
        MockResponse.Builder().code(204).build()
      }
      else -> error(404, "Cannot ${request.method} ${request.url.encodedPath}")
    }
  }

  private fun check(user: User, client: String, body: JsonObject): MockResponse = ok(
    "results" to JsonArray(
      body.getValue("assets").jsonArray.map { it.jsonObject }.map { asked ->
        val sha1 = asked.getValue("checksum").jsonPrimitive.content
        val found = find(user.id, sha1)
        events += Event.Checked(user.name, client, sha1, found == null)
        if (found == null) data("id" to asked["id"], "action" to "accept")
        else data("id" to asked["id"], "action" to "reject", "reason" to "duplicate", "assetId" to found.first, "isTrashed" to found.second)
      },
    ),
  )

  private fun asset(user: User, id: String): MockResponse {
    val asset = assets[id]?.takeIf { it.owner == user.id && it.visibility != "locked" } ?: return error(400, "Not found or no asset.read access")
    return json(data("id" to id, "ownerId" to asset.owner, "checksum" to Base64.getEncoder().encodeToString(bytes(asset.sha1)), "isTrashed" to asset.trashed, "visibility" to asset.visibility))
  }

  private fun upload(user: User, client: String, request: RecordedRequest): MockResponse {
    val said = request.headers["x-immich-checksum"]
    headers += said
    val form = Form.parse(request)
    val sha1 = hex(form.file)
    find(user.id, said.orEmpty())?.let { (id, _) ->
      events += Event.Uploaded(user.name, client, said!!, false, form.fileName)
      return ok("id" to id, "status" to "duplicate")
    }
    fun reject(why: String, code: Int = 400): MockResponse {
      events += Event.Rejected(user.name, why)
      return error(code, why)
    }
    if (types?.none { form.fileName.lowercase().endsWith(it.lowercase()) } == true) return reject("Unsupported file type ${form.fileName}")
    if (form.file.isEmpty()) return reject("File is empty")
    if (isGallery && said != null && said != sha1) return reject("Checksum mismatch")
    user.quota?.let { if (it < used(user) + form.file.size) return reject("Quota has been exceeded!") }
    find(user.id, sha1)?.let { (id, _) ->
      events += Event.Uploaded(user.name, client, sha1, false, form.fileName)
      return ok("id" to id, "status" to "duplicate")
    }
    val asset = store(user, form.file, form.fileName, fields = form.fields)
    events += Event.Uploaded(user.name, client, sha1, true, form.fileName)
    return json(data("id" to asset.id, "status" to "created"), 201)
  }

  private fun stack(user: User, body: JsonObject): MockResponse {
    val ids = body.getValue("assetIds").jsonArray.map { it.jsonPrimitive.content }
    if (ids.size < 2 || ids.toSet().size != ids.size) return error(400, "a stack of one")
    val members = ids.map { id -> assets[id]?.takeIf { it.owner == user.id } ?: return error(400, "Not found or no asset.update access") }
    val id = SyncServerModel.id("stack ${stacks++}")
    for (asset in members) change(asset) { stack = id }
    events += Event.Stacked(user.name, ids)
    return json(data("id" to id, "primaryAssetId" to ids[0], "assets" to JsonArray(emptyList())), 201)
  }

  override fun close() {
    super.close()
    web.close()
  }

  /** The parts of a form, which has to end as one. */
  class Form(val fields: Map<String, String>, val fileName: String, val file: ByteArray) {
    companion object {
      fun parse(request: RecordedRequest): Form {
        val boundary = request.headers["Content-Type"]!!.substringAfter("boundary=")
        // One character per byte.
        val text = String(request.body!!.toByteArray(), Charsets.ISO_8859_1)
        check(text.endsWith("\r\n--$boundary--\r\n")) { "a form without an end was taken for one" }
        val fields = LinkedHashMap<String, String>()
        var name: String? = null
        var file: ByteArray? = null
        for (part in text.removeSuffix("--\r\n").split("--$boundary").drop(1).dropLast(1)) {
          val content = part.substringAfter("\r\n\r\n").removeSuffix("\r\n")
          val field = part.substringAfter("name=\"").substringBefore('"')
          if (field == "assetData") {
            name = String(part.substringAfter("filename=\"").substringBefore('"').toByteArray(Charsets.ISO_8859_1))
            file = content.toByteArray(Charsets.ISO_8859_1)
          } else {
            fields[field] = content
          }
        }
        return Form(fields, name!!, file!!)
      }
    }
  }

  companion object {
    const val NOON = "2024-01-01T12:00:00.000Z"

    fun hex(bytes: ByteArray) = Sha1(Sha1.digest().digest(bytes)).hex

    fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** Numbered, as the server does and no proxy. */
    fun error(code: Int, message: String) = json(data("message" to message), code).newBuilder().addHeader("X-Correlation-ID", "x").build()

    private fun ok(vararg values: Pair<String, Any?>) = json(data(*values))

    private fun body(request: RecordedRequest) = Json.parseToJsonElement(request.body!!.utf8()).jsonObject

    private fun ids(request: RecordedRequest, name: String): List<String> = body(request).getValue(name).jsonArray.map { it.jsonPrimitive.content }
  }
}
