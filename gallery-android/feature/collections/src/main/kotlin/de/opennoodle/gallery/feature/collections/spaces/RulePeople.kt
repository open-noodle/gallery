package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.collections.SpacePersonProfile
import de.opennoodle.gallery.core.rest.collections.SpacePersonRules
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.ui.design.components.Avatar
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

@Composable
internal fun RulePerson(profile: SpacePersonProfile, pictures: CollectionPictures, modifier: Modifier = Modifier) {
  val image by produceState<ImageBitmap?>(null, pictures, profile.personGroupId) {
    value = null
    value = pictures.face(profile.personGroupId)
  }
  Row(modifier.padding(vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Avatar(profile.name, "primary", image, 44.dp)
    Text(profile.name.ifBlank { tr(S.unknown) }, style = MaterialTheme.typography.titleMedium)
  }
}

@Composable
internal fun ColumnScope.RulePeople(
  space: RemoteId, calls: SpacePersonRules, pictures: CollectionPictures, choose: (SpacePersonProfile) -> Unit,
) {
  var search by remember { mutableStateOf("") }
  val query = search.trim()
  var profiles by remember(query) { mutableStateOf(emptyList<SpacePersonProfile>()) }
  var cursor by remember(query) { mutableStateOf<String?>(null) }
  var next by remember(query) { mutableStateOf<String?>(null) }
  var failed by remember(query) { mutableStateOf(false) }
  var loading by remember(query) { mutableStateOf(true) }
  LaunchedEffect(query, cursor, loading) {
    if (!loading) return@LaunchedEffect
    failed = false
    if (cursor == null && query.isNotEmpty()) delay(250)
    try {
      val page = calls.people(space, query, cursor)
      ensureActive()
      profiles = (profiles + page.items).distinctBy { it.personGroupId }
      next = page.nextCursor
    } catch (error: AppException) {
      failed = true
    }
    loading = false
  }
  OutlinedTextField(
    value = search, onValueChange = { search = it.take(256) }, singleLine = true,
    modifier = Modifier.fillMaxWidth(), placeholder = { Text(tr(S.search_people)) },
  )
  LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
    items(profiles, key = { it.personGroupId.toString() }) { person ->
      RulePerson(person, pictures, Modifier.fillMaxWidth().clickable { choose(person) })
    }
    item {
      when {
        loading -> CircularProgressIndicator()
        failed -> QuietButton(tr(S.retry), "rule-retry-search") { loading = true }
        profiles.isEmpty() -> Text(tr(S.no_people_found))
        next != null -> QuietButton(tr(S.load_more), "rule-more") { cursor = next; loading = true }
      }
    }
  }
}
