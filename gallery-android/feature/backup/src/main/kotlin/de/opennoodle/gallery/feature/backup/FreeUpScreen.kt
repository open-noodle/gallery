package de.opennoodle.gallery.feature.backup

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.FreeUpKeep
import de.opennoodle.gallery.core.api.FreeUpPhoto
import de.opennoodle.gallery.core.api.FreeUpScan
import de.opennoodle.gallery.core.api.FreeUpSettings
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.DangerButton
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

// Free up space (slice 33): one page, as the iOS app has it. Choices first (the cutoff, then what stays), then the scan and its result,
// a preview of every photo that would go, and the removal, which Android asks about 2,000 at a time.

/** [albums]: this phone's albums, null while unknown. [away]: the server cannot be asked again now, so nothing can go. */
data class FreeUpPageState(val settings: FreeUpSettings, val preset: Int?, val stage: FreeUpStage, val albums: List<DeviceAlbum>?, val away: Boolean)

interface FreeUpActions {
  fun keep(days: Int)
  fun pick(date: Long)
  fun keepFavorites(on: Boolean)
  fun keepType(type: FreeUpKeep)
  fun toggleAlbum(album: DeviceAlbum)
  fun scan()
  fun remove()
  fun again()
  fun preview()
  fun back()
}

@Composable
fun FreeUpScreen(state: FreeUpPageState, actions: FreeUpActions, modifier: Modifier = Modifier) {
  var picking by rememberSaveable { mutableStateOf(false) }
  var albums by rememberSaveable { mutableStateOf(false) }
  var asking by rememberSaveable { mutableStateOf(false) }
  val busy = state.stage is FreeUpStage.Scanning || state.stage is FreeUpStage.Removing
  LargePage(tr(S.free_up_space_title), actions::back, modifier) {
    Column(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .padding(start = 14.dp, end = 14.dp, top = largePageTop(), bottom = largePageBottom()).testTag("free-up"),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
        Text(tr(S.free_up_space_description), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        GroupHeading(tr(S.cutoff_date_description))
        Group(Modifier.selectableGroup()) {
          for (days in FreeUpModel.PRESETS) {
            ActionRow(null, presetLabel(days), "preset:$days", selected = state.preset == days, enabled = !busy) { actions.keep(days) }
          }
          val custom = state.settings.cutoffDays?.takeIf { state.preset == null }
          ActionRow(null, tr(S.custom_date), "custom-date", sub = custom?.let { cutoffDay(it) }, selected = custom != null, enabled = !busy) { picking = true }
        }
        GroupHeading(tr(S.keep_on_device))
        Text(tr(S.keep_description), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Group {
          SwitchRow(null, tr(S.keep_favorites), null, state.settings.keepFavorites, "keep-favorites", enabled = !busy, onChange = actions::keepFavorites)
          ActionRow(
            null, tr(S.keep_albums), "keep-albums", enabled = !busy && state.albums != null,
            sub = state.settings.keptAlbums.size.takeIf { it > 0 }?.let { tr(S.keep_albums_count, "count" to it) },
          ) { albums = true }
        }
        GroupHeading(tr(S.always_keep))
        Group(Modifier.selectableGroup()) {
          for ((type, label) in listOf(FreeUpKeep.None to tr(S.none), FreeUpKeep.Photos to tr(S.photos), FreeUpKeep.Videos to tr(S.videos))) {
            ActionRow(null, label, "keep:$type", selected = state.settings.keep == type, enabled = !busy) { actions.keepType(type) }
          }
        }
        when (state.settings.keep) {
          FreeUpKeep.Photos -> Hint(tr(S.always_keep_photos_hint))
          FreeUpKeep.Videos -> Hint(tr(S.always_keep_videos_hint))
          FreeUpKeep.None -> Unit
        }
        Result(state, actions) { asking = true }
      }
    }
  }
  if (picking) CutoffPicker(onPick = { picking = false; actions.pick(it) }, onClose = { picking = false })
  if (albums) AlbumsSheet(state, actions) { albums = false }
  val found = (state.stage as? FreeUpStage.Found)?.scan
  if (asking && found != null) {
    Confirm(
      tr(S.cleanup_confirm_prompt_title), tr(S.actions_delete_device_text, "count" to found.photos.size), tr(S.delete),
      onConfirm = { asking = false; actions.remove() }, onDismiss = { asking = false }, danger = true,
    )
  }
}

@Composable
private fun Hint(text: String) = Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

/** The day a custom cutoff falls on, as the phone writes dates: a count of days back read "0 days" for today. */
@Composable
private fun cutoffDay(daysBack: Int): String {
  val locale = LocalConfiguration.current.locales[0]
  return remember(daysBack, locale) {
    DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(LocalDate.now().minusDays(daysBack.toLong()))
  }
}

@Composable
private fun presetLabel(days: Int): String =
  if (days >= 365 && days % 365 == 0) "${days / 365} ${tr(S.cutoff_year, "count" to days / 365)}" else "$days ${tr(S.cutoff_day, "count" to days)}"

@Composable
private fun size(bytes: Long) = Formatter.formatShortFileSize(LocalContext.current, bytes)

@Composable
private fun Result(state: FreeUpPageState, actions: FreeUpActions, onRemove: () -> Unit) {
  Column(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(10.dp)) {
    when (val stage = state.stage) {
      FreeUpStage.Choosing -> {
        if (state.settings.cutoffDays == null) Hint(tr(S.select_cutoff_date))
        MainButton(tr(S.scan), actions::scan, Modifier.testTag("free-up-scan"), enabled = state.settings.cutoffDays != null)
      }
      FreeUpStage.Scanning -> LoadingSpinner(Modifier.padding(vertical = 16.dp).testTag("free-up-scanning"))
      is FreeUpStage.Found -> {
        val scan = stage.scan
        if (scan == null) Hint(tr(S.backup_say_checking)) else Found(scan, state.away, actions, onRemove)
      }
      is FreeUpStage.Removing -> {
        LinearProgressIndicator({ stage.handled / stage.total.coerceAtLeast(1).toFloat() }, Modifier.fillMaxWidth().testTag("free-up-removing"))
        Hint(tr(S.free_up_space_removing, "done" to stage.handled, "total" to stage.total))
      }
      is FreeUpStage.Done -> {
        val outcome = stage.outcome
        Column(Modifier.testTag("free-up-done"), Arrangement.spacedBy(6.dp)) {
          if (outcome.deleted > 0) {
            Text(tr(S.free_up_space_done, "count" to outcome.deleted, "size" to size(outcome.bytes)), style = MaterialTheme.typography.titleMedium)
          }
          if (outcome.kept > 0 || outcome.deleted == 0) Hint(tr(S.actions_device_kept, "count" to maxOf(outcome.kept, 1)))
          if (stage.notOnServer > 0) Hint(tr(S.free_up_space_not_backed_up, "count" to stage.notOnServer))
          if (outcome.deleted > 0) Hint(tr(S.cleanup_trash_hint))
        }
        SecondButton(tr(S.scan), actions::scan, Modifier.testTag("free-up-again"))
      }
    }
  }
}

@Composable
private fun Found(scan: FreeUpScan, away: Boolean, actions: FreeUpActions, onRemove: () -> Unit) {
  Column(Modifier.testTag("free-up-found"), Arrangement.spacedBy(8.dp)) {
    if (scan.photos.isEmpty()) {
      Hint(tr(S.free_up_space_nothing))
    } else {
      Text(tr(S.free_up_space_found, "count" to scan.photos.size, "size" to size(scan.bytes)), style = MaterialTheme.typography.titleMedium)
      Row(Modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = actions::preview), Arrangement.spacedBy(6.dp)) {
        for (photo in scan.photos.take(4)) Thumb(Picture(photo.device, photo.isVideo), Modifier.size(64.dp).clip(MaterialTheme.shapes.small))
      }
    }
    if (scan.notOnServer > 0) Hint(tr(S.free_up_space_not_backed_up, "count" to scan.notOnServer))
  }
  if (scan.photos.isNotEmpty()) {
    if (away) Notice(tr(S.backup_verify_offline), Modifier.testTag("offline"))
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
      SecondButton(tr(S.preview), actions::preview, Modifier.testTag("free-up-preview"))
      QuietButton(tr(S.rescan), "free-up-rescan", onClick = actions::scan)
    }
    DangerButton(tr(S.control_bottom_app_bar_delete_from_local), onRemove, Modifier.testTag("free-up-remove"), enabled = !away)
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumsSheet(state: FreeUpPageState, actions: FreeUpActions, onClose: () -> Unit) {
  Sheet(tr(S.keep_albums), onClose) {
    val albums = state.albums.orEmpty().sortedBy { it.name?.lowercase() ?: "" }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp).testTag("keep-albums-list")) {
      items(albums, key = { "${it.id.volume}/${it.id.bucketId}" }) { album ->
        val kept = album.id in state.settings.keptAlbums
        Row(
          Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(role = Role.Checkbox) { actions.toggleAlbum(album) }.padding(vertical = 6.dp)
            .testTag("keep-album:${album.name}"),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Thumb(album.newest?.let { Picture(it, album.newestIsVideo) }, Modifier.size(48.dp).clip(MaterialTheme.shapes.small))
          Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(album.name ?: tr(S.unknown), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${album.count}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
          }
          Checkbox(kept, null)
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CutoffPicker(onPick: (Long) -> Unit, onClose: () -> Unit) {
  val today = System.currentTimeMillis()
  val state = rememberDatePickerState(
    selectableDates = object : SelectableDates {
      override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today
    },
  )
  DatePickerDialog(
    onClose,
    confirmButton = { QuietButton(tr(S.done), "pick", enabled = state.selectedDateMillis != null) { state.selectedDateMillis?.let(onPick) } },
    dismissButton = { QuietButton(tr(S.cancel), "cancel", onClick = onClose) },
  ) { DatePicker(state, Modifier.testTag("cutoff")) }
}

/** Every photo that would go, read-only, newest first (`cleanup_preview.page.dart`). */
@Composable
fun FreeUpPreviewScreen(photos: List<FreeUpPhoto>?, onBack: () -> Unit, modifier: Modifier = Modifier) {
  LargePage(tr(S.free_up_space_preview_title, "count" to (photos?.size ?: 0)), onBack, modifier) {
    when {
      photos == null -> LoadingSpinner(Modifier.align(Alignment.Center))
      photos.isEmpty() -> EmptyState(StatusIcons.CloudDone, tr(S.free_up_space_nothing), null, Modifier.align(Alignment.Center))
      else -> LazyVerticalGrid(
        GridCells.Adaptive(96.dp),
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).testTag("free-up-preview-grid"),
        contentPadding = PaddingValues(2.dp, largePageTop(), 2.dp, largePageBottom()),
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        items(photos, key = { "${it.device.volume}/${it.device.storeVersion}/${it.device.id}" }) { photo ->
          Thumb(Picture(photo.device, photo.isVideo), Modifier.aspectRatio(1f).testTag("preview:${photo.name}"))
        }
      }
    }
  }
}
