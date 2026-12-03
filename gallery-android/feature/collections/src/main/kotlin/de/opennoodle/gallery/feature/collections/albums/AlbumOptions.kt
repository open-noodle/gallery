package de.opennoodle.gallery.feature.collections.albums

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AlbumMember
import de.opennoodle.gallery.core.api.AlbumOperation
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.Content
import de.opennoodle.gallery.feature.collections.UserAvatar
import de.opennoodle.gallery.feature.collections.content
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

/** What can be set of an album, and who is in it (`album_options.page.dart`). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlbumOptions(state: AlbumState, model: AlbumModel, pictures: CollectionPictures, onClose: () -> Unit, say: (String) -> Unit, onLeft: () -> Unit) {
  ModalBottomSheet(onClose, Modifier.semantics { testTagsAsResourceId = true }, rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    AlbumOptionsContent(state, model, pictures, say, onClose, onLeft)
  }
}

@Composable
internal fun AlbumOptionsContent(state: AlbumState, model: AlbumModel, pictures: CollectionPictures, say: (String) -> Unit, onClose: () -> Unit, onLeft: () -> Unit) {
  val details = state.details ?: return
  val album = details.album
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  var removing by rememberSaveable { mutableStateOf<String?>(null) }
  var leaving by rememberSaveable { mutableStateOf(false) }
  var unlinking by rememberSaveable { mutableStateOf<String?>(null) }
  var inviting by rememberSaveable { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 32.dp).testTag("album-options")) {
    Text(tr(S.options), Modifier.padding(vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    val activity = state.access(AlbumOperation.SetActivity)
    if (activity != CollectionAccess.Hidden) {
      Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(16.dp)).testTag("activity-switch")
          .toggleable(album.isActivityEnabled, activity == CollectionAccess.Allowed, Role.Switch) { on ->
            scope.launch { if (!model.activity(on).await().isSuccess) say(strings.get(S.errors_unable_to_update_album_info)) }
          }.padding(horizontal = 8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
      ) {
        Column(Modifier.weight(1f)) {
          Text(tr(S.comments_and_likes), style = MaterialTheme.typography.bodyLarge)
          Text(tr(S.let_others_respond), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(album.isActivityEnabled, null, enabled = activity == CollectionAccess.Allowed)
      }
    }
    Heading(tr(S.people))
    val invite = state.access(AlbumOperation.AddUsers)
    if (invite != CollectionAccess.Hidden) Action(CollectionIcons.PersonAdd, tr(S.invite_people), "invite", invite == CollectionAccess.Allowed) { inviting = true }
    for (member in details.members) {
      val isSelf = member.user.id == state.context.viewer
      val mayRemove = !isSelf && member.role != AlbumRole.Owner && state.access(AlbumOperation.RemoveUsers) == CollectionAccess.Allowed
      val mayLeave = isSelf && state.access(AlbumOperation.Leave) == CollectionAccess.Allowed
      Member(member, pictures, isSelf, when {
        mayRemove -> ({ removing = member.user.id.toString() })
        mayLeave -> ({ leaving = true })
        else -> null
      })
    }
    val links = state.links.content(state.context.isOnline)
    if (state.isOwner && links is Content.Shown && links.value.isNotEmpty()) {
      Heading(tr(S.linked_spaces))
      for (link in links.value) {
        val unlink = state.access(AlbumOperation.UnlinkFromSpace)
        Row(
          Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).testTag("linked:${link.space}")
            .clickable(unlink == CollectionAccess.Allowed, role = Role.Button, onClickLabel = tr(S.spaces_linked_albums_unlink)) { unlinking = link.space.toString() }
            .padding(horizontal = 8.dp),
          Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
          Icon(CollectionIcons.Group, null, tint = MaterialTheme.colorScheme.primary)
          Column(Modifier.weight(1f)) {
            Text(link.spaceName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!link.showsInSpace) Text(tr(S.space_albums_hidden_from_space_photos), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
    }
  }
  removing?.let { id ->
    val member = details.members.firstOrNull { it.user.id.toString() == id }
    if (member == null) removing = null
    else Confirm(tr(S.album_remove_user), tr(S.album_remove_user_confirmation, "user" to member.user.name), tr(S.remove_user), {
      removing = null
      scope.launch { if (!model.removeUser(member.user.id).await().isSuccess) say(strings.get(S.shared_album_section_people_action_error)) }
    }, { removing = null })
  }
  if (leaving) Confirm(tr(S.leave_album), tr(S.album_leave_confirmation, "album" to album.name), tr(S.leave), {
    leaving = false
    scope.launch {
      if (model.leave().await().isSuccess) {
        onClose()
        onLeft()
      } else say(strings.get(S.shared_album_section_people_action_error))
    }
  }, { leaving = false })
  unlinking?.let { id ->
    val link = (links(state))?.firstOrNull { it.space.toString() == id }
    if (link == null) unlinking = null
    else Confirm(tr(S.unlink_album_from_space, "space" to link.spaceName), tr(S.unlink_album_from_space_confirmation, "space" to link.spaceName), tr(S.spaces_linked_albums_unlink), {
      unlinking = null
      scope.launch {
        val done = model.unlink(link.space).await()
        say(strings.get(if (done.isSuccess) S.space_album_unlinked_success else S.spaces_linked_albums_error_unlink))
      }
    }, { unlinking = null })
  }
  if (inviting) de.opennoodle.gallery.feature.collections.pick.UserPicker(
    tr(S.invite_people), model.users, details.members.mapTo(HashSet<RemoteId>()) { it.user.id } + listOfNotNull(state.context.viewer), pictures,
    onAdd = { users ->
      val made = model.addUsers(users).await()
      if (made.isSuccess) {
        inviting = false
        say(strings.get(S.users_added_to_album_count, "count" to users.size))
        null
      } else strings.get(S.errors_unable_to_add_album_users)
    },
    onDismiss = { inviting = false },
  )
}

private fun links(state: AlbumState) = state.links.value

@Composable
private fun Heading(text: String) =
  Text(text, Modifier.padding(start = 8.dp, top = 18.dp, bottom = 6.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Action(icon: ImageVector, text: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).testTag(tag).clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
    Text(text, style = MaterialTheme.typography.bodyLarge)
  }
}

@Composable
private fun Member(member: AlbumMember, pictures: CollectionPictures, isSelf: Boolean, onClick: (() -> Unit)?) {
  val label = when {
    member.role == AlbumRole.Owner -> tr(S.owner)
    isSelf -> tr(S.leave_album)
    onClick != null -> tr(S.remove_user)
    else -> null
  }
  Row(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(16.dp)).testTag("member:${member.user.id}")
      .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = label, onClick = onClick) else Modifier).padding(horizontal = 8.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
  ) {
    UserAvatar(member.user.id, member.user.name, member.user.avatarColor, member.user.hasPicture, member.user.pictureChangedAt, pictures, 40.dp)
    Column(Modifier.weight(1f)) {
      Text(member.user.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(member.user.email, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (member.role == AlbumRole.Owner) Text(tr(S.owner), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
  }
}
