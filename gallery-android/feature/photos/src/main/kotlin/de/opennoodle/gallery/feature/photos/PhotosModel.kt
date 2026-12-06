package de.opennoodle.gallery.feature.photos

import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.EmptyTimeline
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.PageTimeline
import de.opennoodle.gallery.core.api.PhotoGridSettings
import de.opennoodle.gallery.core.api.SavedSelection
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.SelectionFiles
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.emptyTimeline
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.timeline.overview.shownLibraryView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

/** What the Photos tab shows. */
sealed interface PhotosContent {
  /** Nothing is known yet. */
  data object Loading : PhotosContent

  data class Photos(val snapshot: IndexSnapshot) : PhotosContent

  /** [received]: entries of the first sync so far. */
  data class Empty(val why: EmptyTimeline, val received: Int = 0) : PhotosContent

  data object Failed : PhotosContent
}

/** [view] is what is shown: the user's choice, where it means anything ([canChooseView]). */
data class PhotosState(
  val content: PhotosContent = PhotosContent.Loading,
  val view: LibraryView = LibraryView.Both,
  val canChooseView: Boolean = false,
)

/** The Photos tab's photos: which of them, and what is said when there are none. Reads nothing while nobody collects [state]. */
@OptIn(ExperimentalCoroutinesApi::class)
class PhotosModel(
  scope: CoroutineScope,
  private val timelines: TimelinePort,
  private val settings: AppSettingsPort,
  /** Null when nobody is signed in. */
  status: Flow<SyncStatus?>,
  link: Flow<ServerLink?>,
  private val account: () -> AccountKey? = { null },
  private val selections: SelectionFiles? = null,
) {
  val grid: StateFlow<PhotoGridSettings> = settings.state.map { it.photoGrid }.stateIn(scope, SharingStarted.Eagerly, settings.state.value.photoGrid)

  private val hasSpace: Flow<Boolean?> = timelines.hasTimelineSpace.map<Boolean, Boolean?> { it }.onStart { emit(null) }

  private val view: Flow<LibraryView> =
    combine(settings.state.map { it.photoGrid.libraryView }, hasSpace) { chosen, has -> shownLibraryView(chosen, has) }.distinctUntilChanged()

  private val source = MutableStateFlow<PageTimeline?>(null)

  /** Shown in place of the photos, whichever library view is chosen meanwhile. */
  @Volatile private var instead: TimelineSource? = null

  /** Shows [other], a search of these photos, in their place in the grid; null shows them again. Its opener closes it. */
  fun show(other: TimelineSource?) {
    instead = other
    source.value?.show(other)
  }
  private val selected = MutableStateFlow<Selection?>(null)
  private val parent = scope
  private var saved: SavedSelection? = null

  /** What is selected of the photos that are shown. Null while none are read. */
  val selection: StateFlow<Selection?> = selected

  /** For a page that is left, and for a process that ends. */
  fun saveSelection(): SavedSelection? = selected.value?.save() ?: saved

  /** What an earlier process saved. Nothing happens when something is selected already, or the list is another one. */
  fun restoreSelection(from: SavedSelection) {
    if (saved == null && selected.value == null) saved = from
  }

  private val shown: Flow<Pair<LibraryView, TimelineState>> = view.flatMapLatest { now ->
    flow {
      val opened = timelines.open(TimelineScope.Main(now)) ?: return@flow emit(now to TimelineState.Loading)
      // The grid draws the page's photos, or a search of them in their place (slice 21b).
      val page = PageTimeline(opened, parent).also { it.show(instead) }
      source.value = page
      val job = SupervisorJob(parent.coroutineContext[Job])
      selected.value = Selection(CoroutineScope(parent.coroutineContext + job), opened, account(), selections, restored = saved)
      saved = null
      try {
        emitAll(page.state.map { now to it })
        awaitCancellation()
      } finally {
        source.compareAndSet(page, null)
        selected.value?.let { if (it.state.value.size > 0) saved = it.save() }
        selected.value = null
        job.cancel()
        page.close()
      }
    }
  }

  // Not its running count of lines, which would make a new state many times a second while there are photos to look at.
  val state: StateFlow<PhotosState> = combine(
    shown, hasSpace, status, link.map { it?.isAvailable == true }.distinctUntilChanged(),
  ) { (view, timeline), has, sync, reachable ->
    PhotosState(content(view, timeline, sync, reachable), view, has == true)
  }.distinctUntilChanged().stateIn(scope, SharingStarted.WhileSubscribed(KEPT_MS), PhotosState())

  private fun content(view: LibraryView, timeline: TimelineState, sync: SyncStatus?, reachable: Boolean): PhotosContent = when (timeline) {
    TimelineState.Loading -> PhotosContent.Loading
    is TimelineState.Failed -> PhotosContent.Failed
    is TimelineState.Ready ->
      if (timeline.snapshot.size > 0) PhotosContent.Photos(timeline.snapshot)
      else PhotosContent.Empty(emptyTimeline(TimelineScope.Main(view), sync, reachable), sync?.takeIf { it.isRunning }?.received ?: 0)
  }

  /** Of the timeline that is shown. */
  suspend fun details(rows: List<RowKey>): List<AssetDetails> = source.value?.details(rows).orEmpty()

  fun marks(rows: List<RowKey>): Flow<List<TileMarks>> = flow { emitAll(source.filterNotNull().first().marks(rows)) }

  /** Reads what could not be read. */
  fun retry() {
    source.value?.refresh()
  }

  fun choose(view: LibraryView) = change { it.copy(libraryView = view) }

  fun change(edit: (PhotoGridSettings) -> PhotoGridSettings) = settings.change { it.copy(photoGrid = edit(it.photoGrid)) }

  private companion object {
    /** A window that turns finds its photos as they were. */
    const val KEPT_MS = 5_000L
  }
}
