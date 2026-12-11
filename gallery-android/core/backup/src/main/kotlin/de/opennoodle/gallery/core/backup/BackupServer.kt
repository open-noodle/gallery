package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.http.Most
import de.opennoodle.gallery.core.http.ServerJson
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.ServerUnavailable
import de.opennoodle.gallery.core.http.text
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.time.Duration
import java.util.Base64
import kotlin.coroutines.resume

/** What the server says about some bytes before they are sent. */
internal sealed interface CheckAnswer {
  data object Wanted : CheckAnswer

  /** It has [id], which need not have these bytes: Gallery keeps one of several duplicates, and says so for the others. */
  data class Has(val id: RemoteId, val isTrashed: Boolean) : CheckAnswer

  data class Refused(val reason: String?) : CheckAnswer
}

/** What the server says about an asset by its id. */
internal sealed interface AssetAnswer {
  data class Found(val owner: RemoteId?, val sha1: Sha1?, val isTrashed: Boolean) : AssetAnswer

  /** It does not exist, or it is in the locked folder. The server does not say which. */
  data object Unreadable : AssetAnswer
}

/** How an upload ended. */
internal sealed interface Sent {
  /** [created] is false when the server had it, or had something else that it keeps instead. */
  data class Taken(val id: RemoteId, val created: Boolean) : Sent

  /** Nothing of it went out: no network, no server, the session is over. */
  data class NotSent(val error: AppError) : Sent

  /** The connection or the server failed on the way. It may have it. */
  data class Unknown(val error: AppError) : Sent

  /** The body stopped itself. The server does not have it. */
  data class GivenUp(val why: GaveUp, val actual: Sha1? = null) : Sent

  /** Stopped from outside, at whatever point. The server may have it. */
  data class Aborted(val why: GaveUp) : Sent

  /** The server does not want it. */
  data class Refused(val why: Refusal, val message: String?) : Sent
}

internal enum class Refusal { Quota, Mismatch, TooLarge, Rejected, Unauthorized }

internal class UploadRequest(
  val sha1: Sha1, val name: String, val fields: List<Pair<String, String>>, val size: Long, val open: () -> UploadFile,
  val isStillThere: () -> Boolean, val isWithdrawn: () -> Boolean, val onProgress: (Long) -> Unit,
)

/** An album of the user's own, as the server lists it. */
internal data class ServerAlbum(val id: RemoteId, val name: String, val createdAt: String, val assetCount: Int)

/** What the server said of one asset that was to go into an album. */
internal enum class Added { Added, Already, Refused }

/** The account's room. Null where there is no limit. */
internal data class Room(val left: Long?)

/** The server's side of a backup, for one session. Fails with [AppException]. */
internal class BackupServer(connection: ServerConnection, private val session: Session, private val uploads: OkHttpClient) {
  private val transport: HttpTransport = connection.transport(session)
  private val newUpload = { connection.request(session, listOf("assets")) }

  /** In the order of [sha1s]; null where the server gave no answer. */
  suspend fun check(sha1s: List<Sha1>): List<CheckAnswer?> {
    val body = buildJsonObject {
      put("assets", JsonArray(sha1s.map { JsonObject(mapOf("id" to JsonPrimitive(it.hex), "checksum" to JsonPrimitive(it.hex))) }))
    }
    val answer = call("POST", listOf("assets", "bulk-upload-check"), body).json() as? JsonObject
    val results = (answer?.get("results") as? JsonArray ?: undecodable()).filterIsInstance<JsonObject>().associateBy { it.text("id") }
    return sha1s.map { sha1 ->
      val result = results[sha1.hex] ?: return@map null
      val id = result.text("assetId")?.let(RemoteId::parse)
      when {
        result.text("action") == "accept" -> CheckAnswer.Wanted
        id != null -> CheckAnswer.Has(id, result.boolean("isTrashed") ?: false)
        else -> CheckAnswer.Refused(ServerText.lines(result.text("reason")))
      }
    }
  }

  suspend fun asset(id: RemoteId): AssetAnswer {
    val asset = try {
      call("GET", listOf("assets", "$id")).json() as? JsonObject ?: undecodable()
    } catch (e: AppException) {
      // "Not found or no asset.read access" is a 400.
      if (e.error is AppError.Validation || e.error == AppError.Gone || e.error == AppError.Forbidden) return AssetAnswer.Unreadable
      throw e
    }
    return AssetAnswer.Found(asset.text("ownerId")?.let(RemoteId::parse), asset.text("checksum")?.let(::checksum), asset.boolean("isTrashed") ?: false)
  }

  suspend fun stack(top: RemoteId, below: RemoteId) {
    call("POST", listOf("stacks"), buildJsonObject { put("assetIds", ids(top, below)) })
  }

  suspend fun addToAlbum(album: RemoteId, asset: RemoteId) {
    val results = call("PUT", listOf("albums", "$album", "assets"), buildJsonObject { put("ids", ids(asset)) }).json() as? JsonArray ?: return
    val result = results.firstOrNull() as? JsonObject ?: return
    if (result.boolean("success") == false && result.text("error") != "duplicate") throw AppException(AppError.Validation(ServerText.lines(result.text("error"))))
  }

  /** The albums [owner] owns, of those the user sees. Servers of 3.x name the owner only among `albumUsers`, earlier ones in `ownerId`. */
  suspend fun albums(owner: RemoteId): List<ServerAlbum> {
    val list = call("GET", listOf("albums")).json() as? JsonArray ?: undecodable()
    return list.filterIsInstance<JsonObject>().mapNotNull { album ->
      val users = (album["albumUsers"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
      val ownerId = users.firstOrNull { it.text("role") == "owner" }?.let { (it["user"] as? JsonObject)?.text("id") }
        ?: album.text("ownerId") ?: (album["owner"] as? JsonObject)?.text("id")
      if (ownerId?.let(RemoteId::parse) != owner) return@mapNotNull null
      ServerAlbum(album.text("id")?.let(RemoteId::parse) ?: return@mapNotNull null, album.text("albumName") ?: return@mapNotNull null, album.text("createdAt").orEmpty(), album.long("assetCount")?.toInt() ?: 0)
    }
  }

  suspend fun createAlbum(name: String): ServerAlbum {
    val album = call("POST", listOf("albums"), buildJsonObject { put("albumName", name) }).json() as? JsonObject ?: undecodable()
    return ServerAlbum(album.text("id")?.let(RemoteId::parse) ?: undecodable(), name, album.text("createdAt").orEmpty(), 0)
  }

  suspend fun deleteAlbum(id: RemoteId) {
    call("DELETE", listOf("albums", "$id"))
  }

  /** In the order of [assets]. */
  suspend fun addToAlbum(album: RemoteId, assets: List<RemoteId>): List<Added> {
    val results = call("PUT", listOf("albums", "$album", "assets"), buildJsonObject { put("ids", ids(*assets.toTypedArray())) }).json() as? JsonArray ?: undecodable()
    val byId = results.filterIsInstance<JsonObject>().associateBy { it.text("id") }
    return assets.map { asset ->
      val result = byId["$asset"]
      when {
        result == null -> Added.Refused
        result.boolean("success") == true -> Added.Added
        result.text("error") == "duplicate" -> Added.Already
        else -> Added.Refused
      }
    }
  }

  suspend fun addToSpace(space: RemoteId, asset: RemoteId) {
    call("POST", listOf("shared-spaces", "$space", "assets"), buildJsonObject { put("assetIds", ids(asset)) })
  }

  /** The file extensions it takes, lower case with the dot. Null: it does not say, so all. */
  suspend fun mediaTypes(): Set<String>? {
    val types = try {
      call("GET", listOf("server", "media-types")).json() as? JsonObject ?: undecodable()
    } catch (e: AppException) {
      if (e.error == AppError.Unsupported || e.error == AppError.Gone) return null
      throw e
    }
    val lists = listOf("image", "video").map { types[it] as? JsonArray ?: return null }
    return lists.flatten().mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }
  }

  suspend fun room(): Room {
    val me = call("GET", listOf("users", "me")).json() as? JsonObject ?: undecodable()
    val quota = me.long("quotaSizeInBytes") ?: return Room(null)
    return Room(quota - (me.long("quotaUsageInBytes") ?: 0))
  }

  suspend fun upload(upload: UploadRequest): Sent {
    val body = UploadBody(upload.fields, upload.name, upload.size, upload.sha1, upload.open, upload.isStillThere, upload.isWithdrawn, upload.onProgress)
    // The server looks it up before it reads the body, and Gallery compares it with the bytes that came.
    val request = newUpload().header("x-immich-checksum", upload.sha1.hex).header("Accept", "application/json").post(body).build()
    return try {
      uploads.newCall(request).answer { code, text -> sent(code, text) }
    } catch (e: UploadGaveUp) {
      Sent.GivenUp(e.why, e.actual)
    } catch (e: IOException) {
      val error = (e as? ServerUnavailable)?.error ?: AppError.Unreachable
      if (body.started) Sent.Unknown(error) else Sent.NotSent(error)
    }
  }

  private fun sent(code: Int, text: String): Sent {
    val answer = text.json() as? JsonObject
    val message = answer.message()
    return when {
      code == 200 || code == 201 -> {
        val id = answer?.text("id")?.let(RemoteId::parse)
        val created = code == 201 && answer?.text("status") != "duplicate"
        if (id == null) Sent.Unknown(AppError.Unreachable) else Sent.Taken(id, created)
      }
      code == 401 -> Sent.Refused(Refusal.Unauthorized, message)
      code == 413 -> Sent.Refused(Refusal.TooLarge, message)
      code == 400 && message.orEmpty().startsWith("Quota ") -> Sent.Refused(Refusal.Quota, message)
      code == 400 && message == "Checksum mismatch" -> Sent.Refused(Refusal.Mismatch, message)
      // A proxy between us may say these too; nothing was stored. 408 and 429 are no opinion about the photo.
      code in 400..499 && code != 408 && code != 429 && answer != null -> Sent.Refused(Refusal.Rejected, message)
      else -> Sent.Unknown(AppError.Unreachable)
    }
  }

  private suspend fun call(method: String, path: List<String>, body: JsonElement? = null): String =
    transport.execute(ApiRequest(method, path, body = body?.toString()))

  private fun ids(vararg ids: RemoteId) = JsonArray(ids.map { JsonPrimitive("$it") })

  companion object {
    /** The server may read and store for long after the last byte, and a slow line takes long for each. */
    fun uploads(client: OkHttpClient): OkHttpClient =
      client.newBuilder().writeTimeout(Duration.ofSeconds(60)).readTimeout(Duration.ofMinutes(5)).build()

    private fun undecodable(): Nothing = throw AppException(AppError.Bug(IllegalStateException("undecodable answer")))

    private fun String.json(): JsonElement? = ServerJson.parseOrNull(this)

    private fun checksum(text: String): Sha1? = try {
      Base64.getDecoder().decode(text).takeIf { it.size == Sha1.SIZE }?.let(::Sha1)
    } catch (_: IllegalArgumentException) {
      null
    }

    private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.boolean(name: String) = (get(name) as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.long(name: String) = (get(name) as? JsonPrimitive)?.longOrNull

    private fun JsonObject?.message(): String? = when (val message = this?.get("message")) {
      is JsonPrimitive -> message.contentOrNull
      is JsonArray -> message.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("\n")
      else -> null
    }.let(ServerText::lines)
  }
}

/** Cancelling closes the connection, and does not wait for a thread that hangs in reading a file. */
private suspend fun <T> Call.answer(read: (Int, String) -> T): T = suspendCancellableCoroutine { continuation ->
  continuation.invokeOnCancellation { cancel() }
  enqueue(object : Callback {
    override fun onFailure(call: Call, e: IOException) = continuation.resumeWith(Result.failure(e))

    override fun onResponse(call: Call, response: Response) {
      val result = try {
        response.use { read(it.code, it.text(Most.ONE)) }
      } catch (e: IOException) {
        return continuation.resumeWith(Result.failure(e))
      }
      continuation.resume(result)
    }
  })
}
