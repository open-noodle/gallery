package de.opennoodle.gallery.core.rest.collections

import de.opennoodle.gallery.core.api.AlbumLink
import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionTopics
import de.opennoodle.gallery.core.api.Page
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerMember
import de.opennoodle.gallery.core.api.ServerSpace
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.SpaceActivity
import de.opennoodle.gallery.core.api.SpacePerson
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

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

  override fun people(space: RemoteId, filter: PeopleFilter): ServerList<List<SpacePerson>> {
    suspend fun page(session: Session, offset: Int): List<JsonObject> = session.rows(
      listOf("shared-spaces", "$space", "people"),
      listOf(
        "limit" to PEOPLE, "offset" to offset, "withHidden" to false,
        "type" to when (filter) {
          PeopleFilter.All -> null
          PeopleFilter.People -> "person"
          PeopleFilter.Pets -> "pet"
        },
      ),
    )
    return lists.get(
      "people:$space:$filter", setOf(CollectionTopics.people(space)), ListSerializer(SpacePerson.serializer()), ::hasSpaces,
      more = { session, before ->
        val rows = page(session, before.size)
        val known = before.mapTo(HashSet()) { it.id }
        Page(before + rows.mapNotNull { person(it, space) }.filter { it.id !in known }, rows.size == PEOPLE)
      },
    ) { session ->
      val rows = page(session, 0)
      Page(rows.mapNotNull { person(it, space) }, rows.size == PEOPLE)
    }
  }

  override fun albumLinks(album: RemoteId): ServerList<List<AlbumLink>> = lists.get(
    "links:$album", setOf(CollectionTopics.albumLinks(album)), ListSerializer(AlbumLink.serializer()), { has(Capability.SpaceAlbums) },
    eachVisit = true,
  ) { session ->
    val links = (session.json(listOf("albums", "$album")) as? JsonObject ?: unreadable())["sharedSpaceLinks"] as? JsonArray
    Page(links.orEmpty().filterIsInstance<JsonObject>().mapNotNull(::link))
  }

  override val users: ServerList<List<ServerUser>> = lists.get("users", setOf(CollectionTopics.USERS), ListSerializer(ServerUser.serializer()), eachVisit = true) { session ->
    Page(session.rows(listOf("users")).mapNotNull(::user).filter { it.id != session.account.userId })
  }

  private fun hasSpaces() = has(Capability.SharedSpaces)

  /** Null while the server has not been asked. */
  private fun has(capability: Capability): Boolean? = capabilities().let { if (capability in it) true else if (it.loaded) false else null }

  private suspend fun Session.json(path: List<String>, query: List<Pair<String, Any?>> = emptyList()): JsonElement = try {
    Json.parseToJsonElement(transport(this).execute(ApiRequest("GET", path, query)))
  } catch (_: SerializationException) {
    unreadable()
  }

  private suspend fun Session.rows(path: List<String>, query: List<Pair<String, Any?>> = emptyList()): List<JsonObject> =
    (json(path, query) as? JsonArray ?: unreadable()).filterIsInstance<JsonObject>()

  /** What is no answer of this server's is as good as none. */
  private fun unreadable(): Nothing = throw AppException(AppError.Unreachable)

  internal companion object {
    /** As many as the server gives at once. */
    const val PEOPLE = 100
    const val ACTIVITIES = 50
  }
}
