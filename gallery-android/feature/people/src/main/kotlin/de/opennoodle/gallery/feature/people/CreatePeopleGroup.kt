package de.opennoodle.gallery.feature.people

import android.icu.text.ListFormatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.PeopleGroup
import de.opennoodle.gallery.core.api.PeopleList
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.canCreatePeopleGroup
import de.opennoodle.gallery.core.rest.search.peopleMatching
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreatePeopleGroup(
  model: PeopleGroupsModel, list: PeopleList, faces: FacePictures, online: Boolean, onRetry: () -> Unit, onClose: () -> Unit,
) {
  var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
  var customName by rememberSaveable { mutableStateOf<String?>(null) }
  var search by rememberSaveable { mutableStateOf("") }
  val saving = rememberSaving(onClose)
  val scope = rememberCoroutineScope()
  val locale = LocalStrings.current.locale.locale
  val unnamed = tr(S.no_name)
  val people = remember(list.people) { list.people.associateBy { it.filterId } }
  val found = remember(people, search) { peopleMatching(people.values.toList(), search) }
  val suggested = remember(people, selected, locale, unnamed) {
    val names = selected.map { people[it]?.name?.trim()?.ifEmpty { unnamed } ?: unnamed }
    ListFormatter.getInstance(locale).format(names).takeIf { it.length <= PeopleGroup.MAX_NAME }.orEmpty()
  }
  val name = customName ?: suggested
  val title = name.trim()
  val draft = remember(title, selected) { PeopleGroup(title, selected) }
  val duplicate = draft.duplicates(model.items.orEmpty())
  val canCreate = online && selected.all(people::containsKey) && canCreatePeopleGroup(model.items, selected, title)
  Sheet(tr(S.people_collection_create), { if (!saving.isBusy) onClose() }, state = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      item {
        Text(tr(S.people_collection_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      item {
        OutlinedTextField(
          name, { if (it.length <= PeopleGroup.MAX_NAME) customName = it }, Modifier.fillMaxWidth().testTag("people-group-name"), enabled = !saving.isBusy,
          label = { Text(tr(S.people_collection_name)) }, singleLine = true,
        )
      }
      item {
        OutlinedTextField(
          search, { search = it }, Modifier.fillMaxWidth().testTag("people-group-search"), singleLine = true, label = { Text(tr(S.search_people)) },
        )
      }
      when {
        list.isMissing -> item { QuietButton(tr(S.retry), "retry", onClick = onRetry) }
        list.origin == PeopleOrigin.Nowhere -> item { Box(Modifier.fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() } }
        found.isEmpty() -> item { Text(if (search.isBlank()) tr(S.search_no_people) else tr(S.search_no_people_named, "name" to search.trim())) }
        else -> items(found, key = { it.filterId }) { person ->
          val id = person.filterId
          val picked = id in selected
          GroupMember(person, faces, picked, !saving.isBusy && (picked || selected.size < PeopleGroup.MAX_MEMBERS), online) {
            selected = if (picked) selected - id else selected + id
          }
        }
      }
    }
    when {
      !online -> Problem(tr(S.people_server_unreachable))
      duplicate -> Problem(tr(S.people_collection_duplicate))
      else -> saving.error?.let { Problem(failure(it, S.errors_cant_apply_changes)) }
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
      QuietButton(tr(S.cancel), "cancel", enabled = !saving.isBusy, onClick = onClose)
      MainButton(
        tr(S.create), { scope.launch { saving.run { model.change(draft, remove = false) } } },
        Modifier.weight(1f).testTag("people-group-create"), enabled = canCreate, busy = saving.isBusy,
      )
    }
  }
}

@Composable
private fun GroupMember(person: Person, faces: FacePictures, selected: Boolean, enabled: Boolean, online: Boolean, toggle: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("people-group-pick:${person.ref.id}")
      .toggleable(selected, enabled = enabled, role = Role.Checkbox, onValueChange = { toggle() }).padding(vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Face(person, 44.dp, faces, isOnline = online)
    Text(nameOf(person), Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    Checkbox(selected, null, enabled = enabled)
  }
}
