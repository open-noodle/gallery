package de.opennoodle.gallery.feature.collections.pick

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPage
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.Content
import de.opennoodle.gallery.feature.collections.MissingNote
import de.opennoodle.gallery.feature.collections.Note
import de.opennoodle.gallery.ui.design.components.SkeletonRows
import de.opennoodle.gallery.feature.collections.UserAvatar
import de.opennoodle.gallery.feature.collections.content
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

/**
 * Accounts to add to an album or a space: everyone the server knows but [except]. [onAdd] returns null when it was done, or what to
 * say; the picker stays until then.
 */
@Composable
fun UserPicker(
  title: String,
  users: ServerList<List<ServerUser>>,
  except: Set<RemoteId>,
  pictures: CollectionPictures,
  onAdd: suspend (List<RemoteId>) -> String?,
  onDismiss: () -> Unit,
) {
  val listed by users.state.collectAsStateWithLifecycle()
  LaunchedEffect(users) { users.refresh() }
  val chosen = remember { mutableStateListOf<String>() }
  var busy by remember { mutableStateOf(false) }
  var problem by rememberSaveable { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  // design: choosing people to add is a full-screen step of its own (spec, Modals)
  Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    CollectionPage(title, onDismiss, Modifier.semantics { testTagsAsResourceId = true }.testTag("user-picker")) {
      when (val content = listed.content()) {
        Content.Loading -> SkeletonRows(56.dp)
        is Content.Missing -> MissingNote(content.error, tr(S.scaffold_body_error_occurred), { scope.launch { users.refresh() } })
        is Content.Shown -> {
          val candidates = content.value.filter { it.id !in except }.sortedBy { it.name.lowercase() }
          if (candidates.isEmpty()) Note(CollectionIcons.Group, tr(S.spaces_no_users_to_add), null, "no-users")
          else Column(Modifier.fillMaxSize()) {
            Text(tr(S.suggestions), Modifier.padding(start = 20.dp, top = 8.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) {
              items(candidates, { it.id.toString() }) { user ->
                val on = user.id.toString() in chosen
                Row(
                  Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("user:${user.id}")
                    .toggleable(on, role = Role.Checkbox) { if (it) chosen += user.id.toString() else chosen -= user.id.toString() }.padding(horizontal = 12.dp),
                  Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                ) {
                  UserAvatar(user.id, user.name, user.avatarColor, user.hasPicture, user.pictureChangedAt, pictures, 40.dp)
                  Column(Modifier.weight(1f)) {
                    Text(user.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(user.email, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                  }
                  Checkbox(on, null)
                }
              }
            }
            Box(Modifier.fillMaxWidth().padding(16.dp)) {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                problem?.let { Problem(it) }
                MainButton(
                  tr(S.add),
                  {
                    busy = true
                    problem = null
                    scope.launch {
                      problem = onAdd(chosen.mapNotNull(RemoteId::parse))
                      busy = false
                    }
                  },
                  Modifier.testTag("add-users"), enabled = chosen.isNotEmpty(), busy = busy,
                )
              }
            }
          }
        }
      }
    }
  }
}
