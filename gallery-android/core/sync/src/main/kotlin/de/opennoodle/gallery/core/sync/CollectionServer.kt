package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.HidePreview
import de.opennoodle.gallery.core.api.MemberPermission
import de.opennoodle.gallery.core.api.MemberPreference
import de.opennoodle.gallery.core.api.MergeRefusal
import de.opennoodle.gallery.core.api.NamesakeScope
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonFace
import de.opennoodle.gallery.core.api.PersonFaces
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.db.NewAlbum
import de.opennoodle.gallery.core.db.NewSpace
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.isSameName
import de.opennoodle.gallery.core.model.SpaceRole
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.booleanOrNull

/** What changes albums, spaces and people on the server. Read by hand, like a sync: the answers of older servers have fewer fields. */
internal class CollectionServer(private val transport: HttpTransport) {
  /** What it did with one photo. [error] is null when it is new there. */
  class Added(val added: List<RemoteId>, val already: List<RemoteId>, val failed: Map<RemoteId, AppError>)

  // Albums

  /** Null when it is made and the answer cannot be read: the next sync says what it is. */
  suspend fun createAlbum(name: String, description: String, assets: List<RemoteId>): NewAlbum? {
    val answer = json(
      "POST", ALBUMS, "albumName" to JsonPrimitive(name), "description" to (if (description.isEmpty()) null else JsonPrimitive(description)),
      "assetIds" to ids(assets),
    ) as? JsonObject ?: return null
    val album = Payload(answer)
    val created = album.timeOrNull("createdAt") ?: return null
    return NewAlbum(
      album.idOrNull("id") ?: return null, album.text("albumName", name), album.text("description", description), created,
      album.timeOrNull("updatedAt") ?: created, album.idOrNull("albumThumbnailAssetId"), album.bool("isActivityEnabled", true), album.text("order", "desc"),
    )
  }

  /**
   * An empty description clears it: older servers refuse a null, and none refuses this. Returns when the album was made, as the
   * server has it then: one that knows no such change takes it and leaves it out.
   */
  suspend fun editAlbum(
    album: RemoteId, name: String?, description: String?, createdAt: Long?, order: AlbumOrder?, isActivityEnabled: Boolean?, cover: RemoteId?,
    isPinned: Boolean? = null,
  ): Long? = (json(
    "PATCH", ALBUMS + "$album", "albumName" to name?.let(::JsonPrimitive),
    "description" to description?.let(::JsonPrimitive),
    "createdAt" to createdAt?.let { JsonPrimitive("${Instant.ofEpochMilli(it)}") }, "order" to order?.let { JsonPrimitive(wire(it)) },
    "isActivityEnabled" to isActivityEnabled?.let(::JsonPrimitive), "albumThumbnailAssetId" to cover?.let { JsonPrimitive("$it") },
    "isPinned" to isPinned?.let(::JsonPrimitive),
  ) as? JsonObject)?.let { Payload(it).timeOrNull("createdAt") }

  suspend fun deleteAlbum(album: RemoteId) = call("DELETE", ALBUMS + "$album")

  suspend fun addAlbumUsers(album: RemoteId, users: List<RemoteId>) =
    call("PUT", ALBUMS + listOf("$album", "users"), "albumUsers" to JsonArray(users.map { JsonObject(mapOf("userId" to JsonPrimitive("$it"))) }))

  suspend fun removeAlbumUser(album: RemoteId, user: RemoteId) = call("DELETE", ALBUMS + listOf("$album", "user", "$user"))

  suspend fun addToAlbum(album: RemoteId, assets: List<RemoteId>): Added {
    val answer = json("PUT", ALBUMS + listOf("$album", "assets"), "ids" to ids(assets)) as? JsonArray ?: return Added(assets, emptyList(), emptyMap())
    val added = ArrayList<RemoteId>()
    val already = ArrayList<RemoteId>()
    val failed = LinkedHashMap<RemoteId, AppError>()
    for (item in answer.filterIsInstance<JsonObject>().map(::Payload)) {
      val asset = item.idOrNull("id") ?: continue
      val error = item.textOrNull("error")
      when {
        item.bool("success") -> added += asset
        error == "duplicate" -> already += asset
        error == "no_permission" -> failed[asset] = AppError.Forbidden
        error == "not_found" -> failed[asset] = AppError.Gone
        else -> failed[asset] = AppError.Validation(ServerText.lines(error))
      }
    }
    // One it says nothing of is not known to be there.
    for (asset in assets) if (asset !in failed && asset !in added && asset !in already) failed[asset] = AppError.Unreachable
    return Added(added, already, failed)
  }

  // Spaces

  suspend fun createSpace(name: String, description: String?): NewSpace? {
    val answer = json("POST", SPACES, "name" to JsonPrimitive(name), "description" to description?.let(::JsonPrimitive)) as? JsonObject ?: return null
    val space = Payload(answer)
    val created = space.timeOrNull("createdAt") ?: return null
    return NewSpace(
      space.idOrNull("id") ?: return null, space.text("name", name), space.textOrNull("description"), space.textOrNull("color"),
      space.bool("faceRecognitionEnabled", true), space.bool("petsEnabled", true), space.timeOrNull("lastActivityAt"), created,
      space.timeOrNull("updatedAt") ?: created,
    )
  }

  /** The server refuses a null for any of these, so what stays as it is is left out. A new [cover] is shown uncropped. */
  suspend fun editSpace(space: RemoteId, name: String?, description: String?, color: String?, cover: RemoteId? = null) = call(
    "PATCH", SPACES + "$space", "name" to name?.let(::JsonPrimitive), "description" to description?.let(::JsonPrimitive), "color" to color?.let(::JsonPrimitive),
    "thumbnailAssetId" to cover?.let { JsonPrimitive("$it") },
  )

  /** Null is sent as one: it is the server's default. */
  suspend fun setPermission(space: RemoteId, permission: MemberPermission, allowed: Boolean?) = call(
    "PATCH", SPACES + "$space",
    when (permission) {
      MemberPermission.EditorsAddMembers -> "editorsCanAddMembers"
      MemberPermission.EditorsChangeRoles -> "editorsCanChangeRoles"
    } to (allowed?.let(::JsonPrimitive) ?: JsonNull),
  )

  suspend fun deleteSpace(space: RemoteId) = call("DELETE", SPACES + "$space")

  suspend fun viewed(space: RemoteId) = call("PATCH", SPACES + listOf("$space", "view"))

  suspend fun showInTimeline(space: RemoteId, show: Boolean) =
    call("PATCH", SPACES + listOf("$space", "members", "me", "timeline"), "showInTimeline" to JsonPrimitive(show))

  /** The sender's own row, whatever their role. */
  suspend fun setPreference(space: RemoteId, preference: MemberPreference, on: Boolean) =
    call("PATCH", SPACES + listOf("$space", "members", "me", "preferences"), preference.wire to JsonPrimitive(on))

  /** Their role and when they joined, as far as it can be read. */
  suspend fun addMember(space: RemoteId, user: RemoteId): Pair<String, Long?> {
    val member = (json("POST", SPACES + listOf("$space", "members"), "userId" to JsonPrimitive("$user"), "role" to JsonPrimitive("viewer")) as? JsonObject)?.let(::Payload)
    return (member?.textOrNull("role") ?: "viewer") to member?.timeOrNull("joinedAt")
  }

  suspend fun removeMember(space: RemoteId, user: RemoteId) = call("DELETE", SPACES + listOf("$space", "members", "$user"))

  suspend fun setRole(space: RemoteId, user: RemoteId, role: SpaceRole) =
    call("PATCH", SPACES + listOf("$space", "members", "$user"), "role" to JsonPrimitive(role.name.lowercase()))

  /** All of them or none. */
  suspend fun addToSpace(space: RemoteId, assets: List<RemoteId>) = call("POST", SPACES + listOf("$space", "assets"), "assetIds" to ids(assets))

  /** Those it removed: what a linked album or library brings stays. Null when it does not say. */
  suspend fun removeFromSpace(space: RemoteId, assets: List<RemoteId>): List<RemoteId>? =
    (json("DELETE", SPACES + listOf("$space", "assets"), "assetIds" to ids(assets)) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.let(RemoteId::parse) }

  /** The names of the albums of the space that hold [assets], once each. */
  suspend fun albumsHolding(space: RemoteId, assets: List<RemoteId>): List<String> =
    (json("POST", SPACES + listOf("$space", "assets", "linked-albums"), "assetIds" to ids(assets)) as? JsonArray ?: throw AppException(AppError.Unreachable))
      .filterIsInstance<JsonObject>().mapNotNull { Payload(it).textOrNull("albumName") }.distinct()

  suspend fun hidePreview(space: RemoteId, album: RemoteId?): HidePreview? {
    val path = if (album == null) listOf("$space") else listOf("$space", "albums", "$album")
    val preview = (json("GET", SPACES + path + "timeline-hide-preview") as? JsonObject)?.let(::Payload) ?: return null
    return HidePreview(preview.intOrNull("hiddenAssetCount")?.toInt() ?: return null, preview.intOrNull("retainedAssetCount")?.toInt())
  }

  // Albums of spaces

  /** A [folder] that is null is left out: the server takes none for the space itself. */
  suspend fun link(space: RemoteId, album: RemoteId, folder: RemoteId?) {
    transport.execute(ApiRequest("PUT", SPACES + listOf("$space", "albums", "$album"), listOf("folderId" to folder)))
  }

  suspend fun unlink(space: RemoteId, album: RemoteId) = call("DELETE", SPACES + listOf("$space", "albums", "$album"))

  suspend fun showInSpace(space: RemoteId, album: RemoteId, show: Boolean) =
    call("PATCH", SPACES + listOf("$space", "albums", "$album"), "showInTimeline" to JsonPrimitive(show))

  suspend fun hideFromMyTimeline(space: RemoteId, album: RemoteId, hide: Boolean) =
    call("PATCH", SPACES + listOf("$space", "albums", "$album", "me", "timeline"), "showInTimeline" to JsonPrimitive(!hide))

  /** Null when it is made and the answer cannot be read. */
  suspend fun createFolder(space: RemoteId, name: String, parent: RemoteId?): RemoteId? =
    (json("POST", folders(space), "name" to JsonPrimitive(name), "parentId" to parent?.let { JsonPrimitive("$it") }) as? JsonObject)?.let { Payload(it).idOrNull("id") }

  suspend fun renameFolder(space: RemoteId, folder: RemoteId, name: String) = call("PATCH", folders(space) + "$folder", "name" to JsonPrimitive(name))

  /** Null is sent as one: left out it would leave the folder where it is. */
  suspend fun moveFolder(space: RemoteId, folder: RemoteId, parent: RemoteId?) =
    call("PATCH", folders(space) + "$folder", "parentId" to (parent?.let { JsonPrimitive("$it") } ?: JsonNull))

  suspend fun deleteFolder(space: RemoteId, folder: RemoteId) = call("DELETE", folders(space) + "$folder")

  /** Null is sent as one, as above. */
  suspend fun moveAlbum(space: RemoteId, album: RemoteId, folder: RemoteId?) =
    call("PUT", SPACES + listOf("$space", "albums", "$album", "folder"), "folderId" to (folder?.let { JsonPrimitive("$it") } ?: JsonNull))

  // Partners

  /** The viewer shares with [user]. */
  suspend fun addPartner(user: RemoteId) = call("POST", PARTNERS, "sharedWithId" to JsonPrimitive("$user"))

  /** A server that does not know of it any more says so with a 400 and these words. */
  suspend fun removePartner(user: RemoteId) = try {
    call("DELETE", PARTNERS + "$user")
  } catch (e: AppException) {
    if (e.error != AppError.Validation("Partner not found")) throw e
    Unit
  }

  /** [user] shares with the viewer. */
  suspend fun showPartner(user: RemoteId, show: Boolean) = call("PUT", PARTNERS + "$user", "inTimeline" to JsonPrimitive(show))

  // People

  /** The viewer's own. A day is sent as one, without a time that another zone could move. */
  suspend fun editPerson(person: RemoteId, name: String?, birthDate: LocalDate?) =
    call("PATCH", listOf("people", "$person"), "name" to name?.let(::JsonPrimitive), "birthDate" to birthDate?.let { JsonPrimitive("$it") })

  /** One of a space, for its editors. */
  suspend fun editSpacePerson(space: RemoteId, person: RemoteId, name: String?, birthDate: LocalDate?) = call(
    "PUT", SPACES + listOf("$space", "people", "$person"), "name" to name?.let(::JsonPrimitive), "birthDate" to birthDate?.let { JsonPrimitive("$it") },
  )

  /**
   * Who is on a photo of somebody else's: the people of the space it is seen through, by that space's ids, where the server says
   * which that is.
   */
  suspend fun peopleOn(asset: RemoteId): List<Person> {
    val answer = json("GET", listOf("assets", "$asset")) as? JsonObject ?: throw AppException(AppError.Unreachable)
    val space = Payload(answer).idOrNull("resolvedSpaceId")
    return Payload(answer).list("people").filterIsInstance<JsonObject>().map(::Payload).mapNotNull { person ->
      if (person.bool("isHidden")) return@mapNotNull null
      val inSpace = person.idOrNull("spacePersonId").takeIf { space != null }
      Person(
        if (inSpace != null) PersonRef(inSpace, space) else PersonRef(person.idOrNull("id") ?: return@mapNotNull null),
        ServerText.line(person.text("name")), person.timeOrNull("birthDate")?.let { LocalDate.ofEpochDay(Math.floorDiv(it, DAY)) }, person.timeOrNull("updatedAt"),
        isPet = person.text("type") == "pet",
      )
    }
  }

  /** The faces found of somebody, for the web's picker. */
  suspend fun facesOf(person: PersonRef, page: Int): PersonFaces {
    val answer = json("GET", pathOf(person) + "faces", query = listOf("page" to page, "size" to FACES)) as? JsonObject ?: throw AppException(AppError.Unreachable)
    val said = Payload(answer)
    return PersonFaces(
      said.list("faces").filterIsInstance<JsonObject>().map(::Payload).mapNotNull { face ->
        PersonFace(face.idOrNull("id") ?: return@mapNotNull null, face.timeOrNull("fileCreatedAt")?.let { LocalDate.ofEpochDay(Math.floorDiv(it, DAY)) }, face.bool("isRepresentative"))
      },
      said.bool("hasNextPage"),
    )
  }

  /** Their face on a photo; null where there is none. A space's faces name its own people, the others the viewer's own. */
  suspend fun faceOn(asset: RemoteId, person: PersonRef): RemoteId? {
    val space = person.space
    val answer = if (space != null) json("GET", SPACES + listOf("$space", "assets", "$asset", "faces")) else json("GET", listOf("faces"), query = listOf("id" to "$asset"))
    val faces = answer as? JsonArray ?: throw AppException(AppError.Unreachable)
    return faces.filterIsInstance<JsonObject>().firstOrNull { face ->
      val whose = if (space != null) Payload(face).idOrNull("spacePersonId") else (face["person"] as? JsonObject)?.let { Payload(it).idOrNull("id") }
      whose == person.id
    }?.let { Payload(it).idOrNull("id") }
  }

  /** One of their faces becomes their picture. Returns their `updatedAt` then. */
  suspend fun setPicture(person: PersonRef, face: RemoteId): Long? =
    (json("PUT", pathOf(person) + "representative-face", "assetFaceId" to JsonPrimitive("$face")) as? JsonObject)?.let { Payload(it).timeOrNull("updatedAt") }

  /** Somebody else with that name, by the name others see: the viewer's own nickname is not what a merge would leave. */
  suspend fun namesakeOf(ref: PersonRef, name: String, scope: NamesakeScope): Person? {
    val inSpace = (scope as? NamesakeScope.Space)?.space
    val answer = if (inSpace != null) json("GET", SPACES + listOf("$inSpace", "people"), query = listOf("name" to name, "named" to true, "limit" to NAMESAKES))
    else json("GET", listOf("search", "person"), query = listOf("name" to name, "withSharedSpaces" to true, "withHidden" to true))
    val found = answer as? JsonArray ?: throw AppException(AppError.Unreachable)
    return found.filterIsInstance<JsonObject>().firstNotNullOfOrNull { one ->
      val person = Payload(one)
      val id = person.idOrNull("id")?.takeIf { it != ref.id } ?: return@firstNotNullOfOrNull null
      val called = ServerText.line(person.text("name"))
      if (!isSameName(called, name)) return@firstNotNullOfOrNull null
      val profile = (one["primaryProfile"] as? JsonObject)?.let(::Payload)?.takeIf { it.text("type") == "space-person" }
      Person(PersonRef(id, inSpace ?: profile?.idOrNull("spaceId")), called, updatedAt = person.timeOrNull("updatedAt"), isPet = person.text("type") == "pet")
    }
  }

  /** [into] stays. Null when it was done. */
  suspend fun mergePerson(person: PersonRef, into: PersonRef, isConfirmed: Boolean): MergeRefusal? {
    val confirmed = "confirmCrossOwner" to JsonPrimitive(true).takeIf { isConfirmed }
    try {
      // The web's endpoint for people who are not all of one place.
      if (person.space != into.space) call("POST", listOf("people", "same-person"), "target" to scoped(into), "sources" to JsonArray(listOf(scoped(person))), confirmed)
      else if (into.space != null) call("POST", pathOf(into) + "merge", "ids" to ids(listOf(person.id)), confirmed)
      else {
        // A merge that was not done is an answer here, no error.
        val answer = json("POST", pathOf(into) + "merge", "ids" to ids(listOf(person.id)), confirmed) as? JsonArray ?: throw AppException(AppError.Unreachable)
        if (answer.any { it is JsonObject && (it["success"] as? JsonPrimitive)?.booleanOrNull == false }) return MergeRefusal.Other
      }
      return null
    } catch (e: AppException) {
      return when ((e.error as? AppError.Validation)?.message) {
        "cross_owner_merge_confirmation_required" -> MergeRefusal.NeedsConfirmation
        "cross_owner_merge_blocked" -> MergeRefusal.AcrossOwners
        "merge_not_accessible" -> MergeRefusal.NotAccessible
        "merge_conflict" -> MergeRefusal.Conflict
        else -> throw e
      }
    }
  }

  private fun scoped(person: PersonRef) = JsonObject(
    buildMap {
      put("type", JsonPrimitive(if (person.space == null) "person" else "space-person"))
      put("id", JsonPrimitive("${person.id}"))
      person.space?.let { put("spaceId", JsonPrimitive("$it")) }
    },
  )

  private fun pathOf(person: PersonRef) = (person.space?.let { SPACES + "$it" }.orEmpty()) + listOf("people", "${person.id}")

  // Tags

  /** Those on a photo, by value. A server that sends none has none (`tags` is left out where tags are off). */
  suspend fun tagsOn(asset: RemoteId): List<Tag> {
    val answer = json("GET", listOf("assets", "$asset")) as? JsonObject ?: throw AppException(AppError.Unreachable)
    return tagsOf(Payload(answer).list("tags"))
  }

  suspend fun allTags(): List<Tag> = tagsOf(json("GET", listOf("tags")) as? JsonArray ?: throw AppException(AppError.Unreachable))

  private fun tagsOf(list: List<JsonElement>): List<Tag> = list.filterIsInstance<JsonObject>().map(::Payload).mapNotNull { tag ->
    val value = ServerText.line(tag.textOrNull("value") ?: tag.textOrNull("name")).trim()
    Tag(tag.idOrNull("id") ?: return@mapNotNull null, value).takeIf { value.isNotEmpty() }
  }.distinctBy { it.id }.sortedWith(compareBy<Tag> { it.value.lowercase() }.thenBy { it.value })

  // Null leaves a field out; JsonNull sends one.
  private suspend fun call(method: String, path: List<String>, vararg body: Pair<String, JsonElement?>) {
    execute(method, path, body)
  }

  private suspend fun json(method: String, path: List<String>, vararg body: Pair<String, JsonElement?>, query: List<Pair<String, Any?>> = emptyList()): JsonElement? = try {
    Json.parseToJsonElement(execute(method, path, body, query))
  } catch (_: SerializationException) {
    null
  }

  private suspend fun execute(method: String, path: List<String>, body: Array<out Pair<String, JsonElement?>>, query: List<Pair<String, Any?>> = emptyList()): String {
    val fields = buildMap { for ((name, value) in body) if (value != null) put(name, value) }
    return transport.execute(ApiRequest(method, path, query, body = if (fields.isEmpty()) null else JsonObject(fields).toString()))
  }

  private fun ids(ids: Collection<RemoteId>) = JsonArray(ids.map { JsonPrimitive("$it") })

  companion object {
    private val ALBUMS = listOf("albums")
    private val SPACES = listOf("shared-spaces")
    private val PARTNERS = listOf("partners")
    private const val DAY = 86_400_000L

    /** The web's picker reads as many at a time. */
    private const val FACES = 50

    /** As the web asks for those who have a name already. */
    private const val NAMESAKES = 20
    private fun folders(space: RemoteId) = SPACES + listOf("$space", "album-folders")

    fun wire(order: AlbumOrder) = if (order == AlbumOrder.OldestFirst) "asc" else "desc"
  }
}
