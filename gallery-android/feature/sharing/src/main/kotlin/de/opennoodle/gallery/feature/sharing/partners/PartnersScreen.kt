package de.opennoodle.gallery.feature.sharing.partners

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionUser
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.Partner
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.partnerAccess
import de.opennoodle.gallery.core.api.partnerCandidates
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.search.ListMatch
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.feature.sharing.Content
import de.opennoodle.gallery.feature.sharing.Note
import de.opennoodle.gallery.feature.sharing.SharingIcons
import de.opennoodle.gallery.feature.sharing.SharingPage
import de.opennoodle.gallery.feature.sharing.SharingPictures
import de.opennoodle.gallery.ui.design.components.SkeletonRows
import de.opennoodle.gallery.feature.sharing.UserAvatar
import de.opennoodle.gallery.feature.sharing.bottomRoom
import de.opennoodle.gallery.feature.sharing.content
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.aboveDock
import de.opennoodle.gallery.ui.design.components.dockedListRoom
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.launch

/** The partners' search: by name or address, in the list's order. */
internal fun partnersMatching(partners: List<Partner>, typed: String): List<Partner> = ListMatch.kept(partners, typed) { listOf(it.user.name, it.user.email) }

/** Who may see the viewer's photos, and who lets the viewer see theirs. [search]: the dock's Search, which narrows both. */
@Composable
fun PartnersScreen(collections: CollectionsPort, context: CollectionContext, pictures: SharingPictures, onOpen: (RemoteId) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier, search: ListSearch? = null) {
  // Null until it was read.
  val partners by collections.partners.collectAsStateWithLifecycle(null as Partners?)
  val searched = search?.open?.collectAsStateWithLifecycle()?.value?.takeIf { it.list == SearchedList.Partners }?.query?.text
  val room = dockedListRoom(searched != null)
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  val haptics = LocalHaptics.current
  var adding by rememberSaveable { mutableStateOf(false) }
  var removing by rememberSaveable { mutableStateOf<String?>(null) }
  fun change(change: CollectionChange, failed: StringKey) {
    scope.launch {
      val result = collections.start(change).await()
      haptics.play(if (result.isSuccess) Haptic.Confirm else Haptic.Reject)
      if (!result.isSuccess) {
        messages.currentSnackbarData?.dismiss()
        messages.showSnackbar(strings.get(failed))
      }
    }
  }
  val access = partnerAccess(context)
  val mayChange = access == CollectionAccess.Allowed
  SharingPage(
    tr(S.partners), onBack, modifier, messages = messages, room = room,
    actions = { if (access != CollectionAccess.Hidden) RoundButton(SharingIcons.PersonAdd, tr(S.add_partner), "add", enabled = mayChange) { adding = true } },
  ) {
    val all = partners
    val shown = remember(all, searched) { all?.let { Partners(partnersMatching(it.sharedWith, searched.orEmpty()), partnersMatching(it.sharedBy, searched.orEmpty())) } }
    val isNarrowed = !searched.isNullOrBlank()
    Column(Modifier.fillMaxSize()) {
    if (access is CollectionAccess.Disabled) Notice(tr(S.sharing_changes_need_server), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp).testTag("needs-server"), warning = false)
    when {
      shown == null -> SkeletonRows(72.dp, rows = 3)
      isNarrowed && shown.sharedWith.isEmpty() && shown.sharedBy.isEmpty() -> Note(Icons.Search, tr(S.no_results), null, "partners-none", Modifier.aboveDock(room))
      shown.sharedWith.isEmpty() && shown.sharedBy.isEmpty() -> Note(
        Icons.SpacesOutline, tr(S.partner_page_empty_message), null, "empty", action = if (access != CollectionAccess.Hidden) tr(S.add_partner) else null,
        actionTag = "add-first", onAction = { adding = true }, actionEnabled = mayChange,
      )
      else -> LazyColumn(Modifier.fillMaxSize().testTag("partners"), contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = bottomRoom() + room), horizontalAlignment = Alignment.CenterHorizontally) {
        if (!isNarrowed || shown.sharedWith.isNotEmpty()) item("with") {
          Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
            GroupHeading(tr(S.shared_by_you))
            if (shown.sharedWith.isEmpty()) {
              Text(tr(S.partner_page_empty_message), Modifier.padding(horizontal = 6.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
              if (access != CollectionAccess.Hidden) AddButton(mayChange) { adding = true }
            } else {
              Group {
                for (partner in shown.sharedWith) PartnerRow(partner, pictures, Modifier.testTag("with:${partner.user.id}")) {
                  if (access != CollectionAccess.Hidden) RoundButton(
                    SharingIcons.PersonRemove, "${tr(S.remove)}, ${partner.user.name}", "remove:${partner.user.id}", tint = MaterialTheme.colorScheme.error, enabled = mayChange,
                  ) { removing = "${partner.user.id}" }
                }
              }
            }
          }
        }
        if (shown.sharedBy.isNotEmpty()) item("by") {
          Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
            GroupHeading(tr(S.shared_with_me))
            Group {
              for (partner in shown.sharedBy) PartnerRow(
                partner, pictures, Modifier.clickable(role = Role.Button) { onOpen(partner.user.id) }.testTag("by:${partner.user.id}"), tr(S.partner_list_user_photos, "user" to partner.user.name),
                null,
              ) { Icon(Icons.Forward, null, Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
          }
        }
      }
    }
    }
  }
  if (adding) AddPartnerDialog(collections, partners ?: Partners.None, context.viewer, pictures, { adding = false }) { user ->
    adding = false
    change(CollectionChange.AddPartner(user), S.errors_unable_to_add_partners)
  }
  val leaving = removing?.let { id -> partners?.sharedWith?.firstOrNull { "${it.user.id}" == id } }
  if (leaving != null) Confirm(
    tr(S.stop_photo_sharing), tr(S.partner_page_stop_sharing_content, "partner" to leaving.user.name), tr(S.remove),
    {
      removing = null
      change(CollectionChange.RemovePartner(leaving.user.id), S.errors_unable_to_remove_partner)
    },
    { removing = null }, danger = true,
  )
}

@Composable
private fun AddButton(enabled: Boolean, onClick: () -> Unit) =
  SecondButton(tr(S.add_partner), onClick, Modifier.testTag("add-first"), enabled, icon = SharingIcons.PersonAdd, fill = false)

@Composable
private fun PartnerRow(partner: Partner, pictures: SharingPictures, modifier: Modifier, title: String = partner.user.name, sub: String? = partner.user.email, trailing: @Composable () -> Unit) {
  Row(modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
    UserPicture(partner.user, pictures)
    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
      Text(title, style = MaterialTheme.typography.bodyLarge)
      if (!sub.isNullOrEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    trailing()
  }
}

@Composable
internal fun UserPicture(user: CollectionUser, pictures: SharingPictures, modifier: Modifier = Modifier) =
  UserAvatar(user.id, user.name, user.avatarColor, user.hasPicture, user.pictureChangedAt, pictures, 40.dp, modifier)

/** Whom to share with. The server says who there is; what it said last is there without it, and nothing can be chosen then. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddPartnerDialog(
  collections: CollectionsPort, partners: Partners, viewer: RemoteId?, pictures: SharingPictures, onDismiss: () -> Unit, onChoose: (RemoteId) -> Unit,
) {
  val state by collections.lists.users.state.collectAsStateWithLifecycle()
  Sheet(tr(S.partner_page_select_partner), onDismiss, state = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    when (val content = state.content()) {
      Content.Loading -> SkeletonRows(56.dp, rows = 3)
      is Content.Missing -> Text(tr(S.sharing_needs_server), Modifier.testTag("offline"))
      is Content.Shown -> {
        val candidates = partnerCandidates(content.value, partners, viewer)
        if (candidates.isEmpty()) Text(tr(S.partner_page_no_more_users), Modifier.testTag("nobody"))
        else Group {
          LazyColumn(Modifier.heightIn(max = 480.dp).testTag("candidates")) { items(candidates, key = { "${it.id}" }) { Candidate(it, pictures) { onChoose(it.id) } } }
        }
      }
    }
    QuietButton(tr(S.cancel), "close", Modifier.fillMaxWidth(), onClick = onDismiss)
  }
}

@Composable
private fun Candidate(user: ServerUser, pictures: SharingPictures, onChoose: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button, onClick = onChoose).testTag("candidate:${user.id}").padding(start = 18.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
  ) {
    Box { UserAvatar(user.id, user.name, user.avatarColor, user.hasPicture, user.pictureChangedAt, pictures, 40.dp) }
    Column(Modifier.weight(1f)) {
      Text(user.name, style = MaterialTheme.typography.bodyLarge)
      if (user.email.isNotEmpty()) Text(user.email, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}
