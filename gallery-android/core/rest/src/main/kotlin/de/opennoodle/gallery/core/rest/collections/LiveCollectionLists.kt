package de.opennoodle.gallery.core.rest.collections

import de.opennoodle.gallery.core.api.AlbumLink
import de.opennoodle.gallery.core.api.AlbumTag
import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionTopics
import de.opennoodle.gallery.core.api.Page
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerMember
import de.opennoodle.gallery.core.api.ServerPerson
import de.opennoodle.gallery.core.api.ServerSpace
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.SpaceActivity
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.rest.json
import de.opennoodle.gallery.core.rest.rows
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The server's lists of spaces and albums. Read by hand and not with the generated models, which fail on what the schema says is
 * required: what an older server leaves out is null here, and a row without its id is left out.
 */
class LiveCollectionLists(
  private val lists: ServerLists,
  private val capabilities: () -> Capabilities,
  private val transport: (Session) -> HttpTransport,
) : CollectionLists {
  override val spaces: ServerList<List<ServerSpace>> = lists.get("spaces", setOf(CollectionTopics.SPACES), ListSerializer(ServerSpace.serializer()), ::hasSpaces) { session ->
    Page(session.rows(listOf("shared-spaces")).mapNotNull(::space))
  }

  override fun space(id: RemoteId): ServerList<ServerSpace> =
    lists.get("space:$id", setOf(CollectionTopics.space(id)), ServerSpace.serializer(), ::hasSpaces, eachVisit = true) { session ->
      Page(space(session.json(listOf("shared-spaces", "$id")) as? JsonObject ?: unreadable()) ?: unreadable())
    }

  override fun members(space: RemoteId): ServerList<List<ServerMember>> =
    lists.get("members:$space", setOf(CollectionTopics.members(space)), ListSerializer(ServerMember.serializer()), ::hasSpaces, eachVisit = true) { session ->
      Page(session.rows(listOf("shared-spaces", "$space", "members")).mapNotNull(::member))
    }

  override fun activity(space: RemoteId): ServerList<List<SpaceActivity>> {
    suspend fun page(session: Session, offset: Int): List<JsonObject> =
      session.rows(listOf("shared-spaces", "$space", "activities"), listOf("limit" to ACTIVITIES, "offset" to offset))
    return lists.get(
      "activity:$space", setOf(CollectionTopics.activity(space)), ListSerializer(SpaceActivity.serializer()), ::hasSpaces, eachVisit = true,
      more = { session, before ->
        val rows = page(session, before.size)
        // What happened meanwhile pushed some of it down, so it comes again.
        val known = before.mapTo(HashSet()) { it.id }
        Page(before + rows.mapNotNull(::activity).filter { it.id !in known }, rows.size == ACTIVITIES)
      },
    ) { session ->
      val rows = page(session, 0)
      Page(rows.mapNotNull(::activity), rows.size == ACTIVITIES)
    }
  }

  override fun people(space: RemoteId?, filter: PeopleFilter): ServerList<List<ServerPerson>> {
    val type = when (filter) {
      PeopleFilter.All -> null
      PeopleFilter.People -> "person"
      PeopleFilter.Pets -> "pet"
    }
    // An older server may not know the filter, and lists everybody.
    fun fits(person: ServerPerson) = type == null || person.isPet == (type == "pet")
    if (space == null) {
      return lists.get("people:$filter", setOf(CollectionTopics.PEOPLE, CollectionTopics.EVERYBODY), ListSerializer(ServerPerson.serializer())) { session ->
        Page(session.everybody(type).filter(::fits))
      }
    }
    return lists.get(
      "people:$space:$filter", setOf(CollectionTopics.PEOPLE, CollectionTopics.people(space)), ListSerializer(ServerPerson.serializer()), ::hasSpaces,
      eachVisit = true,
    ) { session -> Page(session.peopleOf(space, type).filter(::fits)) }
  }

  /** One page after the other until a short one, or until there are so many that the server must be repeating itself. */
  private suspend fun Session.peopleOf(space: RemoteId, type: String?): List<ServerPerson> {
    val all = LinkedHashMap<RemoteId, ServerPerson>()
    for (page in 0 until MAX_PAGES) {
      val rows = rows(
        listOf("shared-spaces", "$space", "people"),
        listOf("limit" to PEOPLE, "offset" to page * PEOPLE, "withHidden" to false, "type" to type),
      )
      rows.mapNotNull { person(it, space) }.forEach { all.putIfAbsent(it.id, it) }
      if (rows.size < PEOPLE) break
    }
    return all.values.toList()
  }

  private suspend fun Session.everybody(type: String?): List<ServerPerson> {
    val all = LinkedHashMap<Pair<RemoteId, RemoteId?>, ServerPerson>()
    for (page in 1..MAX_PAGES) {
      val answer = json(
        listOf("people"), listOf("withSharedSpaces" to true, "withHidden" to false, "page" to page, "size" to EVERYBODY, "type" to type),
      ) as? JsonObject ?: unreadable()
      val rows = (answer["people"] as? JsonArray ?: unreadable()).filterIsInstance<JsonObject>()
      rows.mapNotNull { person(it, null) }.forEach { all.putIfAbsent(it.id to it.space, it) }
      if (rows.isEmpty() || (answer["hasNextPage"] as? JsonPrimitive)?.booleanOrNull != true) break
    }
    return all.values.toList()
  }

  override fun person(space: RemoteId, id: RemoteId): ServerList<ServerPerson> = lists.get(
    "person:$space:$id", setOf(CollectionTopics.PEOPLE, CollectionTopics.people(space)), ServerPerson.serializer(), ::hasSpaces, eachVisit = true,
  ) { session ->
    Page(session.known { person(json(listOf("shared-spaces", "$space", "people", "$id")) as? JsonObject ?: unreadable(), space) } ?: throw AppException(AppError.Gone))
  }

  override fun photosOf(space: RemoteId, person: RemoteId): ServerList<List<RemoteId>> = lists.get(
    "person-photos:$space:$person", setOf(CollectionTopics.PEOPLE, CollectionTopics.people(space)), ListSerializer(RemoteId.serializer()), ::hasSpaces,
    eachVisit = true,
  ) { session ->
    val answer = session.known { json(listOf("shared-spaces", "$space", "people", "$person", "assets")) } as? JsonArray ?: unreadable()
    Page(answer.mapNotNull { id -> (id as? JsonPrimitive)?.content?.let(RemoteId::parse) })
  }

  /** The server calls a person that is not there, or not there any more, a bad request. */
  private suspend fun <T> Session.known(ask: suspend Session.() -> T): T = try {
    ask()
  } catch (e: AppException) {
    throw if (e.error is AppError.Validation) AppException(AppError.Gone) else e
  }

  override fun albumLinks(album: RemoteId): ServerList<List<AlbumLink>> = lists.get(
    "links:$album", setOf(CollectionTopics.albumLinks(album)), ListSerializer(AlbumLink.serializer()), { has(Capability.SpaceAlbums) },
    eachVisit = true,
  ) { session ->
    val links = (session.json(listOf("albums", "$album")) as? JsonObject ?: unreadable())["sharedSpaceLinks"] as? JsonArray
    Page(links.orEmpty().filterIsInstance<JsonObject>().mapNotNull(::link))
  }

  override val albumTags: ServerList<List<AlbumTag>> = lists.get("album-tags", setOf(CollectionTopics.ALBUM_TAGS), ListSerializer(AlbumTag.serializer()), eachVisit = true) { session ->
    // An older server, or stock Immich, takes `albums` for the id of a tag.
    val links = session.known { rows(listOf("tags", "albums")) }.mapNotNull(::tagAlbums).toMap()
    // The list also has other people's tags on photos shared through a space; those cannot go on an album.
    Page(session.rows(listOf("tags")).mapNotNull { albumTag(it, session.account.userId, links) })
  }

  override val users: ServerList<List<ServerUser>> = lists.get("users", setOf(CollectionTopics.USERS), ListSerializer(ServerUser.serializer()), eachVisit = true) { session ->
    Page(session.rows(listOf("users")).mapNotNull(::user).filter { it.id != session.account.userId })
  }

  private fun hasSpaces() = has(Capability.SharedSpaces)

  /** Null while the server has not been asked. */
  private fun has(capability: Capability): Boolean? = capabilities().let { if (capability in it) true else if (it.loaded) false else null }

  private suspend fun Session.json(path: List<String>, query: List<Pair<String, Any?>> = emptyList()): JsonElement =
    transport(this).json("GET", path, query = query) ?: unreadable()

  private suspend fun Session.rows(path: List<String>, query: List<Pair<String, Any?>> = emptyList()): List<JsonObject> = transport(this).rows(path, query)

  /** What is no answer of this server's is as good as none. */
  private fun unreadable(): Nothing = throw AppException(AppError.Unreachable)

  internal companion object {
    /** As many as the server gives at once. */
    const val PEOPLE = 100
    const val EVERYBODY = 1000
    const val MAX_PAGES = 100
    const val ACTIVITIES = 50
  }
}
