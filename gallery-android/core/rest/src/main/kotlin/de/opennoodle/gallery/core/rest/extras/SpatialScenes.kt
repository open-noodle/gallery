package de.opennoodle.gallery.core.rest.extras

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.Most
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

// Spatial Scene (specs/2026-10-29-spatial-scene-design.md): a photo's depth map, drawn so that it moves. The local database has no
// flag for it, so the viewer asks the server about the open photo, and only while the server's features say it is on.

/**
 * What the server says about Spatial Scene for one photo. [isOffered]: the viewer offers the scene. [hasChoice]: the server lets a
 * photo's choice be made (fields of later releases), [choice] that choice, null for the automatic one. [depthVersion] is part of
 * the depth map's address, so that a map made again is not taken from a cache. [mayChange]: the photo's actions (refresh, offer, stop
 * offering, automatic) are offered to this viewer, as the web does.
 */
data class SpatialFacts(val isOffered: Boolean, val hasChoice: Boolean, val choice: Boolean?, val depthVersion: String?, val mayChange: Boolean) {
  companion object {
    val None = SpatialFacts(isOffered = false, hasChoice = false, choice = null, depthVersion = null, mayChange = false)
  }
}

/** `GET /assets/{id}`, read by hand: an older server leaves fields out that the server's description requires. */
suspend fun spatialFactsOf(caller: ApiCaller, asset: RemoteId, viewer: RemoteId?): SpatialFacts {
  val text = caller.transport.execute(ApiRequest("GET", listOf("assets", "$asset"), most = Most.ONE))
  val json = try {
    ApiCaller.json.parseToJsonElement(text).jsonObject
  } catch (e: SerializationException) {
    throw ApiCaller.undecodable(e)
  } catch (e: IllegalArgumentException) {
    throw ApiCaller.undecodable(SerializationException(e.message))
  }
  val isImage = json.text("type") == "IMAGE"
  val hasChoice = "spatialSceneChoice" in json
  val path = json.text("originalPath").orEmpty()
  val projection = (json["exifInfo"] as? JsonObject)?.text("projectionType")
  // The server is the judge where it says so; a server that does not leaves it to the owner, as the web does.
  val mayEdit = json.flag("canEdit") ?: (viewer != null && json.text("ownerId") == "$viewer")
  // The server refuses the same photos: videos, the trash, panoramas.
  val refused = !isImage || json.flag("isTrashed") == true || projection == "EQUIRECTANGULAR" || path.lowercase().endsWith(".insp")
  return SpatialFacts(
    isOffered = isImage && json.flag("spatialScene") == true,
    hasChoice = hasChoice,
    choice = json.flag("spatialSceneChoice"),
    depthVersion = json.text("spatialSceneDepthMapCreatedAt"),
    mayChange = hasChoice && mayEdit && !refused,
  )
}

/** Queues a new depth map, in place of the one there is. */
suspend fun refreshDepth(caller: ApiCaller, asset: RemoteId) = caller.send("POST", listOf("assets", "$asset", "depth"))

/** Offers the scene on the photo ([offered] true), stops offering it (false), or leaves it to the automatic choice (null). */
suspend fun offerSpatialScene(caller: ApiCaller, asset: RemoteId, offered: Boolean?) =
  caller.send("PUT", listOf("assets", "$asset", "spatial-scene"), body = JsonObject(mapOf("offered" to (offered?.let(::JsonPrimitive) ?: JsonNull))).toString())

internal fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun JsonObject.flag(name: String): Boolean? = (get(name) as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
