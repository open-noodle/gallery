package de.opennoodle.gallery.feature.people

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import de.opennoodle.gallery.core.api.PeopleGroup
import de.opennoodle.gallery.core.api.PeopleGroups
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.canCreatePeopleGroup
import de.opennoodle.gallery.core.api.personToken
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.search.PersonPick
import de.opennoodle.gallery.core.rest.search.SearchStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PeopleGroupsModel(
  private val api: PeopleGroups,
  private val loadPhoto: suspend (RemoteId, Int) -> ImageBitmap?,
  private val onOpen: (SearchStart) -> Unit,
) {
  private val updates = Mutex()
  var items by mutableStateOf<List<PeopleGroup>?>(null)
    private set
  var readError by mutableStateOf<AppError?>(null)
    private set

  suspend fun refresh(): Unit = updates.withLock {
    try {
      items = api.read()
      readError = null
    } catch (e: AppException) {
      readError = e.error
    }
  }

  suspend fun change(group: PeopleGroup, remove: Boolean): AppError? = updates.withLock {
    val before = items ?: return@withLock AppError.Unsupported
    if (remove && group !in before) return@withLock AppError.Gone
    if (!remove && !canCreatePeopleGroup(before, group.personIds, group.name)) return@withLock AppError.Validation(null)
    try {
      items = api.replace(if (remove) before - group else before + group)
      if (items == null) AppError.Unsupported else null
    } catch (e: AppException) {
      e.error
    }
  }

  suspend fun cover(group: PeopleGroup, side: Int): ImageBitmap? = api.cover(group)?.let { loadPhoto(it, side) }

  fun open(group: PeopleGroup, people: List<Person>, unnamed: String) {
    val picks = group.personIds.map { id ->
      val token = personToken(id) ?: return
      val person = people.find { it.filterId == token }
      val type = if (token.startsWith("space-person:")) "space-person" else "user-person"
      PersonPick(id, person?.name?.ifBlank { unnamed } ?: unnamed, token.substringAfter(':'), type, person?.ref?.space?.toString())
    }
    onOpen(SearchStart.peopleGroup(picks))
  }
}
