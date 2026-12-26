package de.opennoodle.gallery.feature.backup

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.backup.BackupGroup
import de.opennoodle.gallery.core.backup.BackupPhoto
import de.opennoodle.gallery.core.backup.BackupPhotos
import de.opennoodle.gallery.core.backup.PhotoReason
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.flow.first

interface PhotoActions {
  suspend fun load(after: BackupCursor?): BackupPhotos
  fun retry(photos: List<BackupPhoto>)
  fun leaveOut(photo: BackupPhoto)

  /** Of [BackupGroup.Shared]: the user wants a copy of their own all the same. */
  fun upload(photo: BackupPhoto)

  /** Of the server's trash. */
  fun restore(photo: BackupPhoto)
  fun back()
}

/** [version] changes whenever the list may have. [now] and [away] as in [Situation]. [busy] are those something is being done about. */
data class PhotosState(
  val group: BackupGroup, val version: Any?, val albums: List<DeviceAlbum>, val now: Long, val away: Boolean, val lead: String? = null, val busy: Set<Any> = emptySet(),
)

/** Pages of a list, read as they are scrolled to. What is shown stays while it is read anew. */
@Stable
internal class PhotoPages(private val load: suspend (BackupCursor?) -> BackupPhotos) {
  /** Null until the first page is there. */
  var photos by mutableStateOf<List<BackupPhoto>?>(null)
    private set
  var ended by mutableStateOf(false)
    private set
  private var next: BackupCursor? = null

  /** As much as there was. */
  suspend fun reload() {
    val wanted = photos?.size ?: 0
    val found = ArrayList<BackupPhoto>()
    var cursor: BackupCursor? = null
    do {
      val page = load(cursor)
      found += page.photos
      cursor = page.next
    } while (cursor != null && found.size < maxOf(wanted, FIRST))
    photos = found
    next = cursor
    ended = cursor == null
  }

  /** Until something came: a page may be short. */
  suspend fun more() {
    while (next != null) {
      val page = load(next)
      next = page.next
      ended = next == null
      photos = photos.orEmpty() + page.photos
      if (page.photos.isNotEmpty()) return
    }
  }

  private companion object {
    const val FIRST = 30
  }
}

internal val BackupGroup.title: StringKey
  get() = when (this) {
    BackupGroup.Failed -> S.backup_group_failed
    BackupGroup.NeedsAttention -> S.backup_group_attention
    BackupGroup.Waiting -> S.backup_group_waiting
    BackupGroup.Confirming -> S.backup_group_confirming
    BackupGroup.KeptAsDuplicate -> S.backup_group_kept
    BackupGroup.InServerTrash -> S.backup_group_trash
    BackupGroup.NotSupported -> S.backup_group_unsupported
    BackupGroup.LeftOut -> S.backup_group_left_out
    BackupGroup.KeptOff -> S.backup_group_kept_off
    BackupGroup.Shared -> S.backup_group_shared
  }

private val BackupGroup.lead: StringKey?
  get() = when (this) {
    BackupGroup.Failed -> S.backup_lead_failed
    BackupGroup.NeedsAttention -> S.backup_lead_attention
    BackupGroup.Waiting -> null
    BackupGroup.Confirming -> S.backup_detail_confirming
    BackupGroup.KeptAsDuplicate -> S.backup_lead_kept
    BackupGroup.InServerTrash -> S.backup_lead_trash
    BackupGroup.NotSupported -> S.backup_lead_unsupported
    BackupGroup.LeftOut -> S.backup_lead_left_out
    BackupGroup.KeptOff -> S.backup_lead_kept_off
    BackupGroup.Shared -> S.backup_lead_shared
  }

@Composable
fun PhotosScreen(state: PhotosState, actions: PhotoActions, modifier: Modifier = Modifier) {
  val pages = remember(state.group, actions) { PhotoPages(actions::load) }
  LaunchedEffect(pages, state.version) { pages.reload() }
  PhotoListPage(tr(state.group.title), state, pages, actions, modifier)
}

@Composable
internal fun PhotoListPage(title: String, state: PhotosState, pages: PhotoPages, actions: PhotoActions, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  val list = rememberLazyListState()
  val photos = pages.photos
  val near by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 } }
  LaunchedEffect(pages) {
    while (true) {
      snapshotFlow { !pages.ended && near >= (pages.photos?.size ?: Int.MAX_VALUE) - 10 }.first { it }
      pages.more()
    }
  }
  LargePage(title, actions::back, modifier) {
    LazyColumn(
      Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).testTag("photos"), list,
      PaddingValues(14.dp, largePageTop(), 14.dp, largePageBottom()), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      item(key = "lead") { Lead(state, photos, actions) }
      if (photos == null) item(key = "loading") {
        LoadingSpinner(Modifier.padding(vertical = 40.dp))
      }
      if (photos?.isEmpty() == true && pages.ended) item(key = "empty") {
        EmptyState(StatusIcons.CloudDone, tr(S.backup_nothing_left), null, Modifier.testTag("nothing-left"))
      }
      items(photos.orEmpty(), key = { "${it.item.row.high}/${it.item.row.low}" }) { photo ->
        val place = Modifier.animateItem(policy.fade(), policy.movement(Spring.Gentle), policy.fade(Duration.Base)).widthIn(max = 640.dp).fillMaxWidth()
        val busy = photo.item.row in state.busy
        when (state.group) {
          BackupGroup.Failed -> FailedRow(photo, state, busy, place, actions)
          BackupGroup.NeedsAttention -> AttentionCard(photo, state, busy, place, actions)
          else -> PhotoRow(photo, state, place, busy, actions)
        }
      }
    }
  }
}

@Composable
private fun Lead(state: PhotosState, photos: List<BackupPhoto>?, actions: PhotoActions) {
  val text = state.lead ?: state.group.lead?.let { tr(it) }
  val canTryAll = state.group == BackupGroup.Failed && (photos?.size ?: 0) > 1
  FlowRow(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 12.dp), Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
    if (text != null) Text(text, Modifier.widthIn(max = 460.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
    if (canTryAll) QuietButton(tr(S.backup_try_all), "try-all", enabled = !state.away) { actions.retry(photos.orEmpty()) }
  }
  if (state.away && state.group in setOf(BackupGroup.InServerTrash, BackupGroup.NeedsAttention)) {
    Notice(tr(S.backup_verify_offline), Modifier.widthIn(max = 640.dp).padding(bottom = 10.dp).testTag("offline"))
  }
}

@Composable
private fun facts(photo: BackupPhoto, state: PhotosState): String {
  val album = state.albums.firstOrNull { it.id == photo.item.album }?.title()
  return listOfNotNull(album, rememberMoments().dayAndTime(photo.item.createdAt)).joinToString(", ")
}

private val BackupPhoto.picture get() = Picture(item.device, item.type == DeviceFileType.Video)

/** Why it waits, in a few words. */
@Composable
internal fun short(reason: PhotoReason): String = when (reason) {
  PhotoReason.Next -> tr(S.backup_why_next)
  PhotoReason.Hashing -> tr(S.backup_why_preparing)
  PhotoReason.Unreadable -> tr(S.backup_why_unreadable)
  is PhotoReason.Changed -> tr(S.backup_why_changed)
  is PhotoReason.TooLarge -> tr(S.backup_why_large)
  PhotoReason.NoRoom -> tr(S.backup_why_room)
  is PhotoReason.Rejected -> tr(S.backup_why_rejected)
  is PhotoReason.Failed -> tr(S.backup_why_failed)
}

/** What it means, and what can be done. The server's own words where it gave any. */
@Composable
private fun long(reason: PhotoReason): String = when (reason) {
  PhotoReason.Next, PhotoReason.Hashing -> ""
  PhotoReason.Unreadable -> tr(S.backup_why_unreadable_text)
  is PhotoReason.Changed -> tr(S.backup_why_changed_text)
  is PhotoReason.TooLarge -> tr(S.backup_why_large_text)
  PhotoReason.NoRoom -> tr(S.backup_detail_quota)
  is PhotoReason.Rejected -> reason.message?.let { tr(S.backup_why_rejected_message, "message" to it) } ?: tr(S.backup_why_rejected_text)
  is PhotoReason.Failed -> tr(S.backup_why_failed_text)
}

@Composable
private fun PhotoRow(photo: BackupPhoto, state: PhotosState, modifier: Modifier, busy: Boolean, actions: PhotoActions) {
  val colors = MaterialTheme.colorScheme
  val asked = state.group == BackupGroup.Shared && (busy || photo.reason != null)
  Row(modifier.padding(vertical = 6.dp).testTag("photo:${photo.item.name}"), verticalAlignment = Alignment.CenterVertically) {
    Row(Modifier.weight(1f).semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
      Thumb(photo.picture, Modifier.size(64.dp).clip(MaterialTheme.shapes.medium))
      Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
        Text(photo.item.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        Text(facts(photo, state), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (asked) {
          for (text in if (state.away) listOf(S.backup_say_away, S.backup_detail_away) else listOf(S.backup_why_next)) Text(tr(text), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        photo.reason?.takeIf { !asked }?.let { Text(short(it), color = if (it == PhotoReason.Next || it == PhotoReason.Hashing) colors.onSurfaceVariant else colors.error, style = MaterialTheme.typography.bodyMedium) }
        if (state.group == BackupGroup.Waiting) Checksum(photo)
      }
    }
    when (state.group) {
      BackupGroup.InServerTrash -> if (photo.remote != null) QuietButton(tr(S.restore), "restore:${photo.item.name}", enabled = !state.away && !busy) { actions.restore(photo) }
      BackupGroup.LeftOut -> QuietButton(tr(S.backup_after_all), "take-back:${photo.item.name}") { actions.retry(listOf(photo)) }
      BackupGroup.KeptOff -> QuietButton(tr(S.backup_allow_again), "upload-again:${photo.item.name}") { actions.retry(listOf(photo)) }
      BackupGroup.Shared -> QuietButton(tr(S.backup_after_all), "upload:${photo.item.name}", enabled = !asked) { actions.upload(photo) }
      else -> Unit
    }
  }
}

/** For whoever compares with the server. */
@Composable
private fun Checksum(photo: BackupPhoto) {
  val sha1 = remember(photo) { photo.item.sha1?.joinToString("") { "%02x".format(it) } } ?: return
  Text(
    "SHA-1 $sha1", color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
  )
}

@Composable
private fun FailedRow(photo: BackupPhoto, state: PhotosState, busy: Boolean, modifier: Modifier, actions: PhotoActions) {
  val colors = MaterialTheme.colorScheme
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val reason = photo.reason ?: return
  Row(modifier.padding(bottom = 10.dp).clip(MaterialTheme.shapes.large).background(colors.surfaceContainerHigh).padding(14.dp).testTag("photo:${photo.item.name}")) {
    Thumb(photo.picture, Modifier.size(72.dp).clip(MaterialTheme.shapes.medium))
    Column(Modifier.weight(1f).padding(start = 16.dp)) {
      Column(Modifier.semantics(mergeDescendants = true) { }) {
        AnimatedContent(busy, transitionSpec = { fadeIn(policy.fade()) togetherWith fadeOut(policy.fade(Duration.Instant)) }, label = "why") { trying ->
          Text(
            if (trying) tr(S.backup_trying) else short(reason), color = if (trying) colors.onSurface else colors.error,
            style = MaterialTheme.typography.titleMedium,
          )
        }
        Text(long(reason), Modifier.padding(top = 3.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Text(photo.item.name, Modifier.padding(top = 3.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        Text(facts(photo, state), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
      }
      FlowRow(Modifier.align(Alignment.End), Arrangement.spacedBy(4.dp)) {
        QuietButton(tr(S.backup_leave_out), "leave-out:${photo.item.name}", enabled = !busy) {
          haptics.play(Haptic.Tick)
          actions.leaveOut(photo)
        }
        QuietButton(tr(S.backup_try_again), "retry:${photo.item.name}", enabled = !busy && !state.away) { actions.retry(listOf(photo)) }
      }
    }
  }
}

/** The server kept another copy, and that one is in the trash. Both stay until the user says. */
@Composable
private fun AttentionCard(photo: BackupPhoto, state: PhotosState, busy: Boolean, modifier: Modifier, actions: PhotoActions) {
  Group(modifier.padding(bottom = 10.dp).testTag("photo:${photo.item.name}")) {
    Row(Modifier.padding(16.dp).semantics(mergeDescendants = true) { }, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
      Thumb(photo.picture, Modifier.size(88.dp).clip(MaterialTheme.shapes.medium))
      Column(Modifier.weight(1f)) {
        Text(tr(S.backup_attention_text), style = MaterialTheme.typography.bodyLarge)
        Text(facts(photo, state), Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
      }
    }
    if (photo.remote != null) Box(Modifier.align(Alignment.End).padding(end = 8.dp, bottom = 8.dp)) {
      QuietButton(tr(S.backup_restore_copy), "restore:${photo.item.name}", enabled = !state.away && !busy) { actions.restore(photo) }
    }
  }
}
