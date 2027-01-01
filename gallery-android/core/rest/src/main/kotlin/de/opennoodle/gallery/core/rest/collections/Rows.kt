package de.opennoodle.gallery.core.rest.collections

import de.opennoodle.gallery.core.api.AlbumLink
import de.opennoodle.gallery.core.api.AlbumTag
import de.opennoodle.gallery.core.api.ServerManagement
import de.opennoodle.gallery.core.api.MemberPreference
import de.opennoodle.gallery.core.api.ServerMember
import de.opennoodle.gallery.core.api.ServerPerson
import de.opennoodle.gallery.core.api.ServerSpace
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.SpaceActivity
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.rest.bool
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.int
import de.opennoodle.gallery.core.rest.rows
import de.opennoodle.gallery.core.rest.text
import de.opennoodle.gallery.core.rest.time
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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
    MemberPreference.entries.mapNotNull { choice -> json.bool(choice.wire)?.let { choice.wire to it } }.toMap(),
  )
}

internal fun activity(json: JsonObject): SpaceActivity? {
  return SpaceActivity(
    json.id("id") ?: return null, json.text("type").orEmpty(), json.time("createdAt") ?: 0, json.id("userId"), json.text("userName"),
    (json["data"] as? JsonObject).orEmpty().mapNotNull { (name, value) -> (value as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { name to it.content } }.toMap(),
  )
}

/**
 * Null for one that is hidden too. A list of everybody says in `primaryProfile` whose profile its id is. In a space the viewer's own
 * nickname for somebody is the name they see, as the list built from the space people streams has it.
 */
internal fun person(json: JsonObject, space: RemoteId?): ServerPerson? {
  if (json.bool("isHidden") == true) return null
  val profile = json["primaryProfile"] as? JsonObject
  return ServerPerson(
    json.id("id") ?: return null,
    space ?: if (profile?.text("type") == "space-person") profile.id("spaceId") else null,
    ServerText.line(json.text("alias")?.takeIf { it.isNotBlank() } ?: json.text("name")), json.int("assetCount") ?: json.int("numberOfAssets"), json.time("birthDate"), json.time("updatedAt"),
    json.text("type") == "pet", json.bool("isFavorite") ?: false,
  )
}

internal fun link(json: JsonObject): AlbumLink? {
  return AlbumLink(json.id("spaceId") ?: return null, json.text("spaceName").orEmpty(), json.id("linkedById"), json.bool("showInTimeline") ?: true)
}

internal fun tagAlbums(json: JsonObject): Pair<RemoteId, Set<RemoteId>>? {
  val albums = (json["albumIds"] as? JsonArray).orEmpty().mapNotNullTo(HashSet()) { id -> (id as? JsonPrimitive)?.content?.let(RemoteId::parse) }
  return (json.id("tagId") ?: return null) to albums
}

/** Null for a tag of somebody else's. An older server does not say whose it is, and lists the viewer's only. */
internal fun albumTag(json: JsonObject, viewer: RemoteId, albums: Map<RemoteId, Set<RemoteId>>): AlbumTag? {
  val id = json.id("id")?.takeIf { (json.id("ownerId") ?: viewer) == viewer } ?: return null
  val value = ServerText.line(json.text("value") ?: json.text("name")).trim()
  return AlbumTag(id, value, albums[id].orEmpty()).takeIf { value.isNotEmpty() }
}

internal fun user(json: JsonObject): ServerUser? {
  return ServerUser(
    json.id("id") ?: return null, ServerText.line(json.text("name")), ServerText.line(json.text("email")), json.text("avatarColor"), !json.text("profileImagePath").isNullOrEmpty(),
    json.time("profileChangedAt") ?: 0,
  )
}
