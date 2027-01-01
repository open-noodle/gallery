package de.opennoodle.gallery.core.rest.collections

import de.opennoodle.gallery.core.api.PeopleGroup
import de.opennoodle.gallery.core.api.PeopleGroups
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.model.PeopleCollection
import de.opennoodle.gallery.core.rest.model.PeopleUpdate
import de.opennoodle.gallery.core.rest.model.UserPreferencesUpdateDto
import de.opennoodle.gallery.core.rest.search.LiveSearchServer
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchParams
import de.opennoodle.gallery.core.rest.search.SearchVisibility
import kotlinx.serialization.Serializable

class PeopleGroupsApi(transport: HttpTransport) : PeopleGroups {
  private val caller = ApiCaller(transport)
  private val search = LiveSearchServer(transport)
  private val path = listOf("users", "me", "preferences")

  @Serializable
  private data class Preferences(val people: Groups? = null)

  @Serializable
  private data class Groups(val collections: List<PeopleCollection>? = null)

  private suspend fun request(method: String, body: String? = null): List<PeopleGroup>? {
    val rows = caller.fetch<Preferences>(method, path, body = body).people?.collections ?: return null
    val groups = rows.map { PeopleGroup(it.name, it.personIds) }
    if (groups.size > PeopleGroup.LIMIT || groups.any { !it.isValid } || groups.distinctBy { it.members }.size != groups.size) {
      throw AppException(AppError.Bug(IllegalStateException("Invalid people collections")))
    }
    return groups
  }

  override suspend fun read(): List<PeopleGroup>? = request("GET")

  override suspend fun replace(groups: List<PeopleGroup>): List<PeopleGroup>? {
    val update = PeopleUpdate(collections = groups.map { PeopleCollection(it.name.trim(), it.personIds) })
    return request("PATCH", caller.encode(UserPreferencesUpdateDto(people = update)))
  }

  override suspend fun cover(group: PeopleGroup): RemoteId? {
    val params = SearchParams(personIds = group.personIds, withSharedSpaces = true, visibility = SearchVisibility.Timeline)
    return search.metadata(params, page = 1, order = SearchOrder.Newest, size = 1).hits.firstOrNull()?.id?.let(RemoteId::parse)
  }
}
