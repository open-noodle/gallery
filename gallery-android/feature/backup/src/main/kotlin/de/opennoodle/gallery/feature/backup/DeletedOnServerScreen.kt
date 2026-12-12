package de.opennoodle.gallery.feature.backup

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.DeletedOnServer
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.ui.design.components.AnswerCard
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

// Photos deleted on the server that are still on this phone (owner, 2026-12-06, as on iOS). A card of the backup screen, never a popup
// and never the account picture's mark: nothing is wrong. The user deletes them here too, all at once or some of them, or keeps them
// here and off the server (the "Left out" group, where Try again undoes it). Android asks before anything is deleted, once for all.

/** What the card and the page do. Null: all that is offered now. Whatever they say afterwards is their own toast. */
interface DeletedOnServerActions {
  suspend fun load(): List<DeletedOnServer>?
  fun delete(chosen: Set<DeviceKey>?)
  fun keep(chosen: Set<DeviceKey>?)
  fun back()
}

/** [away]: the server cannot be asked whether it still deleted them, so nothing is deleted. [busy]: one of the two is under way. */
data class DeletedOnServerState(val count: Int, val away: Boolean, val busy: Boolean = false, val version: Any? = null)

/** On the backup screen while there are any. */
@Composable
internal fun DeletedOnServerCard(state: DeletedOnServerState, actions: DeletedOnServerActions, onOpen: () -> Unit, modifier: Modifier = Modifier) {
  AnswerCard(
    StatusIcons.Trash, MaterialTheme.colorScheme.onSurfaceVariant, tr(S.backup_deleted_on_server_title, "count" to state.count),
    tr(S.backup_deleted_on_server_phone_text), modifier.testTag("deleted-on-server"),
    buttons = {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        QuietButton(tr(S.control_bottom_app_bar_delete_from_local), "deleted-on-server-delete", enabled = !state.away && !state.busy) { actions.delete(null) }
        QuietButton(tr(S.keep_on_device), "deleted-on-server-keep", enabled = !state.busy) { actions.keep(null) }
        QuietButton(tr(S.view_all), "deleted-on-server-see", enabled = !state.busy, onClick = onOpen)
      }
    },
  )
}

/** Each of them with its picture, all chosen at first; the user may leave some out before deleting or keeping them. */
@Composable
fun DeletedOnServerScreen(state: DeletedOnServerState, actions: DeletedOnServerActions, modifier: Modifier = Modifier) {
  var photos by remember { mutableStateOf<List<DeletedOnServer>?>(null) }
  var chosen by remember { mutableStateOf(emptySet<DeviceKey>()) }
  var seen by remember { mutableStateOf(emptySet<DeviceKey>()) }
  // What is new is chosen; what the user left out stays so.
  LaunchedEffect(state.version, state.busy) {
    val found = actions.load() ?: return@LaunchedEffect
    val keys = found.mapTo(LinkedHashSet()) { it.device }
    chosen = chosen.intersect(keys) + (keys - seen)
    seen = keys
    photos = found
  }
  val picked = photos.orEmpty().map { it.device }.filter { it in chosen }.toSet()
  LargePage(tr(S.backup_deleted_on_server), actions::back, modifier) {
    LazyColumn(
      Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).testTag("deleted-on-server-photos"),
      contentPadding = PaddingValues(14.dp, largePageTop(), 14.dp, largePageBottom()), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      item(key = "lead") {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 12.dp), Arrangement.spacedBy(10.dp)) {
          Text(tr(S.backup_deleted_on_server_phone_text), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
          if (state.away) Notice(tr(S.backup_verify_offline), Modifier.testTag("offline"))
          if (!photos.isNullOrEmpty()) {
            MainButton(
              tr(S.control_bottom_app_bar_delete_from_local), { actions.delete(picked) }, Modifier.testTag("delete-chosen"),
              enabled = picked.isNotEmpty() && !state.away && !state.busy, busy = state.busy,
            )
            FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
              QuietButton(tr(S.keep_on_device), "keep-chosen", enabled = picked.isNotEmpty() && !state.busy) { actions.keep(picked) }
              val all = picked.size == photos.orEmpty().size
              QuietButton(tr(if (all) S.deselect_all else S.select_all), "choose-all", enabled = !state.busy) {
                chosen = if (all) emptySet() else photos.orEmpty().mapTo(HashSet()) { it.device }
              }
            }
            Text(tr(S.selected_count, "count" to picked.size), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
          }
        }
      }
      val shown = photos
      if (shown == null) {
        item(key = "loading") { LoadingSpinner(Modifier.padding(vertical = 40.dp)) }
      } else if (shown.isEmpty()) {
        item(key = "empty") { EmptyState(StatusIcons.CloudDone, tr(S.backup_nothing_left), null, Modifier.testTag("nothing-left")) }
      }
      items(shown.orEmpty(), key = { "${it.device.volume}/${it.device.storeVersion}/${it.device.id}" }) { photo ->
        val isChosen = photo.device in chosen
        DeletedRow(photo, isChosen, !state.busy, Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
          chosen = if (isChosen) chosen - photo.device else chosen + photo.device
        }
      }
    }
  }
}

@Composable
private fun DeletedRow(photo: DeletedOnServer, isChosen: Boolean, enabled: Boolean, modifier: Modifier, onToggle: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(
    modifier.clip(MaterialTheme.shapes.medium).clickable(enabled = enabled, role = Role.Checkbox, onClick = onToggle).padding(vertical = 6.dp)
      .testTag("deleted:${photo.name}"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Thumb(Picture(photo.device, photo.isVideo), Modifier.size(64.dp).clip(MaterialTheme.shapes.medium))
    Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
      Text(photo.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
      Text(rememberMoments().dayAndTime(photo.createdAt), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
      Text(tr(if (photo.isInTrash) S.backup_group_trash else S.backup_deleted_for_good), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    Checkbox(isChosen, null, enabled = enabled)
  }
}
