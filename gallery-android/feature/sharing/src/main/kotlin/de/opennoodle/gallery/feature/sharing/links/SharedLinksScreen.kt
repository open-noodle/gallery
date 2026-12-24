package de.opennoodle.gallery.feature.sharing.links

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.linkAccess
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.links.SharedLink
import de.opennoodle.gallery.core.rest.links.SharedLinks
import de.opennoodle.gallery.core.rest.search.ListMatch
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.feature.sharing.Content
import de.opennoodle.gallery.feature.sharing.LastKnown
import de.opennoodle.gallery.feature.sharing.MissingNote
import de.opennoodle.gallery.feature.sharing.Note
import de.opennoodle.gallery.feature.sharing.SharingIcons
import de.opennoodle.gallery.feature.sharing.SharingPage
import de.opennoodle.gallery.feature.sharing.SharingPictures
import de.opennoodle.gallery.ui.design.components.SkeletonRows
import de.opennoodle.gallery.feature.sharing.SwipeToAsk
import de.opennoodle.gallery.feature.sharing.Thumbnail
import de.opennoodle.gallery.feature.sharing.bottomRoom
import de.opennoodle.gallery.feature.sharing.content
import de.opennoodle.gallery.feature.sharing.now
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.aboveDock
import de.opennoodle.gallery.ui.design.components.dockedListRoom
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.launch

/** Where a link's address goes. [addressOf] is null while no server is known. */
interface LinkOutlet {
  fun addressOf(link: SharedLink): String?
  fun copy(address: String)
  fun share(address: String)
}

/** [search]: the dock's Search, which narrows the links by the title a card shows and by the description. */
@Composable
fun SharedLinksScreen(
  links: SharedLinks, context: CollectionContext, outlet: LinkOutlet, pictures: SharingPictures, onOpen: (RemoteId) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
  search: ListSearch? = null,
) {
  val searched = search?.open?.collectAsStateWithLifecycle()?.value?.takeIf { it.list == SearchedList.SharedLinks }?.query?.text
  val room = dockedListRoom(searched != null)
  val state by links.all.state.collectAsStateWithLifecycle()
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  val haptics = LocalHaptics.current
  val policy = LocalMotionPolicy.current
  // Its id, so that the question outlives the process.
  var deleting by rememberSaveable { mutableStateOf<String?>(null) }
  fun say(text: String) {
    scope.launch {
      messages.currentSnackbarData?.dismiss()
      messages.showSnackbar(text)
    }
  }
  val copy = { link: SharedLink ->
    val address = outlet.addressOf(link)
    if (address == null) {
      haptics.play(Haptic.Reject)
      say(strings.get(S.shared_link_error_server_url_fetch))
    } else {
      outlet.copy(address)
      say(strings.get(S.shared_link_clipboard_copied_massage))
    }
  }
  SharingPage(tr(S.shared_link_app_bar_title), onBack, modifier, messages = messages, room = room) {
    when (val content = state.content(context.isOnline)) {
      Content.Loading -> SkeletonRows(124.dp)
      is Content.Missing -> MissingNote(content.error, S.shared_links_load_failed, { scope.launch { links.all.refresh() } })
      is Content.Shown -> if (content.value.isEmpty()) {
        Note(SharingIcons.Link, tr(S.you_dont_have_any_shared_links), null, "empty")
      } else {
        val found = remember(content.value, searched, strings) { ListMatch.kept(content.value, searched.orEmpty()) { listOf(titleOf(it, strings), it.description) } }
        if (found.isEmpty()) Note(Icons.Search, tr(S.no_results), null, "links-none", Modifier.aboveDock(room))
        else LazyVerticalGrid(
          GridCells.Adaptive(330.dp), Modifier.fillMaxSize().testTag("links"), contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = bottomRoom() + room),
          horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          content.staleSince?.let { since -> item("last known", span = { GridItemSpan(maxLineSpan) }) { LastKnown(since) } }
          items(found, key = { "${it.id}" }) { link ->
            LinkCard(
              link, linkAccess(context) == CollectionAccess.Allowed, pictures, { onOpen(link.id) }, { copy(link) },
              { outlet.addressOf(link)?.let(outlet::share) ?: copy(link) }, { deleting = "${link.id}" },
              Modifier.animateItem(policy.fade(), policy.movement(Spring.Gentle), policy.fade()),
            )
          }
        }
      }
    }
  }
  deleting?.let { id ->
    DeleteLink(onDismiss = { deleting = null }) {
      deleting = null
      scope.launch {
        val result = links.delete(RemoteId.parse(id) ?: return@launch).await()
        haptics.play(if (result.isSuccess) Haptic.Confirm else Haptic.Reject)
        if (!result.isSuccess) say(strings.get(S.errors_unable_to_delete_shared_link))
      }
    }
  }
}

@Composable
internal fun DeleteLink(onDismiss: () -> Unit, onDelete: () -> Unit) =
  Confirm(tr(S.delete_shared_link_dialog_title), tr(S.confirm_delete_shared_link), tr(S.delete), onDelete, onDismiss, danger = true)

/** The name of what is shared. */
@Composable
internal fun titleOf(link: SharedLink): String = titleOf(link, LocalStrings.current)

private fun titleOf(link: SharedLink, strings: Strings): String = when {
  link.isOfAlbum -> link.album ?: strings.get(S.public_album)
  else -> strings.get(S.shared_link_individual_shared)
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun LinkCard(
  link: SharedLink, mayDelete: Boolean, pictures: SharingPictures, onOpen: () -> Unit, onCopy: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit, modifier: Modifier,
) {
  val haptics = LocalHaptics.current
  val colors = MaterialTheme.colorScheme
  val source = remember { MutableInteractionSource() }
  val shape = MaterialTheme.shapes.medium
  val copyLabel = tr(S.copy_link)
  val deleteLabel = tr(S.delete)
  SwipeToAsk(mayDelete, shape, .4f, false, onDelete, modifier) {
    Surface(
      Modifier.fillMaxWidth().pressed(source, Press.Card).focusRing(source, shape).testTag("link:${link.id}").combinedClickable(
        source, null, role = Role.Button, onLongClickLabel = copyLabel,
        onLongClick = {
          haptics.play(Haptic.LongPress)
          onCopy()
        },
        onClick = onOpen,
      ).semantics(mergeDescendants = true) {
        customActions = listOfNotNull(
          CustomAccessibilityAction(copyLabel) { onCopy(); true },
          if (mayDelete) CustomAccessibilityAction(deleteLabel) { onDelete(); true } else null,
        )
      },
      shape, colors.surfaceContainerHigh,
    ) {
      Row(Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
        Thumbnail(link.thumbnail, pictures, MaterialTheme.shapes.small, Modifier.width(84.dp).height(100.dp))
        Column(Modifier.weight(1f).padding(start = 14.dp, top = 2.dp), Arrangement.spacedBy(4.dp)) {
          Text(titleOf(link), color = colors.primary, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
          if (link.description.isNotEmpty()) Text(link.description, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
          ExpiryLine(link)
          FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (link.options.allowUpload) Chip(tr(S.upload))
            if (link.options.allowDownload) Chip(tr(S.download))
            if (link.options.showMetadata) Chip(tr(S.shared_link_info_chip_metadata))
            if (link.options.password.isNotEmpty()) Chip(tr(S.password))
          }
        }
        LinkMenu(link, mayDelete, onCopy, onShare, onDelete)
      }
    }
  }
}

@Composable
private fun ExpiryLine(link: SharedLink) {
  val expiry = Expiry.of(link.options.expiresAt, now())
  val color = if (expiry == Expiry.Expired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
  Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(Icons.Clock, null, Modifier.size(16.dp), tint = color)
    Text(text(expiry), color = color, style = MaterialTheme.typography.bodyMedium, fontWeight = if (expiry == Expiry.Expired) FontWeight.SemiBold else null)
  }
}

@Composable
private fun Chip(text: String) {
  Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
    Text(text, Modifier.padding(horizontal = 9.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium)
  }
}

@Composable
private fun LinkMenu(link: SharedLink, mayDelete: Boolean, onCopy: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
  var open by remember { mutableStateOf(false) }
  fun choose(what: () -> Unit) = {
    open = false
    what()
  }
  Box {
    RoundButton(SharingIcons.More, tr(S.more), "more:${link.id}") { open = true }
    // A window of its own.
    DropdownMenu(open, { open = false }, Modifier.semantics { testTagsAsResourceId = true }) {
      DropdownMenuItem({ Text(tr(S.copy_link)) }, choose(onCopy), Modifier.testTag("copy"), leadingIcon = { Icon(SharingIcons.Copy, null) })
      DropdownMenuItem({ Text(tr(S.share)) }, choose(onShare), Modifier.testTag("share"), leadingIcon = { Icon(SharingIcons.Share, null) })
      HorizontalDivider()
      val red = MaterialTheme.colorScheme.error
      DropdownMenuItem(
        { Text(tr(S.delete)) }, choose(onDelete), Modifier.testTag("delete"), leadingIcon = { Icon(SharingIcons.Delete, null) }, enabled = mayDelete,
        colors = MenuDefaults.itemColors(textColor = red, leadingIconColor = red),
      )
    }
  }
}
