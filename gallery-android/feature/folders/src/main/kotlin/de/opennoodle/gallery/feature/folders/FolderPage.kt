package de.opennoodle.gallery.feature.folders

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Folder
import de.opennoodle.gallery.core.api.FolderOrder
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.isServerAway
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.aboveDock
import de.opennoodle.gallery.ui.design.components.dockedListRoom
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import de.opennoodle.gallery.ui.timeline.GridListener
import de.opennoodle.gallery.ui.timeline.GridPictures
import de.opennoodle.gallery.ui.timeline.GridRoom
import de.opennoodle.gallery.ui.timeline.Timeline
import de.opennoodle.gallery.ui.timeline.TimelineOptions
import de.opennoodle.gallery.ui.timeline.rememberTimelineState
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The pictures of a folder's grid, made for its photos and closed by the page. The app makes them of its images. */
fun interface FolderPictures {
  fun grid(details: suspend (List<RowKey>) -> List<AssetDetails>): GridPictures
}

/**
 * Where a page leads. [openPhoto] is null while there is no viewer to open, and a tap on a photo then does nothing. There is
 * no selection here, as in the Flutter app.
 */
@Stable
class FolderActions(
  val openFolder: (path: String) -> Unit,
  /** To a folder above, which is on the stack already. Empty is all of them. */
  val toCrumb: (path: String) -> Unit,
  val openPhoto: ((RemoteId) -> Unit)? = null,
)

@Composable
fun FolderPage(model: FolderModel, pictures: FolderPictures, actions: FolderActions, onBack: () -> Unit, modifier: Modifier = Modifier, search: ListSearch? = null) {
  val state by model.state.collectAsStateWithLifecycle()
  val searched = search?.open?.collectAsStateWithLifecycle()?.value?.takeIf { it.list == SearchedList.Folder(model.path) }?.query?.text
  LaunchedEffect(model, searched) { model.search(searched) }
  FolderScreen(state, pictures, actions, model::toggleOrder, model::retry, onBack, modifier, isSearched = searched != null)
}

/** One folder: the folders in it, then its own photos (`folder.page.dart`). [isSearched]: the search's field is at the bottom. */
@Composable
fun FolderScreen(
  state: FolderState, pictures: FolderPictures, actions: FolderActions, onOrder: () -> Unit, onRetry: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
  isSearched: Boolean = false,
) {
  val room = dockedListRoom(isSearched)
  val content = state.content
  val folder = (content as? FolderContent.Shown)?.folder
  val photos = state.photos
  LargePage(folder?.takeIf { !it.isRoot }?.let { ServerText.line(it.name) } ?: tr(S.folders), onBack, modifier, actions = { OrderButton(state.order, onOrder) }) {
    Column(Modifier.padding(top = largePageTop()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
      folder?.let { counts(state.folders.size, photos) }?.let { line ->
        Text(
          line, Modifier.padding(start = 24.dp, end = 24.dp, bottom = 4.dp).testTag("counts"), color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.bodyMedium, maxLines = 2,
        )
      }
      if (folder != null && !folder.isRoot) Crumbs(folder, actions.toCrumb)
      staleSince(content, photos)?.let { Stale(it) }
      Box(Modifier.weight(1f).fillMaxWidth()) {
        when (content) {
          FolderContent.Loading -> LoadingSpinner()
          is FolderContent.Missing -> Missing(content.error, onRetry)
          FolderContent.Gone -> Note(FolderIcons.Folder, tr(S.folder_not_found), "gone")
          is FolderContent.Shown -> Contents(state.folders, photos, pictures, actions, onRetry, state, room)
        }
      }
    }
  }
}

@Composable
private fun Contents(
  folders: List<Folder>, photos: FolderPhotos, pictures: FolderPictures, actions: FolderActions, onRetry: () -> Unit, state: FolderState, room: Dp,
) {
  val shown = photos as? FolderPhotos.Shown
  val hasPhotos = shown != null && shown.snapshot.size > 0
  val isEmpty = folders.isEmpty() && (photos == FolderPhotos.None || shown != null && shown.snapshot.size == 0 && shown.notHere == 0)
  when {
    isEmpty && state.typed.isNotBlank() -> Box(Modifier.aboveDock(room)) { Note(Icons.Search, tr(S.no_results), "no-match") }
    isEmpty -> Note(FolderIcons.Folder, tr(S.empty_folder), "empty")
    hasPhotos -> Photos(shown, folders, pictures, actions, state, room)
    else -> {
      val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues().calculateBottomPadding()
      LazyColumn(Modifier.fillMaxSize().testTag("folders"), contentPadding = PaddingValues(bottom = bottom + 24.dp + room), horizontalAlignment = Alignment.CenterHorizontally) {
        items(folders, { it.path }, { "folder" }) { child -> FolderRow(child, actions.openFolder, Modifier.widthIn(max = MOST_WIDTH)) }
        item("photos", "photos") { PhotosLine(photos, onRetry, Modifier.widthIn(max = MOST_WIDTH)) }
      }
    }
  }
}

/** The grid of the timeline, without a selection, with the folders in it riding above the photos. */
@Composable
private fun Photos(photos: FolderPhotos.Shown, folders: List<Folder>, pictures: FolderPictures, actions: FolderActions, state: FolderState, room: Dp) {
  val timeline = rememberTimelineState()
  val current by rememberUpdatedState(photos)
  val grid = remember(pictures) { pictures.grid { rows -> current.source.details(rows) } }
  DisposableEffect(grid) { onDispose { grid.close() } }
  val scope = rememberCoroutineScope()
  val open by rememberUpdatedState(actions.openPhoto)
  val listener = remember(scope) {
    object : GridListener {
      override fun onOpen(position: Int) {
        val shown = current
        val to = open ?: return
        if (position >= shown.snapshot.size) return
        val row = shown.snapshot.key(position)
        scope.launch { shown.source.details(listOf(row)).firstOrNull()?.ref?.remote?.let(to) }
      }
    }
  }
  val bottom = if (room > 0.dp) WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding() + room else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  // The lane is a view of its own, which takes its direction from the window and not from the page.
  val direction = LocalLayoutDirection.current
  val lane: (@Composable () -> Unit)? = if (folders.isEmpty() && photos.notHere == 0) null else ({
    CompositionLocalProvider(LocalLayoutDirection provides direction) { Lane(folders, photos, actions) }
  })
  Timeline(
    timeline, photos.snapshot, grid, list = state.path to state.order, modifier = Modifier.fillMaxSize().testTag("grid"), room = GridRoom(bottomInset = bottom),
    options = TimelineOptions(isSelectable = false), listener = listener, lane = lane,
  )
}

@Composable
private fun Lane(folders: List<Folder>, photos: FolderPhotos.Shown, actions: FolderActions) {
  Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    for (child in folders) FolderRow(child, actions.openFolder, Modifier.widthIn(max = MOST_WIDTH))
    if (photos.notHere > 0) NotHere(photos.notHere, Modifier.widthIn(max = MOST_WIDTH))
  }
}

/** What there is of the photos where there is no grid. */
@Composable
private fun PhotosLine(photos: FolderPhotos, onRetry: () -> Unit, modifier: Modifier) {
  when (photos) {
    FolderPhotos.None -> Unit
    FolderPhotos.Loading -> Box(modifier.fillMaxWidth().height(96.dp).testTag("photos-loading")) { LoadingSpinner() }
    is FolderPhotos.Missing -> Column(
      modifier.fillMaxWidth().padding(24.dp).testTag("photos-missing"), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally,
    ) {
      Problem(tr(if (photos.error.isServerAway) S.folders_needs_server else S.failed_to_load_assets))
      SecondButton(tr(S.retry), onRetry, Modifier.testTag("retry-photos"), fill = false)
    }
    is FolderPhotos.Shown -> if (photos.notHere > 0) NotHere(photos.notHere, modifier)
  }
}

@Composable
private fun NotHere(count: Int, modifier: Modifier) {
  Text(
    tr(S.folders_not_here, "count" to count), modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).testTag("not-here"),
    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
  )
}

/** A folder in this one: a tap opens it. */
@Composable
private fun FolderRow(folder: Folder, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
  val source = remember { MutableInteractionSource() }
  val name = ServerText.line(folder.name)
  val inside = folder.children.size.takeIf { it > 0 }?.let { tr(S.folders_count, "count" to it) }
  Row(
    modifier.fillMaxWidth().testTag("folder:${folder.name}").focusRing(source, MaterialTheme.shapes.large).pressed(source, Press.Card)
      .clickable(source, ripple(), role = Role.Button) { onOpen(folder.path) }.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Box(Modifier.size(48.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.primaryContainer), Alignment.Center) {
      Icon(FolderIcons.Folder, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
    Column(Modifier.weight(1f)) {
      Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (inside != null) Text(inside, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Icon(Icons.Forward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** The way here from the top. Each folder above leads back to itself; this one is said, not offered. */
@Composable
private fun Crumbs(folder: Folder, onCrumb: (String) -> Unit) {
  val scroll = rememberScrollState()
  // The end of a long way is where one is.
  LaunchedEffect(folder.path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
  Row(
    Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 12.dp).testTag("crumbs"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Crumb(tr(S.folders), "crumb:", isHere = false) { onCrumb("") }
    for (crumb in folder.crumbs) {
      Icon(Icons.Forward, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Crumb(ServerText.line(crumb.name), "crumb:${crumb.path}", isHere = crumb.path == folder.path) { onCrumb(crumb.path) }
    }
  }
}

@Composable
private fun Crumb(text: String, tag: String, isHere: Boolean, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val color = if (isHere) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary
  Box(
    Modifier.testTag(tag).heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).then(
      if (isHere) Modifier
      else Modifier.focusRing(source, MaterialTheme.shapes.small).clickable(source, ripple(), role = Role.Button, onClick = onClick),
    ).padding(horizontal = 8.dp),
    Alignment.Center,
  ) { Text(text, color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
}

/** The order, said; a tap turns it. */
@Composable
private fun OrderButton(order: FolderOrder, onClick: () -> Unit) {
  val said = tr(S.sort_by_label, "label" to tr(if (order == FolderOrder.Ascending) S.folders_order_ascending else S.folders_order_descending))
  RoundButton(FolderIcons.Order, said, "order", onClick = onClick)
}

/** "3 folders · 12 photos": what is here, as far as it is known. */
@Composable
private fun counts(folders: Int, photos: FolderPhotos): String? {
  val parts = listOfNotNull(
    folders.takeIf { it > 0 }?.let { tr(S.folders_count, "count" to it) },
    (photos as? FolderPhotos.Shown)?.snapshot?.size?.takeIf { it > 0 }?.let { tr(S.backup_photos, "count" to it) },
  )
  return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** The oldest of what is shown as last read, or null when all of it is fresh. */
private fun staleSince(content: FolderContent, photos: FolderPhotos): Long? =
  listOfNotNull((content as? FolderContent.Shown)?.staleSince, (photos as? FolderPhotos.Shown)?.staleSince).minOrNull()

@Composable
private fun Stale(since: Long) {
  val locale = LocalStrings.current.locale.locale
  val date = remember(since, locale) {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).format(Instant.ofEpochMilli(since).atZone(ZoneId.systemDefault()))
  }
  Notice(tr(S.folders_offline_since, "date" to date), Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("stale"))
}

@Composable
private fun Missing(error: AppError, onRetry: () -> Unit) {
  if (error.isServerAway) Note(Icons.CloudOff, tr(S.folders_needs_server), "needs-server", onRetry)
  else Note(Icons.Warning, tr(S.failed_to_load_folder), "failed", onRetry)
}


/** Instead of the content: nothing here, or nothing to be had. Comes up once. */
@Composable
private fun Note(icon: ImageVector, title: String, tag: String, onRetry: (() -> Unit)? = null) {
  val policy = LocalMotionPolicy.current
  val shown = remember { Animatable(0f) }
  val risen = remember { Animatable(if (policy.reduced) 1f else 0f) }
  LaunchedEffect(Unit) { policy.fading { shown.animateTo(1f, policy.fade()) } }
  LaunchedEffect(Unit) { risen.animateTo(1f, policy.movement(Spring.Gentle)) }
  EmptyState(
    icon, title, null,
    Modifier.testTag(tag).graphicsLayer {
      alpha = shown.value
      translationY = (1 - risen.value) * 8.dp.toPx()
    }.semantics { liveRegion = LiveRegionMode.Polite },
    action = onRetry?.let { tr(S.retry) }, actionTag = "retry", onAction = onRetry ?: {},
  )
}

private val MOST_WIDTH = 840.dp
