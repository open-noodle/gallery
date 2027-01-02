package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlin.math.roundToLong

/** What the editor needs to know of a photo before it opens: its size before edits, and a video's length. */
data class EditedPhoto(val size: PhotoSize?, val isVideo: Boolean, val durationMs: Long?)

/** What the editor asks of a server. Failures are [AppException]s. */
interface EditCalls {
  suspend fun photo(id: RemoteId): EditedPhoto

  /** Crop, rotate and mirror, in the order the server applies them. */
  suspend fun edits(id: RemoteId): List<EditAction>

  /** None is a removal. */
  suspend fun saveEdits(id: RemoteId, actions: List<EditAction>)

  suspend fun adjust(id: RemoteId): Adjust

  /** Neutral is a removal. */
  suspend fun saveAdjust(id: RemoteId, adjust: Adjust)

  /** Null where the video is not trimmed. */
  suspend fun trim(id: RemoteId): Trim?

  /** The whole length is a removal. */
  suspend fun saveTrim(id: RemoteId, trim: Trim)
}

/**
 * The server's edits of a photo. Answers are read by hand: older servers leave things out. Crop, rotate and mirror go through
 * Immich's `/assets/{id}/edits`; colours and trims through Gallery's own endpoints, never as actions of `asset_edit`.
 */
class EditServer(transport: HttpTransport) : EditCalls {
  private val api = ApiCaller(transport)

  override suspend fun photo(id: RemoteId): EditedPhoto {
    val answer = api.fetch<JsonObject>("GET", listOf("assets", "$id"))
    val exif = answer["exifInfo"] as? JsonObject
    val size = PhotoSize.of(exif.int("exifImageWidth"), exif.int("exifImageHeight"), (exif?.get("orientation") as? JsonPrimitive)?.contentOrNull)
    val isVideo = (answer["type"] as? JsonPrimitive)?.contentOrNull == "VIDEO"
    return EditedPhoto(size, isVideo, durationOf(answer["duration"]))
  }

  /** Whether the viewer may edit the photo, whoever's it is. A server before 5.8.0 has no answer ([EditorServer.othersPhotos]). */
  suspend fun mayEdit(id: RemoteId): Boolean {
    val body = buildJsonObject { put("assetIds", JsonArray(listOf(JsonPrimitive("$id")))) }
    val answer = api.fetch<JsonObject>("POST", listOf("assets", "editable"), body = "$body")
    return (answer["editableAssetIds"] as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.contentOrNull == "$id" }
  }

  override suspend fun edits(id: RemoteId): List<EditAction> {
    val answer = api.fetch<JsonObject>("GET", listOf("assets", "$id", "edits"))
    return (answer["edits"] as? JsonArray).orEmpty().mapNotNull { item ->
      val edit = item as? JsonObject ?: return@mapNotNull null
      val action = (edit["action"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
      EditAction.read(action, edit["parameters"] as? JsonObject ?: JsonObject(emptyMap()))
    }
  }

  /** The server takes no empty list. */
  override suspend fun saveEdits(id: RemoteId, actions: List<EditAction>) {
    if (actions.isEmpty()) return api.send("DELETE", listOf("assets", "$id", "edits"))
    val body = buildJsonObject { put("edits", JsonArray(actions.map { it.wire() })) }
    api.send("PUT", listOf("assets", "$id", "edits"), body = "$body")
  }

  override suspend fun adjust(id: RemoteId): Adjust {
    val answer = api.fetch<JsonObject>("GET", listOf("assets", "$id", "adjust"))
    fun amount(name: String) = ((answer[name] as? JsonPrimitive)?.doubleOrNull ?: 0.0).coerceIn(Adjust.RANGE)
    return Adjust(amount("exposure"), amount("contrast"), amount("saturation"), (answer["invert"] as? JsonPrimitive)?.booleanOrNull ?: false)
  }

  override suspend fun saveAdjust(id: RemoteId, adjust: Adjust) {
    if (adjust.isNeutral) return api.send("DELETE", listOf("assets", "$id", "adjust"))
    val body = buildJsonObject {
      put("exposure", adjust.exposure)
      put("contrast", adjust.contrast)
      put("saturation", adjust.saturation)
      put("invert", adjust.invert)
    }
    api.send("PUT", listOf("assets", "$id", "adjust"), body = "$body")
  }

  /** The server says "not trimmed" with a 404. */
  override suspend fun trim(id: RemoteId): Trim? {
    val answer = try {
      api.fetch<JsonObject>("GET", listOf("assets", "$id", "trim"))
    } catch (e: AppException) {
      if (e.error == AppError.Gone) return null
      throw e
    }
    fun ms(name: String) = (answer[name] as? JsonPrimitive)?.doubleOrNull?.let { (it * 1000).roundToLong() }
    val length = ms("originalDuration") ?: return null
    return Trim((ms("startTime") ?: 0).coerceIn(0, length), (ms("endTime") ?: length).coerceIn(0, length), length)
  }

  /** The whole length is removed, as the web does, rather than sent. */
  override suspend fun saveTrim(id: RemoteId, trim: Trim) {
    if (trim.isWhole) return api.send("DELETE", listOf("assets", "$id", "trim"))
    val body = buildJsonObject {
      put("startTime", trim.startMs / 1000.0)
      put("endTime", trim.endMs / 1000.0)
    }
    api.send("PUT", listOf("assets", "$id", "trim"), body = "$body")
  }

  private companion object {
    fun JsonObject?.int(name: String) = (this?.get(name) as? JsonPrimitive)?.intOrNull

    val JsonPrimitive.contentOrNull: String? get() = if (isString) content else content.takeIf { it != "null" }

    /** Milliseconds as Gallery has them, or Immich's `H:MM:SS.ffffff`. */
    fun durationOf(value: Any?): Long? {
      val primitive = value as? JsonPrimitive ?: return null
      if (!primitive.isString) return primitive.doubleOrNull?.roundToLong()
      val parts = primitive.content.split(':')
      if (parts.size != 3) return null
      val hours = parts[0].toLongOrNull() ?: return null
      val minutes = parts[1].toLongOrNull() ?: return null
      val seconds = parts[2].toDoubleOrNull() ?: return null
      return ((hours * 3600 + minutes * 60) * 1000 + seconds * 1000).roundToLong()
    }
  }
}
