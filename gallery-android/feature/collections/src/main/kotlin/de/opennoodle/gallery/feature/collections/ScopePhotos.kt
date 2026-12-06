package de.opennoodle.gallery.feature.collections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.SavedSelection
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.SelectionFiles
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json

/** The photos of a page, as far as they are read. */
sealed interface PagePhotos {
  data object Loading : PagePhotos

  class Shown(val source: TimelineSource, val snapshot: IndexSnapshot) : PagePhotos

  data object Empty : PagePhotos

  /** The index cannot be read; what was shown is gone. */
  data object Failed : PagePhotos
}

/**
 * The photos a page's cover counts (iOS `shownCount`): its own once they are read; while they load, [listed], what the album or
 * the space said, its list's until its own read comes, so that the cover stands at once and where it will stay (owner, 2026-12-06).
 */
internal fun shownCount(photos: PagePhotos, listed: Int?): Int = when (photos) {
  is PagePhotos.Shown -> photos.snapshot.size
  PagePhotos.Loading -> listed ?: 0
  PagePhotos.Empty, PagePhotos.Failed -> 0
}

/**
 * The photos of one [TimelineScope] and what is selected of them, read while somebody collects [state]. [locked] are rows that stay
 * selected and cannot be taken out: those already in an album, in its photo picker.
 */
class ScopePhotos(
  private val parent: CoroutineScope,
  private val timelines: TimelinePort,
  val scope: TimelineScope,
  private val account: () -> AccountKey? = { null },
  private val files: SelectionFiles? = null,
  private val locked: suspend () -> Set<RowKey> = { emptySet() },
) {
  private val source = MutableStateFlow<TimelineSource?>(null)
  private val selected = MutableStateFlow<Selection?>(null)
  private var saved: SavedSelection? = null

  /** Null while nothing is read. */
  val selection: StateFlow<Selection?> = selected

  val state: StateFlow<PagePhotos> = flow {
    val opened = timelines.open(scope) ?: return@flow emit(PagePhotos.Failed)
    source.value = opened
    val job = SupervisorJob(parent.coroutineContext[Job])
    val fixed = locked()
    selected.value = Selection(CoroutineScope(parent.coroutineContext + job), opened, account(), files, fixed, restored = saved?.takeIf { it.scope == scope })
    saved = null
    try {
      emitAll(
        opened.state.map {
          when (it) {
            TimelineState.Loading -> PagePhotos.Loading
            is TimelineState.Failed -> PagePhotos.Failed
            is TimelineState.Ready -> if (it.snapshot.size == 0) PagePhotos.Empty else PagePhotos.Shown(opened, it.snapshot)
          }
        },
      )
      awaitCancellation()
    } finally {
      source.compareAndSet(opened, null)
      selected.value?.let { if (it.state.value.size > 0) saved = it.save() }
      selected.value = null
      job.cancel()
      opened.close()
    }
  }.stateIn(parent, SharingStarted.WhileSubscribed(KEPT_MS), PagePhotos.Loading)

  fun save(): SavedSelection? = selected.value?.save() ?: saved

  /** What an earlier process saved. */
  fun restore(from: SavedSelection) {
    if (saved == null && selected.value == null && from.scope == scope) saved = from
  }

  fun retry() {
    source.value?.refresh()
  }

  private companion object {
    const val KEPT_MS = 5_000L
  }
}

/** What is selected comes back with the page, after the process ended too. */
@Composable
internal fun KeepSelection(photos: ScopePhotos) {
  rememberSaveable(
    photos,
    saver = Saver<Unit, String>(
      save = { photos.save()?.let { Json.encodeToString(it) } ?: "" },
      restore = { saved -> if (saved.isNotEmpty()) runCatching { Json.decodeFromString<SavedSelection>(saved) }.getOrNull()?.let(photos::restore) },
    ),
  ) { }
}
