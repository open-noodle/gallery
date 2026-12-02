package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.MemberAction
import de.opennoodle.gallery.core.api.MemberManagement
import de.opennoodle.gallery.core.api.MemberPermission
import de.opennoodle.gallery.core.api.SpaceMember
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.api.spaceRole
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.feature.collections.BarIcon
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPage
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.Note
import de.opennoodle.gallery.feature.collections.OfflineMark
import de.opennoodle.gallery.feature.collections.SkeletonRows
import de.opennoodle.gallery.feature.collections.UserAvatar
import de.opennoodle.gallery.feature.collections.bottomRoom
import de.opennoodle.gallery.feature.collections.pick.UserPicker
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

/**
 * Who is in a space, their roles, and what the viewer may change of them (appendix B; `space_members.page.dart`). Known as last synced
 * without the server, and then not changed (4.12). [onLeft]: the viewer left, and the space's page goes too, without asking again.
 */
@Composable
fun MembersPage(model: SpaceModel, pictures: CollectionPictures, onBack: () -> Unit, onLeft: () -> Unit) {
  val state by model.state.collectAsStateWithLifecycle()
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  var picking by rememberSaveable { mutableStateOf(false) }
  var removing by rememberSaveable { mutableStateOf<String?>(null) }
  var leaving by rememberSaveable { mutableStateOf(false) }
  var choosing by rememberSaveable { mutableStateOf<String?>(null) }
  LaunchedEffect(model) { model.visit() }
  fun say(text: String) {
    scope.launch { messages.showSnackbar(text) }
  }
  val space = state.space
  val add = state.access(SpaceOperation.AddMembers)
  CollectionPage(
    tr(S.members), onBack, messages = messages,
    actions = {
      if (!state.context.isOnline || state.members.error != null) OfflineMark()
      if (add == CollectionAccess.Allowed) BarIcon(CollectionIcons.PersonAdd, tr(S.spaces_add_member), "add-member") { picking = true }
    },
  ) {
    when {
      space == null && !state.isRead -> SkeletonRows(64.dp)
      space == null -> Note(CollectionIcons.Group, tr(S.spaces_members_load_failed, "error" to ""), null, "members-missing")
      else -> LazyColumn(Modifier.fillMaxSize().testTag("members"), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = bottomRoom())) {
        items(space.members, { it.user.id.toString() }) { member ->
          val actions = state.actionsOn(member)
          MemberRow(member, spaceRole(space.createdBy, member.role, member.user.id), member.user.id == state.context.viewer, pictures, actions) { action ->
            when (action) {
              MemberAction.MakeEditor, MemberAction.MakeViewer -> choosing = member.user.id.toString()
              MemberAction.Remove -> removing = member.user.id.toString()
              MemberAction.Leave -> leaving = true
            }
          }
          if (choosing == member.user.id.toString()) RoleMenu(member.role, actions, { choosing = null }) { role ->
            choosing = null
            scope.launch {
              val done = model.setRole(member.user.id, role).await()
              say(
                if (done.isSuccess) strings.get(S.spaces_changed_role, "name" to member.user.name, "role" to strings.get(if (role == SpaceRole.Editor) S.role_editor else S.role_viewer))
                else strings.get(S.errors_error_updating_member_role),
              )
            }
          }
        }
        val management = space.management
        if (state.access(SpaceOperation.SetMemberPermissions) == CollectionAccess.Allowed && management != null) item("permissions") {
          Permissions(management) { permission, allowed ->
            scope.launch { if (!model.permit(permission, allowed).await().isSuccess) say(strings.get(S.errors_unable_to_update_space)) }
          }
        }
      }
    }
  }
  if (picking && space != null) UserPicker(
    tr(S.spaces_add_members), model.users, space.members.mapTo(HashSet()) { it.user.id } + listOfNotNull(state.context.viewer), pictures,
    onAdd = { users ->
      val done = model.addMembers(users).await()
      if (done.isSuccess) {
        picking = false
        say(strings.get(S.spaces_added_members, "count" to users.size))
        null
      } else strings.get(S.spaces_add_members_failed)
    },
    onDismiss = { picking = false },
  )
  removing?.let { id ->
    val member = space?.members?.firstOrNull { it.user.id.toString() == id }
    if (member == null) removing = null
    else Confirm(tr(S.spaces_remove_member), tr(S.spaces_remove_member_confirmation, "name" to member.user.name), tr(S.remove), {
      removing = null
      scope.launch {
        val done = model.removeMember(member.user.id).await()
        say(strings.get(if (done.isSuccess) S.spaces_activity_was_removed else S.errors_error_removing_member, "name" to member.user.name))
      }
    }, { removing = null })
  }
  if (leaving) Confirm(tr(S.spaces_leave), tr(S.spaces_leave_this_space_confirmation), tr(S.leave), {
    leaving = false
    scope.launch { if (model.leave().await().isSuccess) onLeft() else say(strings.get(S.scaffold_body_error_occurred)) }
  }, { leaving = false })
}

@Composable
internal fun roleLabel(role: SpaceRole?): String? = when (role) {
  SpaceRole.Owner -> tr(S.owner)
  SpaceRole.Editor -> tr(S.role_editor)
  SpaceRole.Viewer -> tr(S.role_viewer)
  null -> null
}

@Composable
private fun MemberRow(
  member: SpaceMember, role: SpaceRole?, isSelf: Boolean, pictures: CollectionPictures, actions: Set<MemberAction>, onAction: (MemberAction) -> Unit,
) {
  // One tap, one thing: roles first, as the Flutter app has them; removing and leaving otherwise.
  val first = when {
    MemberAction.MakeEditor in actions -> MemberAction.MakeEditor
    MemberAction.Remove in actions -> MemberAction.Remove
    MemberAction.Leave in actions -> MemberAction.Leave
    else -> null
  }
  val label = when (first) {
    MemberAction.MakeEditor, MemberAction.MakeViewer -> tr(S.role)
    MemberAction.Remove -> tr(S.remove_from_space)
    MemberAction.Leave -> tr(S.spaces_leave)
    null -> null
  }
  Row(
    Modifier.fillMaxWidth().heightIn(min = 68.dp).clip(RoundedCornerShape(18.dp)).testTag("member:${member.user.id}")
      .then(if (first != null) Modifier.clickable(role = Role.Button, onClickLabel = label) { onAction(first) } else Modifier)
      .semantics(mergeDescendants = true) { }.padding(horizontal = 10.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
  ) {
    UserAvatar(member.user.id, member.user.name, member.user.avatarColor, member.user.hasPicture, member.user.pictureChangedAt, pictures, 40.dp)
    Column(Modifier.weight(1f)) {
      Text(member.user.name + if (isSelf) " · ${tr(S.you)}" else "", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(member.user.email, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    roleLabel(role)?.let {
      Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.testTag("role:${member.user.id}")) {
        Text(it, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge)
      }
    }
  }
  if (MemberAction.Remove in actions && first != MemberAction.Remove) {
    Row(
      Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp)).testTag("remove:${member.user.id}")
        .clickable(role = Role.Button) { onAction(MemberAction.Remove) }.padding(start = 64.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) { Text(tr(S.remove_from_space), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge) }
  }
}

@Composable
private fun RoleMenu(current: SpaceRole?, actions: Set<MemberAction>, onDismiss: () -> Unit, onChoose: (SpaceRole) -> Unit) {
  DropdownMenu(true, onDismiss) {
    for ((role, action) in listOf(SpaceRole.Editor to MemberAction.MakeEditor, SpaceRole.Viewer to MemberAction.MakeViewer)) {
      if (action !in actions) continue
      DropdownMenuItem(
        { Text(roleLabel(role)!!) }, { if (role == current) onDismiss() else onChoose(role) }, Modifier.testTag("make:${role.name}"),
        leadingIcon = if (role == current) ({ Icon(Icons.Check, null) }) else null,
      )
    }
  }
}

/** The owner lets editors add members and change roles, or leaves it to the server's default (`space_member_permissions.dart`). */
@Composable
private fun Permissions(management: MemberManagement, onChange: (MemberPermission, Boolean?) -> Unit) {
  Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 16.dp).testTag("permissions"), Arrangement.spacedBy(6.dp)) {
    for (permission in MemberPermission.entries) {
      Text(
        tr(if (permission == MemberPermission.EditorsAddMembers) S.spaces_editors_can_add_members else S.spaces_editors_can_change_roles),
        Modifier.padding(top = 10.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall,
      )
      val now = management.setting(permission)
      Column(Modifier.selectableGroup()) {
        val default = tr(if (management.serverDefault(permission)) S.spaces_member_permission_server_default_on else S.spaces_member_permission_server_default_off)
        for ((value, text) in listOf(null to default, true to tr(S.spaces_member_permission_on), false to tr(S.spaces_member_permission_off))) {
          Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp)).testTag("permission:${permission.name}:$value")
              .selectable(now == value, role = Role.RadioButton) { if (now != value) onChange(permission, value) }.padding(horizontal = 4.dp),
            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
          ) {
            RadioButton(now == value, null, Modifier.size(24.dp))
            Text(text, style = MaterialTheme.typography.bodyLarge)
          }
        }
      }
    }
  }
}
