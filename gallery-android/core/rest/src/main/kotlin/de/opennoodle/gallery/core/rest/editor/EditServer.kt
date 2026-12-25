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
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeParseException
import java.util.Base64
import kotlin.math.roundToLong

/** What the editor needs to know of a photo before it opens: its size before edits, and a video's length. */
data class EditedPhoto(
  val size: PhotoSize?, val isVideo: Boolean, val durationMs: Long?,
  /** When it was taken, on the clock where it was. */
  val takenHere: LocalTime? = null,
)

/** A new photo made of another one's edits. [stacked]: it lies in one stack with the photo it was made of. */
data class EditCopy(val id: RemoteId, val stacked: Boolean)

/** What the editor asks of a server. Failures are [AppException]s. */
interface EditCalls {
  suspend fun photo(id: RemoteId): EditedPhoto

  /** Crop, rotate and mirror, in the order the server applies them. */
  suspend fun edits(id: RemoteId): List<EditAction>

  /** None is a removal. */
  suspend fun saveEdits(id: RemoteId, actions: List<EditAction>)

  /** Neutral when there is none, and which values this server knows. */
  suspend fun adjust(id: RemoteId): AdjustRead

  /** Sends only what the server knows; it keeps what it is not told of. */
  suspend fun saveAdjust(id: RemoteId, adjust: Adjust, support: AdjustSupport)

  /** Everything the server holds of it, also what this app does not know. */
  suspend fun removeAdjust(id: RemoteId)

  /** What is drawn on the photo; null where the server knows no drawings. */
  suspend fun markup(id: RemoteId): MarkupRead?

  suspend fun saveMarkup(id: RemoteId, markup: MarkupUpload)

  suspend fun removeMarkup(id: RemoteId)

  /**
   * A new photo with these edits; the one it is made of keeps its own. No [adjust] is none, also where the photo has one; a given
   * one keeps what the server knows and this app does not. The same goes for [markup]. The same again gives the same copy.
   */
  suspend fun saveCopy(id: RemoteId, actions: List<EditAction>, adjust: Adjust?, support: AdjustSupport, markup: MarkupUpload?): EditCopy

  /** The server knows lenses, which came with the stickers people upload. */
  suspend fun hasLenses(): Boolean

  /** The two eyes of every face on the photo without its edits, as a lens takes them, the largest face first. */
  suspend fun eyes(id: RemoteId): List<List<Double>>

  /** The faces the server found, each in parts of the picture it was found in: the photo with its edits. */
  suspend fun faces(id: RemoteId): List<CropBox>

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
    return EditedPhoto(size, isVideo, durationOf(answer["duration"]), timeOf((answer["localDateTime"] as? JsonPrimitive)?.contentOrNull))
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

  /** The answer names every value its server knows, so what is missing is what it cannot do. */
  override suspend fun adjust(id: RemoteId): AdjustRead {
    val answer = api.fetch<JsonObject>("GET", listOf("assets", "$id", "adjust"))
    fun number(name: String, range: ClosedFloatingPointRange<Double>) = ((answer[name] as? JsonPrimitive)?.doubleOrNull ?: 0.0).coerceIn(range)
    val start = Adjust(invert = (answer["invert"] as? JsonPrimitive)?.booleanOrNull ?: false, straighten = number(STRAIGHTEN, Adjust.STRAIGHTEN))
    val colours = Amount.entries.fold(start) { sum, amount -> sum.with(amount, number(amount.wire, amount.range)) }
    // A light this app does not know cannot be drawn or sent back: the portrait stays the server's.
    val light = PortraitLight.of((answer["light"] as? JsonPrimitive)?.contentOrNull)
    val adjust = if (light == null) colours else colours.portrayed(
      Portrait(
        blur = number("blur", Portrait.PERCENT), backdrop = number("backdrop", Portrait.EITHER_WAY), focus = number("focus", Portrait.PERCENT), light = light,
        lightStrength = number("lightStrength", Portrait.PERCENT), lightX = number("lightX", Portrait.PART), lightY = number("lightY", Portrait.PART),
        lightSize = number("lightSize", Portrait.PART),
      ),
    )
    val known = Amount.entries.mapTo(mutableSetOf("invert", STRAIGHTEN)) { it.wire } + if (light == null) emptySet() else PORTRAIT
    val support = AdjustSupport(
      looks = Amount.Highlights.wire in answer, straighten = STRAIGHTEN in answer, portrait = light != null, hasMore = !known.containsAll(answer.keys),
    )
    return AdjustRead(adjust, support)
  }

  override suspend fun saveAdjust(id: RemoteId, adjust: Adjust, support: AdjustSupport) {
    api.send("PUT", listOf("assets", "$id", "adjust"), body = "${wire(adjust, support)}")
  }

  /** Only what the server knows. */
  private fun wire(adjust: Adjust, support: AdjustSupport) = buildJsonObject {
    for (amount in Amount.entries) if (amount.isFirst || support.looks) put(amount.wire, adjust[amount])
    put("invert", adjust.invert)
    if (support.straighten) put(STRAIGHTEN, adjust.straighten)
    if (support.portrait) adjust.portrait.let {
      put("blur", it.blur)
      put("backdrop", it.backdrop)
      put("focus", it.focus)
      put("light", it.light.wire)
      put("lightStrength", it.lightStrength)
      put("lightX", it.lightX)
      put("lightY", it.lightY)
      put("lightSize", it.lightSize)
    }
  }

  override suspend fun saveCopy(id: RemoteId, actions: List<EditAction>, adjust: Adjust?, support: AdjustSupport, markup: MarkupUpload?): EditCopy {
    val body = buildJsonObject {
      // The server refuses an empty list.
      if (actions.isNotEmpty()) put("edits", JsonArray(actions.map { it.wire() }))
      if (adjust != null) put("adjust", wire(adjust, support))
      if (markup != null) put("markup", wire(markup))
    }
    val answer = api.fetch<JsonObject>("POST", listOf("assets", "$id", "edits", "copy"), body = "$body")
    val copy = (answer["id"] as? JsonPrimitive)?.contentOrNull?.let(RemoteId::parse) ?: throw AppException(AppError.Unsupported)
    return EditCopy(copy, stacked = (answer["stackId"] as? JsonPrimitive)?.contentOrNull != null)
  }

  override suspend fun removeAdjust(id: RemoteId) = api.send("DELETE", listOf("assets", "$id", "adjust"))

  /** The server answers 404 when it knows no drawings. */
  override suspend fun markup(id: RemoteId): MarkupRead? {
    val answer = try {
      api.fetch<JsonObject>("GET", listOf("assets", "$id", "markup"))
    } catch (e: AppException) {
      if (e.error == AppError.Gone) return null
      throw e
    }
    // Without a list it is no drawing, so nothing is offered that would be saved over it.
    val all = answer["marks"] as? JsonArray ?: return null
    val marks = all.mapNotNull { (it as? JsonObject)?.let(::mark) }
    return MarkupRead(marks, hasUnknown = marks.size < all.size, pictures = pictures(answer["pictures"] as? JsonArray))
  }

  /** Not from a server without uploaded stickers. */
  private fun pictures(all: JsonArray?): Map<String, ByteArray> = buildMap {
    for (each in all.orEmpty()) {
      fun text(name: String) = ((each as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull
      val id = text("id") ?: continue
      try {
        put(id, Base64.getDecoder().decode(text("data") ?: continue))
      } catch (_: IllegalArgumentException) {
        // Without its picture it is something this app cannot draw.
      }
    }
  }

  /** Null for a kind, font or lens this app does not know. */
  private fun mark(value: JsonObject): MarkupMark? {
    fun text(name: String) = (value[name] as? JsonPrimitive)?.contentOrNull
    fun number(name: String) = (value[name] as? JsonPrimitive)?.doubleOrNull
    fun numbers(list: JsonArray): List<Double>? = list.map { (it as? JsonPrimitive)?.doubleOrNull ?: return null }
    val font = text("font")?.let { MarkupFont.of(it) ?: return null }
    val kind = MarkupKind.of(text("kind")) ?: return null
    val points = numbers(value["points"] as? JsonArray ?: return null) ?: return null
    val lens = if (kind == MarkupKind.Lens) LensId.of(text("lens"))?.takeIf { points.size == 4 } ?: return null else null
    val picture = if (kind == MarkupKind.Picture) text("picture") ?: return null else null
    return MarkupMark(
      kind, points, text("color") ?: return null,
      number("width") ?: return null, number("opacity") ?: return null, text("text"), font,
      filled = (value["filled"] as? JsonPrimitive)?.booleanOrNull ?: false,
      strokes = (value["strokes"] as? JsonArray)?.map { numbers(it as? JsonArray ?: return null) ?: return null }, picture = picture, lens = lens,
    )
  }

  override suspend fun saveMarkup(id: RemoteId, markup: MarkupUpload) = api.send("PUT", listOf("assets", "$id", "markup"), body = "${wire(markup)}")

  override suspend fun removeMarkup(id: RemoteId) = api.send("DELETE", listOf("assets", "$id", "markup"))

  private fun wire(markup: MarkupUpload) = buildJsonObject {
    fun numbers(all: List<Double>) = JsonArray(all.map(::JsonPrimitive))
    val marks = markup.marks.mapIndexed { i, mark ->
      buildJsonObject {
        put("kind", mark.kind.wire)
        put("color", mark.color)
        put("width", mark.width)
        put("opacity", mark.opacity)
        put("points", numbers(mark.points))
        mark.text?.let { put("text", it) }
        mark.font?.let { put("font", it.wire) }
        if (mark.filled) put("filled", true)
        mark.strokes?.let { all -> put("strokes", JsonArray(all.map(::numbers))) }
        mark.picture?.let { put("picture", it) }
        mark.lens?.let { put("lens", it.wire) }
        markup.bends.getOrNull(i)?.takeIf { it.isNotEmpty() }?.let { bends ->
          put(
            "bends",
            JsonArray(
              bends.map { bend ->
                buildJsonObject {
                  put("points", numbers(bend.points))
                  put("across", bend.across)
                  put("down", bend.down)
                }
              },
            ),
          )
        }
      }
    }
    put("marks", JsonArray(marks))
    val letters = Base64.getEncoder()
    markup.highlight?.let { put("highlight", letters.encodeToString(it)) }
    put("ink", letters.encodeToString(markup.ink))
  }

  override suspend fun hasLenses(): Boolean = try {
    StickerServer(api).list()
    true
  } catch (_: AppException) {
    false
  }

  override suspend fun eyes(id: RemoteId): List<List<Double>> {
    val answer = api.fetch<JsonObject>("GET", listOf("assets", "$id", "markup", "faces"))
    return (answer["faces"] as? JsonArray).orEmpty().mapNotNull { face ->
      ((face as? JsonObject)?.get("eyes") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 4 }
    }
  }

  override suspend fun faces(id: RemoteId): List<CropBox> =
    api.fetch<JsonArray>("GET", listOf("faces"), listOf("id" to "$id")).mapNotNull { item ->
      val face = item as? JsonObject ?: return@mapNotNull null
      fun number(name: String) = (face[name] as? JsonPrimitive)?.doubleOrNull
      val width = number("imageWidth")?.takeIf { it > 0 } ?: return@mapNotNull null
      val height = number("imageHeight")?.takeIf { it > 0 } ?: return@mapNotNull null
      val box = CropBox(
        (number("boundingBoxX1") ?: return@mapNotNull null) / width, (number("boundingBoxY1") ?: return@mapNotNull null) / height,
        (number("boundingBoxX2") ?: return@mapNotNull null) / width, (number("boundingBoxY2") ?: return@mapNotNull null) / height,
      )
      box.takeIf { it.width > 0 && it.height > 0 }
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
    const val STRAIGHTEN = "straighten"
    val PORTRAIT = setOf("blur", "backdrop", "focus", "light", "lightStrength", "lightX", "lightY", "lightSize")

    fun JsonObject?.int(name: String) = (this?.get(name) as? JsonPrimitive)?.intOrNull

    val JsonPrimitive.contentOrNull: String? get() = if (isString) content else content.takeIf { it != "null" }

    /** `localDateTime` is that clock written as if it were UTC, on some servers without saying so. */
    fun timeOf(text: String?): LocalTime? = try {
      text?.let { LocalDateTime.parse(it.removeSuffix("Z").removeSuffix("+00:00")).toLocalTime() }
    } catch (_: DateTimeParseException) {
      null
    }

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
