package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Base64

/** The stickers someone uploaded. */
interface StickerCalls {
  /** Their ids, the newest first. Throws on a server that does not know them. */
  suspend fun list(): List<String>

  /** The file of one. */
  suspend fun picture(id: String): ByteArray

  /** Takes a PNG and gives its id. */
  suspend fun add(png: ByteArray): String

  /** Photos it is on keep it. */
  suspend fun remove(id: String)
}

/** `/stickers` of the server; [picture] fetches a file of it. */
class StickerServer internal constructor(private val api: ApiCaller, private val picture: suspend (String) -> ByteArray) : StickerCalls {
  constructor(transport: HttpTransport, picture: suspend (String) -> ByteArray) : this(ApiCaller(transport), picture)
  internal constructor(api: ApiCaller) : this(api, { error("nothing fetches files here") })

  override suspend fun list(): List<String> = api.fetch<JsonArray>("GET", listOf("stickers")).mapNotNull(::idOf)

  override suspend fun picture(id: String): ByteArray = picture.invoke(id)

  override suspend fun add(png: ByteArray): String {
    val body = buildJsonObject { put("picture", Base64.getEncoder().encodeToString(png)) }
    return idOf(api.fetch<JsonObject>("POST", listOf("stickers"), body = "$body")) ?: throw AppException(AppError.Unsupported)
  }

  override suspend fun remove(id: String) = api.send("DELETE", listOf("stickers", id))

  private fun idOf(sticker: Any?): String? = ((sticker as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
}
