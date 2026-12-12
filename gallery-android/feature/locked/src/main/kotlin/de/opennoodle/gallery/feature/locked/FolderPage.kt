package de.opennoodle.gallery.feature.locked

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.ActionVerb
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Draws the folder's photos. The app hands one in: until the grid is there [PlainLockedGrid]. [snapshot] is never empty; [bottom] is left free. */
@Stable
fun interface LockedGrid {
  @Composable
  fun Photos(source: TimelineSource, snapshot: IndexSnapshot, selection: Selection, bottom: Dp)
}

/** Pictures that are kept nowhere. Null for one that cannot be had. */
fun interface LockedPictures {
  suspend fun photo(photo: AssetDetails, side: Int): ImageBitmap?
}

@Composable
internal fun FolderPage(photos: LockedPhotos, model: LockedModel, grid: LockedGrid, messages: SnackbarHostState, onBack: () -> Unit) {
  val state by photos.source.state.collectAsStateWithLifecycle()
  val selected by photos.selection.state.collectAsStateWithLifecycle()
  val offered by photos.offered.collectAsStateWithLifecycle()
  val busy by photos.busy.collectAsStateWithLifecycle()
  var deleting by rememberSaveable { mutableStateOf(false) }
  val selecting = !selected.isEmpty
  PhotoMessages(photos, messages)
  OnBack(BackLayer.Selection, selecting) { photos.selection.clear() }
  LockedPage(
    { if (selecting) photos.selection.clear() else onBack() }, messages, title = if (selecting) tr(S.selected_count, "count" to selected.size) else tr(S.locked_folder),
    actions = { if (!selecting) FolderMenu(model) },
  ) {
    when (val shown = state) {
      TimelineState.Loading -> LoadingSpinner()
      is TimelineState.Failed -> LockedNote(Icons.Warning, tr(S.failed_to_load_assets), null, "failed")
      is TimelineState.Ready ->
        if (shown.snapshot.size == 0) LockedNote(LockedIcons.Lock, tr(S.nothing_here_yet), tr(S.no_locked_photos_message), "empty")
        else grid.Photos(photos.source, shown.snapshot, photos.selection, if (selecting) 104.dp else 24.dp)
    }
    // The selection bar's Search (search spec 4.5): the locked folder has no scope, so the search is the Library's on the Photos tab
    // (4.7, table 3), which shows none of these photos. What was selected here is let go, as iOS's jump leaves it behind.
    val search = LocalSelectionSearch.current?.let { start -> { photos.selection.clear(); start() } }
    if (selecting) ActionBar(offered.orEmpty(), busy, Modifier.align(Alignment.BottomCenter), search) { action ->
      when (action) {
        AssetAction.Share -> photos.share()
        AssetAction.Download -> photos.download()
        AssetAction.Delete -> deleting = true
        AssetAction.Lock -> photos.unlock()
        else -> Unit
      }
    }
  }
  if (deleting && selecting) Confirm(
    tr(S.permanently_delete), tr(S.permanently_delete_assets_prompt, "count" to photos.deletable), tr(S.delete),
    { deleting = false; photos.delete() }, { deleting = false }, danger = true,
  ) else if (deleting) LaunchedEffect(Unit) { deleting = false }
}

@Composable
private fun ActionBar(offered: List<Pair<AssetAction, Eligibility>>, busy: Boolean, modifier: Modifier, onSearch: (() -> Unit)?, onAction: (AssetAction) -> Unit) {
  Surface(modifier.padding(12.dp).testTag("actions"), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 4.dp) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 6.dp).heightIn(min = 64.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
      for ((action, eligibility) in offered) {
        val (icon, label) = faceOf(eligibility) ?: continue
        ActionButton(
          icon, label, "action:$action", eligibility is Eligibility.Enabled && !busy, (eligibility as? Eligibility.Disabled)?.let { tr(S.offline) }, danger = action == AssetAction.Delete,
        ) { onAction(action) }
      }
      if (onSearch != null) ActionButton(Icons.Search, tr(S.search), "selection-search", enabled = true, why = null, onClick = onSearch)
    }
  }
}

@Composable
private fun faceOf(eligibility: Eligibility): Pair<ImageVector, String>? {
  val verb = when (eligibility) {
    is Eligibility.Enabled -> eligibility.verb
    is Eligibility.Disabled -> eligibility.verb
    Eligibility.Hidden -> return null
  }
  return when (verb) {
    ActionVerb.Share -> LockedIcons.Share to tr(S.share)
    ActionVerb.Download -> LockedIcons.Download to tr(S.download)
    ActionVerb.DeleteForever, ActionVerb.Trash -> LockedIcons.Delete to tr(S.delete)
    ActionVerb.Unlock -> LockedIcons.Unlock to tr(S.remove_from_locked_folder)
    else -> null
  }
}

@Composable
/** [danger]: it removes something, in red. */
private fun ActionButton(icon: ImageVector, label: String, tag: String, enabled: Boolean, why: String?, danger: Boolean = false, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val colors = MaterialTheme.colorScheme
  val color = (if (danger) colors.error else colors.onSurface).copy(alpha = if (enabled) 1f else .38f)
  val shape = MaterialTheme.shapes.medium
  Column(
    Modifier.widthIn(min = 72.dp, max = 220.dp).heightIn(min = 56.dp).testTag(tag).focusRing(source, shape).pressed(source, Press.Control)
      .clip(shape).combinedClickable(source, ripple(), enabled, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
    Arrangement.Center, Alignment.CenterHorizontally,
  ) {
    Icon(icon, null, Modifier.size(24.dp), tint = color)
    Text(label, color = color, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2)
    if (why != null) Text(why, color = color, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
  }
}

@Composable
private fun PhotoMessages(photos: LockedPhotos, host: SnackbarHostState) {
  val strings = LocalStrings.current
  val haptics = LocalHaptics.current
  LaunchedEffect(photos, strings) {
    photos.messages.collect { message ->
      val failed = message is PhotosMessage.Failed || message == PhotosMessage.ShareFailed || message == PhotosMessage.DownloadFailed
      haptics.play(if (failed) Haptic.Reject else Haptic.Confirm)
      when (message) {
        is PhotosMessage.Unlocked -> {
          val undo = message.undo
          val answer = host.showSnackbar(
            strings.get(S.remove_from_lock_folder_action_prompt, "count" to message.count), if (undo != null) strings.get(S.undo) else null, duration = SnackbarDuration.Long,
          )
          if (answer == SnackbarResult.ActionPerformed && undo != null) photos.undo(undo)
        }
        is PhotosMessage.Deleted -> host.showSnackbar(strings.get(S.assets_permanently_deleted_count, "count" to message.count))
        is PhotosMessage.Failed -> host.showSnackbar(strings.get(S.locked_folder_action_failed, "count" to message.count))
        PhotosMessage.ShareFailed -> host.showSnackbar(strings.get(S.errors_something_went_wrong))
        PhotosMessage.Downloaded -> host.showSnackbar(strings.get(S.download_complete))
        PhotosMessage.DownloadFailed -> host.showSnackbar(strings.get(S.download_failed))
      }
    }
  }
}

/** Photos in rows below their days. Null [onOpen]: there is no viewer, and a tap selects. */
class PlainLockedGrid(private val pictures: LockedPictures, private val onMissing: () -> Unit, private val onOpen: ((AssetDetails) -> Unit)? = null) : LockedGrid {
  @Composable
  override fun Photos(source: TimelineSource, snapshot: IndexSnapshot, selection: Selection, bottom: Dp) {
    val selected by selection.state.collectAsStateWithLifecycle()
    LazyVerticalGrid(
      GridCells.Adaptive(96.dp), Modifier.fillMaxSize().testTag("grid"), rememberLazyGridState(), PaddingValues(bottom = bottom),
      horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      for ((number, start) in snapshot.sectionStarts.withIndex()) {
        val end = snapshot.sectionStarts.getOrElse(number + 1) { snapshot.size }
        item("day:${snapshot.days[start]}", span = { GridItemSpan(maxLineSpan) }) {
          val all = selection.selected(snapshot, start until end) == de.opennoodle.gallery.core.api.Selected.All
          DayHeading(dayOf(snapshot.days[start]), all.takeIf { !selected.isEmpty }) { selection.toggle(snapshot, start until end) }
        }
        items(end - start, { i -> "${snapshot.keyHigh(start + i)}:${snapshot.keyLow(start + i)}" }) { i ->
          val position = start + i
          Tile(source, snapshot, position, selection, !selected.isEmpty, selected.version)
        }
      }
    }
  }

  @Composable
  private fun DayHeading(text: String, selected: Boolean?, onSelect: () -> Unit) {
    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(text, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
      if (selected != null) QuietButton(tr(if (selected) S.clear else S.select), "select-day", onClick = onSelect)
    }
  }

  @Composable
  private fun dayOf(day: Int): String {
    val locale = LocalStrings.current.locale.locale
    return remember(day, locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(LocalDate.ofEpochDay(day.toLong())) }
  }

  @OptIn(ExperimentalFoundationApi::class)
  @Composable
  private fun Tile(source: TimelineSource, snapshot: IndexSnapshot, position: Int, selection: Selection, selecting: Boolean, version: Long) {
    val row: RowKey = snapshot.key(position)
    val color = snapshot.colors[position]
    val haptics = LocalHaptics.current
    var side by remember { mutableStateOf(0) }
    val details by produceState<AssetDetails?>(null, source, row) { value = source.details(listOf(row)).firstOrNull() }
    val picture by produceState<ImageBitmap?>(null, details?.contentVersion, details?.ref, side > 0) {
      val photo = details
      if (photo != null && side > 0) value = pictures.photo(photo, side).also { if (it == null) onMissing() }
    }
    val isSelected = remember(version, row) { row in selection }
    val label = dayOf(snapshot.days[position])
    val interactions = remember { MutableInteractionSource() }
    val toggle = {
      haptics.play(if (isSelected) Haptic.ToggleOff else Haptic.ToggleOn)
      selection.toggle(snapshot, position)
    }
    Box(
      Modifier.aspectRatio(1f).focusRing(interactions, RectangleShape).background(if (color == 0) MaterialTheme.colorScheme.surfaceContainerHighest else Color(color)).testTag("tile")
        .onSizeChanged { side = maxOf(it.width, it.height) }
        .combinedClickable(
          interactions, ripple(), role = Role.Button, onLongClick = toggle, onLongClickLabel = tr(S.select),
          onClick = { details?.takeIf { !selecting }?.let { photo -> onOpen?.let { it(photo); Unit } } ?: toggle() },
        ).semantics {
          contentDescription = label
          if (selecting) selected = isSelected
        },
    ) {
      picture?.let { Image(it, null, Modifier.fillMaxSize().then(if (isSelected) Modifier.padding(8.dp) else Modifier), contentScale = ContentScale.Crop) }
      if (isSelected) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), Alignment.Center) {
        Icon(Icons.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimary)
      }
    }
  }
}
