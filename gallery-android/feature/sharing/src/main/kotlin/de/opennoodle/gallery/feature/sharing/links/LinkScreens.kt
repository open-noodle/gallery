package de.opennoodle.gallery.feature.sharing.links

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.linkAccess
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.links.LinkDraft
import de.opennoodle.gallery.core.rest.links.LinkOptions
import de.opennoodle.gallery.core.rest.links.LinkResult
import de.opennoodle.gallery.core.rest.links.SharedLink
import de.opennoodle.gallery.core.rest.links.SharedLinks
import de.opennoodle.gallery.core.rest.links.isSlugTaken
import de.opennoodle.gallery.feature.sharing.Content
import de.opennoodle.gallery.feature.sharing.MissingNote
import de.opennoodle.gallery.feature.sharing.Note
import de.opennoodle.gallery.feature.sharing.SharingIcons
import de.opennoodle.gallery.feature.sharing.SharingPage
import de.opennoodle.gallery.feature.sharing.SkeletonRows
import de.opennoodle.gallery.feature.sharing.bottomRoom
import de.opennoodle.gallery.feature.sharing.content
import de.opennoodle.gallery.feature.sharing.isServerAway
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What has to be said before a link of [draft] is made, and whether it can be. */
internal enum class LinkWarning {
  /** Other members' photos become public with it. */
  Contributed,

  /** The same, and only the server knows how many. */
  ContributedToAlbum,

  /** This server leaves other members' photos out. */
  OthersLeftOut,

  /** And then nothing remains. */
  NothingOwned;

  companion object {
    fun of(draft: LinkDraft, knowsSpaces: Boolean): LinkWarning? = when {
      draft.space == null -> null
      draft.album != null -> ContributedToAlbum.takeIf { knowsSpaces }
      draft.contributed == 0 -> null
      knowsSpaces -> Contributed
      draft.contributed < draft.assets.size -> OthersLeftOut
      else -> NothingOwned
    }
  }
}

/** [draft] is null while it is read. [onReady] is asked before the first address is shown: the domain of links may be new. */
@Composable
fun NewLinkScreen(
  draft: LinkDraft?, links: SharedLinks, context: CollectionContext, outlet: LinkOutlet, onReady: suspend () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
) {
  var made by rememberSaveable { mutableStateOf<String?>(null) }
  var options by rememberSaveable(stateSaver = optionsSaver) { mutableStateOf(LinkOptions()) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<AppError?>(null) }
  val scope = rememberCoroutineScope()
  val messages = remember { SnackbarHostState() }
  val haptics = LocalHaptics.current
  val copied = tr(S.shared_link_clipboard_copied_massage)
  val unknown = tr(S.shared_link_error_server_url_fetch)
  val access = linkAccess(context)
  // The page is here before the server has answered, and goes when nobody may make links.
  if (access == CollectionAccess.Hidden) LaunchedEffect(Unit) { onBack() }
  val address = made
  val copy = { text: String ->
    outlet.copy(text)
    scope.launch {
      messages.currentSnackbarData?.dismiss()
      messages.showSnackbar(copied)
    }
    Unit
  }
  SharingPage(tr(S.create_link_to_share), onBack, modifier, close = true, messages = messages) {
    if (address != null) {
      ReadyLink(address, { copy(address) }, { outlet.share(address) }, onBack)
      return@SharingPage
    }
    if (draft == null) {
      SkeletonRows(56.dp)
      return@SharingPage
    }
    val warning = LinkWarning.of(draft, links.knowsSpaces)
    val online = access == CollectionAccess.Allowed
    FormColumn {
      Text(tr(if (draft.album != null) S.album_with_link_access else S.create_link_to_share_description), style = MaterialTheme.typography.titleMedium)
      when (warning) {
        LinkWarning.Contributed -> Disclosure(tr(S.shared_link_includes_contributed_assets, "count" to draft.contributed))
        LinkWarning.ContributedToAlbum -> Disclosure(tr(S.shared_link_album_includes_contributed_assets))
        LinkWarning.OthersLeftOut -> Notice(tr(S.shared_link_excludes_other_owners, "count" to draft.contributed), Modifier.testTag("left-out"))
        LinkWarning.NothingOwned -> Notice(tr(S.shared_link_nothing_owned_to_share), Modifier.testTag("nothing-owned"))
        null -> Unit
      }
      LinkForm(options, !busy && warning != LinkWarning.NothingOwned, isSlugTaken(error)) {
        options = it
        error = null
      }
      Trouble(error, S.shared_link_create_error)
      if (!online) NeedsServer()
      MainButton(tr(S.create_link), {
        busy = true
        error = null
        scope.launch {
          val result = links.create(draft.copy(options = options.trimmed())).await()
          val link = result.link
          if (link != null) {
            onReady()
            made = outlet.addressOf(link)
            made?.let(copy) ?: messages.showSnackbar(unknown)
          }
          error = result.error
          haptics.play(if (link != null) Haptic.Confirm else Haptic.Reject)
          busy = false
        }
      }, Modifier.testTag("create"), online && warning != LinkWarning.NothingOwned, busy)
    }
  }
}

/** A slug with blanks around it is another one. */
private fun LinkOptions.trimmed() = copy(description = description.trim(), slug = slug.trim())

@Composable
private fun ReadyLink(address: String, onCopy: () -> Unit, onShare: () -> Unit, onDone: () -> Unit) {
  Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = bottomRoom()), Alignment.Center) {
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().testTag("ready"), Arrangement.spacedBy(20.dp), Alignment.CenterHorizontally) {
      Icon(SharingIcons.Link, null, Modifier.size(88.dp), tint = MaterialTheme.colorScheme.primary)
      AddressCard(address, onCopy, onShare)
      MainButton(tr(S.done), onDone, Modifier.testTag("done"))
    }
  }
}

/** What becomes public on somebody else's behalf: not a detail. */
@Composable
private fun Disclosure(text: String) {
  Surface(
    Modifier.fillMaxWidth().testTag("contributed").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, MaterialTheme.shapes.large,
    MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer,
  ) { Text(text, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun Trouble(error: AppError?, failed: StringKey) {
  if (error != null && !isSlugTaken(error)) Problem(if (error.isServerAway) tr(S.sharing_needs_server) else tr(failed))
}

@Composable
private fun NeedsServer() = Notice(tr(S.sharing_changes_need_server), Modifier.testTag("needs-server"), warning = false)

/** One that has been deleted says so. */
@Composable
fun EditLinkScreen(
  id: RemoteId, links: SharedLinks, context: CollectionContext, outlet: LinkOutlet, onBack: () -> Unit, modifier: Modifier = Modifier,
) {
  val state by links.all.state.collectAsStateWithLifecycle()
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val copied = tr(S.shared_link_clipboard_copied_massage)
  // It goes from the list as it is deleted here, and this page with it.
  var leaving by remember { mutableStateOf(false) }
  SharingPage(tr(S.edit_link), onBack, modifier, close = true, messages = messages) {
    when (val content = state.content()) {
      Content.Loading -> SkeletonRows(56.dp)
      is Content.Missing -> MissingNote(content.error, S.shared_links_load_failed, { scope.launch { links.all.refresh() } })
      is Content.Shown -> {
        val link = content.value.firstOrNull { it.id == id }
        if (link != null) {
          EditLink(link, links, context, outlet, scope, onBack, { leaving = true }) {
            scope.launch {
              messages.currentSnackbarData?.dismiss()
              messages.showSnackbar(copied)
            }
          }
        } else if (!leaving) {
          Note(SharingIcons.Link, tr(S.shared_link_gone), null, "gone")
        }
      }
    }
  }
}

@Composable
private fun EditLink(
  link: SharedLink, links: SharedLinks, context: CollectionContext, outlet: LinkOutlet, scope: CoroutineScope, onBack: () -> Unit, onDeleting: () -> Unit, onCopied: () -> Unit,
) {
  // What was there when the page was opened, to send what is different from it.
  val from by rememberSaveable(stateSaver = optionsSaver) { mutableStateOf(link.options) }
  var options by rememberSaveable(stateSaver = optionsSaver) { mutableStateOf(link.options) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<AppError?>(null) }
  var failed by remember { mutableStateOf(S.errors_failed_to_edit_shared_link) }
  var asking by rememberSaveable { mutableStateOf(false) }
  val haptics = LocalHaptics.current
  val online = linkAccess(context) == CollectionAccess.Allowed
  // Of the page: this form goes with its link.
  fun run(failure: StringKey, work: suspend () -> LinkResult) {
    busy = true
    error = null
    scope.launch {
      val result = work()
      error = result.error
      failed = failure
      busy = false
      haptics.play(if (result.isSuccess) Haptic.Confirm else Haptic.Reject)
      if (result.isSuccess) onBack()
    }
  }
  FormColumn {
    Column {
      Text(titleOf(link), Modifier.semantics { heading() }, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge)
      val photos = link.photos
      if (link.isOfAlbum) Text(tr(S.public_album), color = MaterialTheme.colorScheme.onSurfaceVariant)
      else if (photos != null) Text(tr(S.items_count, "count" to photos), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    outlet.addressOf(link)?.let { address ->
      AddressCard(address, {
        outlet.copy(address)
        onCopied()
      }, { outlet.share(address) })
    }
    HorizontalDivider()
    if (!online) NeedsServer()
    LinkForm(options, !busy && online, isSlugTaken(error)) {
      options = it
      error = null
    }
    Trouble(error, failed)
    MainButton(
      tr(S.shared_link_edit_submit_button), { run(S.errors_failed_to_edit_shared_link) { links.edit(link.copy(options = from), options.trimmed()).await() } },
      Modifier.testTag("save"), online, busy,
    )
    OutlinedButton(
      { asking = true }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("delete"), online && !busy,
      colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
    ) {
      Icon(SharingIcons.Delete, null, Modifier.padding(end = 8.dp))
      Text(tr(S.delete))
    }
  }
  if (asking) DeleteLink({ asking = false }) {
    asking = false
    run(S.errors_unable_to_delete_shared_link) {
      onDeleting()
      links.delete(link.id).await()
    }
  }
}
