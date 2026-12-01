package de.opennoodle.gallery.core.rest.collections

import de.opennoodle.gallery.core.api.AlbumLink
import de.opennoodle.gallery.core.api.ServerManagement
import de.opennoodle.gallery.core.api.ServerMember
import de.opennoodle.gallery.core.api.ServerPerson
import de.opennoodle.gallery.core.api.ServerSpace
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.SpaceActivity
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

// One row of each list, or null for one that names nothing.

internal fun space(json: JsonObject): ServerSpace? {
  return ServerSpace(
    json.id("id") ?: return null, json.text("name").orEmpty(), json.id("createdById") ?: return null, json.text("description"), json.text("color"),
    json.time("createdAt") ?: 0, json.time("updatedAt") ?: 0, json.time("lastActivityAt"), json.int("assetCount"), json.int("albumCount"),
    (json["recentAssetIds"] as? JsonArray).orEmpty().mapNotNull(::id), json.rows("members").mapNotNull(::member), json.int("newAssetCount"),
    (json["lastContributor"] as? JsonObject)?.text("name")?.ifEmpty { null }, json.bool("faceRecognitionEnabled"), json.bool("petsEnabled"),
    (json["memberManagement"] as? JsonObject)?.let(::management),
  )
}

/** A permission that is not there is none. */
private fun management(json: JsonObject) = ServerManagement(
  json.bool("editorsCanAddMembers"), json.bool("editorsCanChangeRoles"), json.bool("serverEditorsCanAddMembers") ?: false,
  json.bool("serverEditorsCanChangeRoles") ?: false, json.bool("canAddMembers") ?: false, json.bool("canChangeRoles") ?: false,
)

internal fun member(json: JsonObject): ServerMember? {
  return ServerMember(
    json.id("userId") ?: return null, json.text("name").orEmpty(), json.text("email").orEmpty(), json.text("role"), json.time("joinedAt") ?: 0,
    json.bool("showInTimeline") ?: true, !json.text("profileImagePath").isNullOrEmpty(), json.time("profileChangedAt") ?: 0, json.text("avatarColor"),
    json.int("contributionCount"), json.time("lastActiveAt"),
  )
}

internal fun activity(json: JsonObject): SpaceActivity? {
  return SpaceActivity(
    json.id("id") ?: return null, json.text("type").orEmpty(), json.time("createdAt") ?: 0, json.id("userId"), json.text("userName"),
    (json["data"] as? JsonObject).orEmpty().mapNotNull { (name, value) -> (value as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { name to it.content } }.toMap(),
  )
}

/** Null for one that is hidden too. A list of everybody says in `primaryProfile` whose profile its id is. */
internal fun person(json: JsonObject, space: RemoteId?): ServerPerson? {
  if (json.bool("isHidden") == true) return null
  val profile = json["primaryProfile"] as? JsonObject
  return ServerPerson(
    json.id("id") ?: return null,
    space ?: if (profile?.text("type") == "space-person") profile.id("spaceId") else null,
    ServerText.line(json.text("name")), json.int("assetCount") ?: json.int("numberOfAssets"), json.time("birthDate"), json.time("updatedAt"),
    json.text("type") == "pet", json.bool("isFavorite") ?: false,
  )
}

internal fun link(json: JsonObject): AlbumLink? {
  return AlbumLink(json.id("spaceId") ?: return null, json.text("spaceName").orEmpty(), json.id("linkedById"), json.bool("showInTimeline") ?: true)
}

internal fun user(json: JsonObject): ServerUser? {
  return ServerUser(
    json.id("id") ?: return null, json.text("name").orEmpty(), json.text("email").orEmpty(), json.text("avatarColor"), !json.text("profileImagePath").isNullOrEmpty(),
    json.time("profileChangedAt") ?: 0,
  )
}

private fun JsonObject.primitive(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it !is JsonNull }
private fun JsonObject.text(name: String) = primitive(name)?.content
private fun JsonObject.bool(name: String) = primitive(name)?.booleanOrNull
private fun JsonObject.int(name: String) = primitive(name)?.intOrNull
private fun JsonObject.id(name: String) = get(name)?.let(::id)
private fun JsonObject.rows(name: String) = (get(name) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
private fun id(json: JsonElement): RemoteId? = (json as? JsonPrimitive)?.content?.let(RemoteId::parse)

/** A day alone is its midnight in UTC. */
private fun JsonObject.time(name: String): Long? = primitive(name)?.takeIf { it.isString }?.content?.let { text ->
  try {
    when {
      'T' !in text -> LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant()
      text.endsWith('Z') -> Instant.parse(text)
      else -> OffsetDateTime.parse(text).toInstant()
    }.toEpochMilli()
  } catch (_: DateTimeException) {
    null
  } catch (_: ArithmeticException) {
    null
  }
}
